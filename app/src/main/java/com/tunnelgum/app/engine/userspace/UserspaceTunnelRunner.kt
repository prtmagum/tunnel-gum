package com.tunnelgum.app.engine.userspace

import android.os.ParcelFileDescriptor
import com.tunnelgum.app.domain.model.LogLevel
import com.tunnelgum.app.domain.model.LogSource
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.VpnProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong

interface VpnServiceHost {
    fun protect(socket: DatagramSocket): Boolean

    fun protect(socket: Socket): Boolean

    fun establishTun(
        profile: Profile,
        config: PppNetworkConfig,
        effectiveDns: List<String>,
    ): ParcelFileDescriptor?

    fun closeTun()
}

interface VpnServiceBridge {
    suspend fun acquireHost(): VpnServiceHost?

    fun stopService()
}

data class UserspaceTrafficCounters(
    val rxBytes: Long,
    val txBytes: Long,
)

/**
 * Runs a complete non-root userspace VPN session (L2TP/IPsec, L2TP Plain, or SSTP)
 * over Android's VpnService without requiring superuser access.
 */
class UserspaceTunnelRunner(
    private val host: VpnServiceHost,
    private val logger: UserspaceLogger,
) {
    private val rxBytesCounter = AtomicLong(0L)
    private val txBytesCounter = AtomicLong(0L)

    @Volatile
    private var activeClose: (() -> Unit)? = null

    fun currentCounters(): UserspaceTrafficCounters =
        UserspaceTrafficCounters(
            rxBytes = rxBytesCounter.get(),
            txBytes = txBytesCounter.get(),
        )

    fun stop() {
        runCatching { activeClose?.invoke() }
        activeClose = null
        runCatching { host.closeTun() }
    }

    suspend fun runSession(
        profile: Profile,
        onStage: (String) -> Unit,
        onConnected: (PppNetworkConfig, List<String>) -> Unit,
    ): String =
        withContext(Dispatchers.IO) {
            rxBytesCounter.set(0L)
            txBytesCounter.set(0L)
            val serverAddress =
                runCatching { InetAddress.getByName(profile.serverHost) }.getOrNull()
                    ?: return@withContext "Could not resolve host ${profile.serverHost}"

            val sessionResult =
                when (profile.protocol) {
                    VpnProtocol.L2TP_IPSEC ->
                        runL2tpSession(profile, serverAddress, withIpsec = true, onStage, onConnected)
                    VpnProtocol.L2TP ->
                        runL2tpSession(profile, serverAddress, withIpsec = false, onStage, onConnected)
                    VpnProtocol.SSTP ->
                        runSstpSession(profile, onStage, onConnected)
                    VpnProtocol.PPTP ->
                        "PPTP requires Root Engine (Android blocks raw GRE protocol 47 without root)."
                }
            stop()
            sessionResult
        }

    private suspend fun runL2tpSession(
        profile: Profile,
        serverAddress: InetAddress,
        withIpsec: Boolean,
        onStage: (String) -> Unit,
        onConnected: (PppNetworkConfig, List<String>) -> Unit,
    ): String {
        val transport: PacketTransport =
            if (withIpsec) {
                onStage("Negotiating IKEv1/IPsec (Non-Root)")
                val ike =
                    IkeV1EspClient(
                        serverAddress = serverAddress,
                        psk = profile.ipsecPsk,
                        remoteL2tpPort = profile.effectivePort,
                        protectSocket = host::protect,
                        logger = logger,
                    )
                activeClose = { ike.close() }
                if (!ike.establish()) {
                    return "IPsec IKEv1/ESP handshake failed. Check server IP and Pre-Shared Key."
                }
                ike
            } else {
                val udp = UdpPacketTransport(serverAddress, profile.effectivePort, host::protect)
                if (!udp.open()) {
                    return "Failed to protect UDP socket for L2TP."
                }
                activeClose = { udp.close() }
                udp
            }

        onStage("Establishing L2TPv2 tunnel (Non-Root)")
        val l2tp = L2tpV2Client(transport = transport, logger = logger)
        activeClose = { l2tp.close() }
        if (!l2tp.establish()) {
            return "L2TPv2 handshake timed out or was rejected by server."
        }

        return pumpPppOverChannel(
            profile = profile,
            sendPpp = l2tp::sendPppFrame,
            pollPpp = { l2tp.pollPppFrame(400) },
            onPppConnected = {},
            onStage = onStage,
            onConnected = onConnected,
        )
    }

    private suspend fun runSstpSession(
        profile: Profile,
        onStage: (String) -> Unit,
        onConnected: (PppNetworkConfig, List<String>) -> Unit,
    ): String {
        onStage("Establishing SSTP TLS tunnel (Non-Root)")
        val sstp = SstpUserspaceClient(profile = profile, protectSocket = host::protect, logger = logger)
        activeClose = { sstp.close() }
        val ok =
            runCatching { sstp.establish() }.getOrElse { ex ->
                logger.log(LogSource.SSTPC, LogLevel.ERROR, "SSTP connect error: ${ex.message}")
                false
            }
        if (!ok) return "SSTP TLS/HTTP handshake failed. Check server host, port, and certificate mode."

        return pumpPppOverChannel(
            profile = profile,
            sendPpp = sstp::sendPppFrame,
            pollPpp = { sstp.pollPppFrame() },
            onPppConnected = { cfg -> sstp.sendCallConnected(cfg.mppeKeys) },
            onStage = onStage,
            onConnected = onConnected,
        )
    }

    private suspend fun pumpPppOverChannel(
        profile: Profile,
        sendPpp: (ByteArray) -> Unit,
        pollPpp: () -> ByteArray?,
        onPppConnected: (PppNetworkConfig) -> Unit,
        onStage: (String) -> Unit,
        onConnected: (PppNetworkConfig, List<String>) -> Unit,
    ): String {
        onStage("Authenticating PPP session (Non-Root)")
        var tunOut: FileOutputStream? = null
        val ppp =
            PppSession(
                profile = profile,
                sendFrame = sendPpp,
                onIpPacket = { packet ->
                    rxBytesCounter.addAndGet(packet.size.toLong())
                    runCatching { tunOut?.write(packet) }
                },
                logger = logger,
            )
        ppp.start()

        val deadline = System.currentTimeMillis() + 18_000L
        while (ppp.networkConfig == null && !ppp.terminated && System.currentTimeMillis() < deadline) {
            ppp.tickNegotiation()
            val frame = runCatching { pollPpp() }.getOrNull()
            if (frame != null) {
                ppp.handleIncomingFrame(frame)
            }
        }
        val config =
            ppp.networkConfig
                ?: return ppp.failureReason ?: "Timed out during PPP authentication/IPCP negotiation."

        onPppConnected(config)
        val effectiveDns = resolveDns(profile, config)
        onStage("Establishing Android VpnService tun0")
        val pfd =
            host.establishTun(profile, config, effectiveDns)
                ?: return "Failed to establish Android VpnService interface. Grant VPN permission and retry."

        val tunIn = FileInputStream(pfd.fileDescriptor)
        tunOut = FileOutputStream(pfd.fileDescriptor)
        onConnected(config, effectiveDns)
        return runActiveTunnelLoop(profile, ppp, tunIn, tunOut, pfd, pollPpp)
    }

    private suspend fun runActiveTunnelLoop(
        profile: Profile,
        ppp: PppSession,
        tunIn: FileInputStream,
        tunOut: FileOutputStream,
        pfd: ParcelFileDescriptor,
        pollPpp: () -> ByteArray?,
    ): String =
        try {
            coroutineScope {
                val txJob =
                    launch(Dispatchers.IO) {
                        val buf = ByteArray(32768)
                        while (isActive && !ppp.terminated) {
                            val read =
                                try {
                                    tunIn.read(buf)
                                } catch (ex: java.io.IOException) {
                                    if (isActive && !ppp.terminated) {
                                        logger.log(LogSource.SYSTEM, LogLevel.WARN, "tun0 read stopped: ${ex.message}")
                                    }
                                    -1
                                }
                            if (read < 0) break
                            if (read > 0 && ((buf[0].toInt() ushr 4) and 0x0F) == 4) {
                                txBytesCounter.addAndGet(read.toLong())
                                ppp.sendIpPacket(buf.copyOf(read))
                            }
                        }
                    }

                val echoIntervalMs = (profile.lcpEchoIntervalSec.coerceAtLeast(10)) * 1_000L
                var lastEchoMs = System.currentTimeMillis()
                while (isActive && !ppp.terminated) {
                    val now = System.currentTimeMillis()
                    if (now - lastEchoMs >= echoIntervalMs) {
                        lastEchoMs = now
                        ppp.sendEchoRequest()
                    }
                    val frame = runCatching { pollPpp() }.getOrNull()
                    if (frame != null) {
                        ppp.handleIncomingFrame(frame)
                    }
                }
                txJob.cancel()
            }
            ppp.failureReason ?: "Userspace VPN tunnel closed"
        } catch (ce: CancellationException) {
            ppp.sendTerminate()
            throw ce
        } finally {
            ppp.sendTerminate()
            runCatching { tunIn.close() }
            runCatching { tunOut.close() }
            runCatching { pfd.close() }
        }

    private fun resolveDns(
        profile: Profile,
        config: PppNetworkConfig,
    ): List<String> {
        if (!profile.useServerDns && profile.customDnsServers.isNotEmpty()) {
            return profile.customDnsServers
        }
        return config.dnsServers.ifEmpty { profile.customDnsServers }.ifEmpty { listOf("1.1.1.1") }
    }
}

private class UdpPacketTransport(
    private val serverAddress: InetAddress,
    private val port: Int,
    private val protectSocket: (DatagramSocket) -> Boolean,
) : PacketTransport {
    private var socket: DatagramSocket? = null

    fun open(): Boolean {
        val sock = DatagramSocket()
        if (!protectSocket(sock)) {
            sock.close()
            return false
        }
        sock.connect(serverAddress, port)
        socket = sock
        return true
    }

    override fun send(packet: ByteArray) {
        val sock = socket ?: return
        sock.send(DatagramPacket(packet, packet.size))
    }

    override fun receive(timeoutMs: Int): ByteArray? {
        val sock = socket ?: return null
        sock.soTimeout = timeoutMs.coerceAtLeast(50)
        val buf = ByteArray(2048)
        val dp = DatagramPacket(buf, buf.size)
        return try {
            sock.receive(dp)
            buf.copyOf(dp.length)
        } catch (_: SocketTimeoutException) {
            null
        }
    }

    override fun close() {
        runCatching { socket?.close() }
        socket = null
    }
}
