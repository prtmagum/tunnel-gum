package com.tunnelgum.app.engine.userspace

import com.tunnelgum.app.domain.model.AuthMethod
import com.tunnelgum.app.domain.model.LogLevel
import com.tunnelgum.app.domain.model.LogSource
import com.tunnelgum.app.domain.model.Profile
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class PppNetworkConfig(
    val localIp: String,
    val peerIp: String,
    val dnsServers: List<String>,
    val mppeKeys: MppeMasterKeys? = null,
)

/**
 * Userspace RFC 1661 PPP engine supporting LCP, PAP, CHAP-MD5, MS-CHAPv2, IPCP,
 * LCP Echo keepalives, and IPv4 packet framing for L2TP and SSTP non-root sessions.
 */
class PppSession(
    private val profile: Profile,
    private val sendFrame: (ByteArray) -> Unit,
    private val onIpPacket: (ByteArray) -> Unit,
    private val logger: UserspaceLogger,
    private val useHdlcHeader: Boolean = true,
) {
    private val magicNumber: Long = ByteCodec.readU32(ByteCodec.randomBytes(4), 0)
    private var nextId = 1

    private var lcpLocalAcked = false
    private var lcpPeerAcked = false
    private var negotiatedAuthProto = 0
    private var negotiatedChapAlg = 0
    private var negotiatedMru = profile.mru
    private var sendLcpMru = true
    private var sendLcpMagic = true

    private var authCompleted = false
    private var ipcpLocalAcked = false
    private var ipcpPeerAcked = false
    private var ipcpStarted = false
    private var lastControlTxMs = 0L

    private var assignedIp = byteArrayOf(0, 0, 0, 0)
    private var peerIp = byteArrayOf(0, 0, 0, 0)
    private var primaryDns = byteArrayOf(0, 0, 0, 0)
    private var secondaryDns = byteArrayOf(0, 0, 0, 0)
    private var requestPrimaryDns = profile.useServerDns
    private var requestSecondaryDns = profile.useServerDns

    private var expectedMsChapAuthResp: String? = null
    private var pendingMppeKeys: MppeMasterKeys? = null

    @Volatile
    var networkConfig: PppNetworkConfig? = null
        private set

    @Volatile
    var failureReason: String? = null
        private set

    @Volatile
    var terminated: Boolean = false
        private set

    fun start() {
        logger.log(LogSource.PPPD, LogLevel.INFO, "Starting userspace PPP negotiation (MRU=$negotiatedMru)")
        sendLcpConfigureRequest()
    }

    fun tickNegotiation() {
        if (terminated || networkConfig != null) return
        val now = System.currentTimeMillis()
        if (now - lastControlTxMs < 1_500L) return
        when {
            !lcpLocalAcked -> sendLcpConfigureRequest()
            ipcpStarted && !ipcpLocalAcked -> sendIpcpConfigureRequest()
        }
    }

    fun sendIpPacket(ipPacket: ByteArray) {
        if (networkConfig == null || terminated) return
        sendFrame(wrapPppFrame(PROTO_IPV4, ipPacket, useHdlcHeader))
    }

    fun sendEchoRequest() {
        if (!lcpLocalAcked || !lcpPeerAcked || terminated) return
        val payload = ByteCodec.u32Bytes(magicNumber)
        sendControlPacket(PROTO_LCP, CODE_ECHO_REQ, nextId++, payload)
    }

    fun sendTerminate() {
        if (terminated) return
        terminated = true
        runCatching { sendControlPacket(PROTO_LCP, CODE_TERM_REQ, nextId++, ByteArray(0)) }
    }

    fun handleIncomingFrame(raw: ByteArray) {
        if (raw.size < 2) return
        var offset = 0
        if (raw[0] == 0xFF.toByte() && raw[1] == 0x03.toByte()) {
            offset = 2
        }
        if (offset >= raw.size) return
        val protocol: Int
        if ((raw[offset].toInt() and 0x01) != 0) {
            protocol = raw[offset].toInt() and 0xFF
            offset += 1
        } else {
            if (offset + 2 > raw.size) return
            protocol = ByteCodec.readU16(raw, offset)
            offset += 2
        }
        val body = raw.copyOfRange(offset, raw.size)
        when (protocol) {
            PROTO_IPV4 -> onIpPacket(body)
            PROTO_LCP -> handleLcp(body)
            PROTO_PAP ->
                if (body.size >= 4) {
                    when (body[0].toInt() and 0xFF) {
                        PAP_AUTH_ACK -> {
                            logger.log(LogSource.PPPD, LogLevel.INFO, "PAP authentication succeeded")
                            authCompleted = true
                            sendIpcpConfigureRequest(initial = true)
                        }
                        PAP_AUTH_NAK -> {
                            failureReason = "PAP authentication failed: check username or password"
                            terminated = true
                        }
                    }
                }
            PROTO_CHAP -> handleChap(body)
            PROTO_IPCP -> handleIpcp(body)
            else -> {
                logger.log(
                    LogSource.PPPD,
                    LogLevel.INFO,
                    "Rejecting unsupported PPP protocol 0x${protocol.toString(16)}",
                )
                val rej = ByteCodec.concat(ByteCodec.u16Bytes(protocol), body)
                sendControlPacket(PROTO_LCP, CODE_PROTO_REJ, nextId++, rej)
            }
        }
    }

    private fun sendLcpConfigureRequest() {
        lastControlTxMs = System.currentTimeMillis()
        val opts = ByteArrayOutputStream()
        if (sendLcpMru) {
            opts.write(LCP_OPT_MRU)
            opts.write(4)
            ByteCodec.writeU16(opts, negotiatedMru)
        }
        if (sendLcpMagic) {
            opts.write(LCP_OPT_MAGIC)
            opts.write(6)
            ByteCodec.writeU32(opts, magicNumber)
        }
        sendControlPacket(PROTO_LCP, CODE_CONF_REQ, nextId++, opts.toByteArray())
    }

    private fun handleLcp(body: ByteArray) {
        if (body.size < 4) return
        val code = body[0].toInt() and 0xFF
        val id = body[1].toInt() and 0xFF
        val len = ByteCodec.readU16(body, 2).coerceAtMost(body.size)
        val data = body.copyOfRange(4, len)
        logger.log(LogSource.PPPD, LogLevel.INFO, "RX LCP code=$code id=$id len=$len")

        when (code) {
            CODE_CONF_REQ -> handleLcpConfigureRequest(id, data)
            CODE_CONF_ACK -> {
                lcpLocalAcked = true
                checkLcpOpened()
            }
            CODE_CONF_NAK -> {
                negotiatedMru = parseLcpNakMru(data, negotiatedMru)
                sendLcpConfigureRequest()
            }
            CODE_CONF_REJ -> {
                val rejected = parseLcpRejectedTypes(data)
                if (LCP_OPT_MRU in rejected) sendLcpMru = false
                if (LCP_OPT_MAGIC in rejected) sendLcpMagic = false
                sendLcpConfigureRequest()
            }
            CODE_TERM_REQ -> {
                sendControlPacket(PROTO_LCP, CODE_TERM_ACK, id, ByteArray(0))
                terminated = true
                failureReason = "Peer terminated PPP link"
            }
            CODE_ECHO_REQ -> {
                val reply = ByteCodec.u32Bytes(magicNumber)
                sendControlPacket(PROTO_LCP, CODE_ECHO_REPLY, id, reply)
            }
            CODE_ECHO_REPLY, CODE_PROTO_REJ, CODE_TERM_ACK -> Unit
        }
    }

    private fun handleLcpConfigureRequest(
        id: Int,
        options: ByteArray,
    ) {
        val ack = ByteArrayOutputStream()
        val nak = ByteArrayOutputStream()
        val rej = ByteArrayOutputStream()
        var pos = 0
        while (pos + 2 <= options.size) {
            val type = options[pos].toInt() and 0xFF
            val len = options[pos + 1].toInt() and 0xFF
            if (len < 2 || pos + len > options.size) break
            val opt = options.copyOfRange(pos, pos + len)
            pos += len
            classifyLcpOption(type, opt, ack, nak, rej)
        }
        when {
            rej.size() > 0 -> sendControlPacket(PROTO_LCP, CODE_CONF_REJ, id, rej.toByteArray())
            nak.size() > 0 -> sendControlPacket(PROTO_LCP, CODE_CONF_NAK, id, nak.toByteArray())
            else -> {
                sendControlPacket(PROTO_LCP, CODE_CONF_ACK, id, ack.toByteArray())
                lcpPeerAcked = true
                checkLcpOpened()
            }
        }
    }

    private fun classifyLcpOption(
        type: Int,
        opt: ByteArray,
        ack: ByteArrayOutputStream,
        nak: ByteArrayOutputStream,
        rej: ByteArrayOutputStream,
    ) {
        when (type) {
            LCP_OPT_MRU, LCP_OPT_ACCM, LCP_OPT_MAGIC, LCP_OPT_PFC, LCP_OPT_ACFC -> ack.write(opt)
            LCP_OPT_AUTH -> {
                if (opt.size < 4) {
                    rej.write(opt)
                    return
                }
                val proto = ByteCodec.readU16(opt, 2)
                val chapAlg = if (proto == PROTO_CHAP && opt.size >= 5) opt[4].toInt() and 0xFF else 0
                if (isPppAuthAllowed(profile.authMethod, proto, chapAlg)) {
                    negotiatedAuthProto = proto
                    negotiatedChapAlg = chapAlg
                    ack.write(opt)
                } else {
                    nak.write(preferredPppAuthOption(profile.authMethod))
                }
            }
            else -> rej.write(opt)
        }
    }

    private fun checkLcpOpened() {
        if (!lcpLocalAcked || !lcpPeerAcked) return
        logger.log(
            LogSource.PPPD,
            LogLevel.INFO,
            "LCP opened (auth=0x${negotiatedAuthProto.toString(16)} alg=0x${negotiatedChapAlg.toString(16)})",
        )
        when (negotiatedAuthProto) {
            0 -> {
                authCompleted = true
                sendIpcpConfigureRequest(initial = true)
            }
            PROTO_PAP ->
                sendControlPacket(
                    PROTO_PAP,
                    PAP_AUTH_REQ,
                    nextId++,
                    buildPapRequestBody(profile.username, profile.password),
                )
            PROTO_CHAP -> logger.log(LogSource.PPPD, LogLevel.INFO, "Waiting for CHAP/MS-CHAPv2 challenge...")
        }
    }

    private fun handleChap(body: ByteArray) {
        if (body.size < 4) return
        val code = body[0].toInt() and 0xFF
        val id = body[1].toInt() and 0xFF
        val len = ByteCodec.readU16(body, 2).coerceAtMost(body.size)
        val data = body.copyOfRange(4, len)
        logger.log(LogSource.PPPD, LogLevel.INFO, "RX CHAP code=$code id=$id len=$len")

        when (code) {
            CHAP_CHALLENGE -> handleChapChallenge(id, data)
            CHAP_SUCCESS -> {
                val msg = String(data, StandardCharsets.US_ASCII)
                val expected = expectedMsChapAuthResp
                if (expected != null && !msg.startsWith(expected, ignoreCase = true)) {
                    logger.log(LogSource.PPPD, LogLevel.WARN, "MS-CHAPv2 authenticator response mismatch; continuing")
                }
                logger.log(LogSource.PPPD, LogLevel.INFO, "CHAP/MS-CHAPv2 authentication succeeded")
                authCompleted = true
                sendIpcpConfigureRequest(initial = true)
            }
            CHAP_FAILURE -> {
                failureReason = "Authentication failed: check username or password"
                terminated = true
            }
        }
    }

    private fun handleChapChallenge(
        id: Int,
        data: ByteArray,
    ) {
        if (data.isEmpty()) return
        val valueSize = data[0].toInt() and 0xFF
        if (1 + valueSize > data.size) return
        val challenge = data.copyOfRange(1, 1 + valueSize)
        val userBytes = profile.username.toByteArray(StandardCharsets.UTF_8)

        val responseValue =
            if (negotiatedChapAlg == CHAP_ALG_MSCHAPV2 && challenge.size == 16) {
                val peerChallenge = ByteCodec.randomBytes(16)
                val ntResp =
                    MsChapV2Crypto.generateNtResponse(
                        authenticatorChallenge = challenge,
                        peerChallenge = peerChallenge,
                        username = profile.username,
                        password = profile.password,
                    )
                expectedMsChapAuthResp =
                    MsChapV2Crypto.generateAuthenticatorResponse(
                        password = profile.password,
                        ntResponse = ntResp,
                        peerChallenge = peerChallenge,
                        authenticatorChallenge = challenge,
                        username = profile.username,
                    )
                pendingMppeKeys = MsChapV2Crypto.deriveMppeKeys(profile.password, ntResp)
                ByteCodec.concat(peerChallenge, ByteArray(8), ntResp, byteArrayOf(0))
            } else {
                val md5 = MessageDigest.getInstance("MD5")
                md5.update(id.toByte())
                md5.update(profile.password.toByteArray(StandardCharsets.UTF_8))
                md5.update(challenge)
                md5.digest()
            }

        val out = ByteArrayOutputStream()
        out.write(responseValue.size)
        out.write(responseValue)
        out.write(userBytes)
        sendControlPacket(PROTO_CHAP, CHAP_RESPONSE, id, out.toByteArray())
    }

    private fun sendIpcpConfigureRequest(initial: Boolean = false) {
        if (initial) {
            if (ipcpStarted || !authCompleted) return
            ipcpStarted = true
        }
        lastControlTxMs = System.currentTimeMillis()
        val out = ByteArrayOutputStream()
        out.write(IPCP_OPT_IP)
        out.write(6)
        out.write(assignedIp)
        if (requestPrimaryDns) {
            out.write(IPCP_OPT_PRIMARY_DNS)
            out.write(6)
            out.write(primaryDns)
        }
        if (requestSecondaryDns) {
            out.write(IPCP_OPT_SECONDARY_DNS)
            out.write(6)
            out.write(secondaryDns)
        }
        sendControlPacket(PROTO_IPCP, CODE_CONF_REQ, nextId++, out.toByteArray())
    }

    private fun handleIpcp(body: ByteArray) {
        if (body.size < 4) return
        val code = body[0].toInt() and 0xFF
        val id = body[1].toInt() and 0xFF
        val len = ByteCodec.readU16(body, 2).coerceAtMost(body.size)
        val data = body.copyOfRange(4, len)
        logger.log(LogSource.PPPD, LogLevel.INFO, "RX IPCP code=$code id=$id len=$len")

        when (code) {
            CODE_CONF_REQ -> handleIpcpPeerRequest(id, data)
            CODE_CONF_NAK -> {
                applyIpcpOptions(data, isReject = false)
                sendIpcpConfigureRequest()
            }
            CODE_CONF_REJ -> {
                applyIpcpOptions(data, isReject = true)
                sendIpcpConfigureRequest()
            }
            CODE_CONF_ACK -> {
                ipcpLocalAcked = true
                checkIpcpOpened()
            }
            CODE_TERM_REQ -> {
                sendControlPacket(PROTO_IPCP, CODE_TERM_ACK, id, ByteArray(0))
                terminated = true
                failureReason = "Peer closed IPCP"
            }
        }
    }

    private fun handleIpcpPeerRequest(
        id: Int,
        options: ByteArray,
    ) {
        val ack = ByteArrayOutputStream()
        val rej = ByteArrayOutputStream()
        var pos = 0
        while (pos + 2 <= options.size) {
            val type = options[pos].toInt() and 0xFF
            val len = options[pos + 1].toInt() and 0xFF
            if (len < 2 || pos + len > options.size) break
            val opt = options.copyOfRange(pos, pos + len)
            pos += len
            if (type == IPCP_OPT_IP && len == 6) {
                peerIp = opt.copyOfRange(2, 6)
                ack.write(opt)
            } else {
                rej.write(opt)
            }
        }
        if (rej.size() > 0) {
            sendControlPacket(PROTO_IPCP, CODE_CONF_REJ, id, rej.toByteArray())
        } else {
            sendControlPacket(PROTO_IPCP, CODE_CONF_ACK, id, ack.toByteArray())
            ipcpPeerAcked = true
            checkIpcpOpened()
        }
    }

    private fun applyIpcpOptions(
        options: ByteArray,
        isReject: Boolean,
    ) {
        var pos = 0
        while (pos + 2 <= options.size) {
            val type = options[pos].toInt() and 0xFF
            val len = options[pos + 1].toInt() and 0xFF
            if (len < 2 || pos + len > options.size) break
            if (isReject) {
                when (type) {
                    IPCP_OPT_PRIMARY_DNS -> requestPrimaryDns = false
                    IPCP_OPT_SECONDARY_DNS -> requestSecondaryDns = false
                }
            } else if (len == 6) {
                val value = options.copyOfRange(pos + 2, pos + 6)
                when (type) {
                    IPCP_OPT_IP -> assignedIp = value
                    IPCP_OPT_PRIMARY_DNS -> primaryDns = value
                    IPCP_OPT_SECONDARY_DNS -> secondaryDns = value
                }
            }
            pos += len
        }
    }

    private fun checkIpcpOpened() {
        if (!ipcpLocalAcked || !ipcpPeerAcked || networkConfig != null) return
        val localIpStr = ByteCodec.formatIpv4(assignedIp)
        val peerIpStr = ByteCodec.formatIpv4(peerIp)
        val dns =
            buildList {
                if (requestPrimaryDns && primaryDns.any { it.toInt() != 0 }) {
                    add(ByteCodec.formatIpv4(primaryDns))
                }
                if (requestSecondaryDns && secondaryDns.any { it.toInt() != 0 }) {
                    val second = ByteCodec.formatIpv4(secondaryDns)
                    if (second !in this) add(second)
                }
            }
        logger.log(
            LogSource.PPPD,
            LogLevel.INFO,
            "IPCP opened: local=$localIpStr peer=$peerIpStr dns=${dns.joinToString()}",
        )
        networkConfig =
            PppNetworkConfig(
                localIp = localIpStr,
                peerIp = peerIpStr,
                dnsServers = dns,
                mppeKeys = pendingMppeKeys,
            )
    }

    private fun sendControlPacket(
        protocol: Int,
        code: Int,
        id: Int,
        payload: ByteArray,
    ) {
        val out = ByteArrayOutputStream(payload.size + 4)
        out.write(code)
        out.write(id and 0xFF)
        ByteCodec.writeU16(out, payload.size + 4)
        out.write(payload)
        sendFrame(wrapPppFrame(protocol, out.toByteArray(), useHdlcHeader))
    }

    companion object {
        const val PROTO_IPV4 = 0x0021
        const val PROTO_IPCP = 0x8021
        const val PROTO_LCP = 0xC021
        const val PROTO_PAP = 0xC023
        const val PROTO_CHAP = 0xC223

        private const val CODE_CONF_REQ = 1
        private const val CODE_CONF_ACK = 2
        private const val CODE_CONF_NAK = 3
        private const val CODE_CONF_REJ = 4
        private const val CODE_TERM_REQ = 5
        private const val CODE_TERM_ACK = 6
        private const val CODE_PROTO_REJ = 8
        private const val CODE_ECHO_REQ = 9
        private const val CODE_ECHO_REPLY = 10

        private const val LCP_OPT_MRU = 1
        private const val LCP_OPT_ACCM = 2
        private const val LCP_OPT_AUTH = 3
        private const val LCP_OPT_MAGIC = 5
        private const val LCP_OPT_PFC = 7
        private const val LCP_OPT_ACFC = 8

        private const val PAP_AUTH_REQ = 1
        private const val PAP_AUTH_ACK = 2
        private const val PAP_AUTH_NAK = 3

        private const val CHAP_CHALLENGE = 1
        private const val CHAP_RESPONSE = 2
        private const val CHAP_SUCCESS = 3
        private const val CHAP_FAILURE = 4
        private const val CHAP_ALG_MSCHAPV2 = 0x81

        private const val IPCP_OPT_IP = 3
        private const val IPCP_OPT_PRIMARY_DNS = 129
        private const val IPCP_OPT_SECONDARY_DNS = 131
    }
}

private fun parseLcpNakMru(
    options: ByteArray,
    currentMru: Int,
): Int {
    var mru = currentMru
    var pos = 0
    while (pos + 2 <= options.size) {
        val type = options[pos].toInt() and 0xFF
        val len = options[pos + 1].toInt() and 0xFF
        if (len < 2 || pos + len > options.size) break
        if (type == 1 && len == 4) {
            mru = ByteCodec.readU16(options, pos + 2).coerceIn(576, 1500)
        }
        pos += len
    }
    return mru
}

private fun parseLcpRejectedTypes(options: ByteArray): Set<Int> {
    val types = mutableSetOf<Int>()
    var pos = 0
    while (pos + 2 <= options.size) {
        val type = options[pos].toInt() and 0xFF
        val len = options[pos + 1].toInt() and 0xFF
        if (len < 2 || pos + len > options.size) break
        types += type
        pos += len
    }
    return types
}

private fun isPppAuthAllowed(
    method: AuthMethod,
    proto: Int,
    chapAlg: Int,
): Boolean =
    when (method) {
        AuthMethod.AUTO ->
            proto == PppSession.PROTO_PAP ||
                (proto == PppSession.PROTO_CHAP && (chapAlg == 0x05 || chapAlg == 0x81))
        AuthMethod.MSCHAPV2 -> proto == PppSession.PROTO_CHAP && chapAlg == 0x81
        AuthMethod.CHAP -> proto == PppSession.PROTO_CHAP && (chapAlg == 0x05 || chapAlg == 0x81)
        AuthMethod.PAP -> proto == PppSession.PROTO_PAP
    }

private fun preferredPppAuthOption(method: AuthMethod): ByteArray =
    when (method) {
        AuthMethod.PAP -> byteArrayOf(3, 4, 0xC0.toByte(), 0x23)
        else -> byteArrayOf(3, 5, 0xC2.toByte(), 0x23, 0x81.toByte())
    }

private fun buildPapRequestBody(
    username: String,
    password: String,
): ByteArray {
    val userBytes = username.toByteArray(StandardCharsets.UTF_8)
    val passBytes = password.toByteArray(StandardCharsets.UTF_8)
    val out = ByteArrayOutputStream()
    out.write(userBytes.size)
    out.write(userBytes)
    out.write(passBytes.size)
    out.write(passBytes)
    return out.toByteArray()
}

private fun wrapPppFrame(
    protocol: Int,
    payload: ByteArray,
    useHdlcHeader: Boolean,
): ByteArray =
    if (useHdlcHeader) {
        ByteCodec.concat(byteArrayOf(0xFF.toByte(), 0x03), ByteCodec.u16Bytes(protocol), payload)
    } else {
        ByteCodec.concat(ByteCodec.u16Bytes(protocol), payload)
    }
