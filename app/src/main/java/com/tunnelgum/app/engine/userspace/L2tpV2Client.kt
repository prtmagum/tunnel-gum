package com.tunnelgum.app.engine.userspace

import com.tunnelgum.app.domain.model.LogLevel
import com.tunnelgum.app.domain.model.LogSource
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import kotlin.math.abs

/**
 * Pure Kotlin RFC 2661 L2TPv2 LAC client.
 * Works over a direct UDP PacketTransport (L2TP Plain) or over IkeV1EspClient (L2TP/IPsec PSK).
 */
class L2tpV2Client(
    private val transport: PacketTransport,
    private val logger: UserspaceLogger,
) {
    private val random = SecureRandom()
    val localTunnelId: Int = (abs(random.nextInt()) % 60000) + 1000
    val localSessionId: Int = (abs(random.nextInt()) % 60000) + 1000

    @Volatile
    var remoteTunnelId: Int = 0
        private set

    @Volatile
    var remoteSessionId: Int = 0
        private set

    private var txNs: Int = 0
    private var rxNr: Int = 0

    @Volatile
    private var closed = false

    fun establish(timeoutMs: Int = 15_000): Boolean {
        logger.log(
            LogSource.XL2TPD,
            LogLevel.INFO,
            "Starting userspace L2TPv2 handshake (local tunnel=$localTunnelId, session=$localSessionId)",
        )
        val sccrq = buildSccrq()
        val sccrp = sendAndWaitControl(sccrq, MSG_SCCRP, timeoutMs) ?: return false
        remoteTunnelId = parseAvpU16(sccrp, AVP_ASSIGNED_TUNNEL_ID)
        if (remoteTunnelId == 0) {
            logger.log(LogSource.XL2TPD, LogLevel.ERROR, "SCCRP missing Assigned Tunnel ID")
            return false
        }
        sendControl(buildScccn())
        logger.log(
            LogSource.XL2TPD,
            LogLevel.INFO,
            "L2TP tunnel established (local=$localTunnelId, remote=$remoteTunnelId)",
        )

        val icrq = buildIcrq()
        val icrp = sendAndWaitControl(icrq, MSG_ICRP, timeoutMs) ?: return false
        remoteSessionId = parseAvpU16(icrp, AVP_ASSIGNED_SESSION_ID)
        if (remoteSessionId == 0) {
            logger.log(LogSource.XL2TPD, LogLevel.ERROR, "ICRP missing Assigned Session ID")
            return false
        }
        sendControl(buildIccn())
        logger.log(
            LogSource.XL2TPD,
            LogLevel.INFO,
            "L2TP call established (local=$localSessionId, remote=$remoteSessionId)",
        )
        return true
    }

    fun sendPppFrame(pppFrame: ByteArray) {
        if (closed || remoteTunnelId == 0 || remoteSessionId == 0) return
        val out = ByteArrayOutputStream(pppFrame.size + 6)
        // Standard L2TPv2 data header (Version=2, no optional Length/Seq/Offset)
        ByteCodec.writeU16(out, 0x0002)
        ByteCodec.writeU16(out, remoteTunnelId)
        ByteCodec.writeU16(out, remoteSessionId)
        out.write(pppFrame)
        transport.send(out.toByteArray())
    }

    /**
     * Reads next L2TP packet from transport.
     * Control messages (HELLO, ZLB, StopCCN, CDN) are handled automatically;
     * data packets return the inner PPP frame bytes.
     */
    fun pollPppFrame(timeoutMs: Int = 500): ByteArray? {
        val raw = transport.receive(timeoutMs) ?: return null
        if (raw.size < 6) return null
        val flags = ByteCodec.readU16(raw, 0)
        val isControl = (flags and 0x8000) != 0
        return if (isControl) {
            handleControlPacket(raw)
            null
        } else {
            extractDataPayload(raw, flags)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching {
            if (remoteTunnelId != 0 && remoteSessionId != 0) {
                sendControl(buildCdn())
            }
            if (remoteTunnelId != 0) {
                sendControl(buildStopCcn())
            }
        }
        runCatching { transport.close() }
    }

    private fun sendAndWaitControl(
        avps: ByteArray,
        expectedMsgType: Int,
        timeoutMs: Int,
    ): ByteArray? {
        val ns = txNs
        txNs = (txNs + 1) and 0xFFFF
        val packet = wrapControl(remoteTunnelId, remoteSessionId, ns, rxNr, avps)
        val deadline = System.currentTimeMillis() + timeoutMs
        var nextResend = 0L

        while (!closed && System.currentTimeMillis() < deadline) {
            val now = System.currentTimeMillis()
            if (now >= nextResend) {
                transport.send(packet)
                nextResend = now + 1_500L
            }
            val raw = transport.receive(400)
            val payload = raw?.let(::extractControlPayloadIfControl)
            if (payload != null) {
                val msgType = parseAvpU16(payload, AVP_MESSAGE_TYPE)
                if (msgType == expectedMsgType) {
                    sendZlb()
                    return payload
                }
                if (msgType == MSG_STOP_CCN || msgType == MSG_CDN) {
                    logger.log(LogSource.XL2TPD, LogLevel.ERROR, "Peer rejected L2TP handshake (msgType=$msgType)")
                    return null
                }
            }
        }
        logger.log(LogSource.XL2TPD, LogLevel.ERROR, "Timed out waiting for L2TP message type $expectedMsgType")
        return null
    }

    private fun extractControlPayloadIfControl(raw: ByteArray): ByteArray? {
        if (raw.size < 12) return null
        val flags = ByteCodec.readU16(raw, 0)
        return if ((flags and 0x8000) != 0) processControlHeader(raw) else null
    }

    private fun handleControlPacket(raw: ByteArray) {
        if (raw.size < 12) return
        val pktTunnelId = ByteCodec.readU16(raw, 4)
        if (pktTunnelId != 0 && pktTunnelId != localTunnelId) return
        val payload = processControlHeader(raw) ?: return
        val msgType = parseAvpU16(payload, AVP_MESSAGE_TYPE)
        when (msgType) {
            MSG_HELLO -> sendZlb()
            MSG_CDN, MSG_STOP_CCN -> {
                sendZlb()
                logger.log(LogSource.XL2TPD, LogLevel.WARN, "Peer closed L2TP session (msgType=$msgType)")
                closed = true
            }
            else -> sendZlb()
        }
    }

    private fun processControlHeader(raw: ByteArray): ByteArray? {
        val length = ByteCodec.readU16(raw, 2).coerceAtMost(raw.size)
        val packetNs = ByteCodec.readU16(raw, 8)
        if (length <= 12) return null // ZLB ACK
        if (packetNs == rxNr) {
            rxNr = (rxNr + 1) and 0xFFFF
        }
        return raw.copyOfRange(12, length)
    }

    private fun extractDataPayload(
        raw: ByteArray,
        flags: Int,
    ): ByteArray? {
        val hasLength = (flags and 0x4000) != 0
        val hasSequence = (flags and 0x0800) != 0
        val hasOffset = (flags and 0x0200) != 0

        var offset = 2
        val end =
            if (hasLength) {
                val len = ByteCodec.readU16(raw, offset).coerceAtMost(raw.size)
                offset += 2
                len
            } else {
                raw.size
            }
        if (offset + 4 > end) return null
        offset += 4 // tunnelId + sessionId
        if (hasSequence) offset += 4
        if (hasOffset) {
            if (offset + 2 > end) return null
            val padLen = ByteCodec.readU16(raw, offset)
            offset += 2 + padLen
        }
        return if (offset < end) raw.copyOfRange(offset, end) else null
    }

    private fun sendControl(avps: ByteArray) {
        val ns = txNs
        txNs = (txNs + 1) and 0xFFFF
        transport.send(wrapControl(remoteTunnelId, remoteSessionId, ns, rxNr, avps))
    }

    private fun sendZlb() {
        val out = ByteArrayOutputStream(12)
        ByteCodec.writeU16(out, 0xC802)
        ByteCodec.writeU16(out, 12)
        ByteCodec.writeU16(out, remoteTunnelId)
        ByteCodec.writeU16(out, 0)
        ByteCodec.writeU16(out, txNs)
        ByteCodec.writeU16(out, rxNr)
        transport.send(out.toByteArray())
    }

    private fun wrapControl(
        tunnelId: Int,
        sessionId: Int,
        ns: Int,
        nr: Int,
        avps: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream(12 + avps.size)
        ByteCodec.writeU16(out, 0xC802)
        ByteCodec.writeU16(out, 12 + avps.size)
        ByteCodec.writeU16(out, tunnelId)
        ByteCodec.writeU16(out, sessionId)
        ByteCodec.writeU16(out, ns)
        ByteCodec.writeU16(out, nr)
        out.write(avps)
        return out.toByteArray()
    }

    private fun buildSccrq(): ByteArray =
        ByteCodec.concat(
            avpU16(AVP_MESSAGE_TYPE, MSG_SCCRQ, mandatory = true),
            avpU16(AVP_PROTOCOL_VERSION, 0x0100, mandatory = true),
            avpBytes(AVP_HOST_NAME, "tunnelgum".toByteArray(StandardCharsets.US_ASCII), mandatory = true),
            avpU32(AVP_FRAMING_CAPABILITIES, 3L, mandatory = true),
            avpU16(AVP_ASSIGNED_TUNNEL_ID, localTunnelId, mandatory = true),
            avpU16(AVP_RECEIVE_WINDOW_SIZE, 4, mandatory = true),
        )

    private fun buildScccn(): ByteArray = avpU16(AVP_MESSAGE_TYPE, MSG_SCCCN, mandatory = true)

    private fun buildIcrq(): ByteArray =
        ByteCodec.concat(
            avpU16(AVP_MESSAGE_TYPE, MSG_ICRQ, mandatory = true),
            avpU16(AVP_ASSIGNED_SESSION_ID, localSessionId, mandatory = true),
            avpU32(AVP_CALL_SERIAL_NUMBER, 1L, mandatory = true),
        )

    private fun buildIccn(): ByteArray =
        ByteCodec.concat(
            avpU16(AVP_MESSAGE_TYPE, MSG_ICCN, mandatory = true),
            avpU32(AVP_TX_CONNECT_SPEED, 100_000_000L, mandatory = true),
            avpU32(AVP_FRAMING_TYPE, 1L, mandatory = true),
        )

    private fun buildCdn(): ByteArray =
        ByteCodec.concat(
            avpU16(AVP_MESSAGE_TYPE, MSG_CDN, mandatory = true),
            avpBytes(AVP_RESULT_CODE, byteArrayOf(0, 1, 0, 0), mandatory = true),
            avpU16(AVP_ASSIGNED_SESSION_ID, localSessionId, mandatory = true),
        )

    private fun buildStopCcn(): ByteArray =
        ByteCodec.concat(
            avpU16(AVP_MESSAGE_TYPE, MSG_STOP_CCN, mandatory = true),
            avpU16(AVP_ASSIGNED_TUNNEL_ID, localTunnelId, mandatory = true),
            avpBytes(AVP_RESULT_CODE, byteArrayOf(0, 6, 0, 0), mandatory = true),
        )

    companion object {
        private const val MSG_SCCRQ = 1
        private const val MSG_SCCRP = 2
        private const val MSG_SCCCN = 3
        private const val MSG_STOP_CCN = 4
        private const val MSG_HELLO = 6
        private const val MSG_ICRQ = 10
        private const val MSG_ICRP = 11
        private const val MSG_ICCN = 12
        private const val MSG_CDN = 14

        private const val AVP_MESSAGE_TYPE = 0
        private const val AVP_RESULT_CODE = 1
        private const val AVP_PROTOCOL_VERSION = 2
        private const val AVP_FRAMING_CAPABILITIES = 3
        private const val AVP_HOST_NAME = 7
        private const val AVP_ASSIGNED_TUNNEL_ID = 9
        private const val AVP_RECEIVE_WINDOW_SIZE = 10
        private const val AVP_ASSIGNED_SESSION_ID = 14
        private const val AVP_CALL_SERIAL_NUMBER = 15
        private const val AVP_FRAMING_TYPE = 19
        private const val AVP_TX_CONNECT_SPEED = 24

        fun avpBytes(
            type: Int,
            value: ByteArray,
            mandatory: Boolean,
        ): ByteArray {
            val totalLen = 6 + value.size
            val flagsAndLen = (if (mandatory) 0x8000 else 0) or (totalLen and 0x03FF)
            val out = ByteArrayOutputStream(totalLen)
            ByteCodec.writeU16(out, flagsAndLen)
            ByteCodec.writeU16(out, 0) // vendor ID = IETF
            ByteCodec.writeU16(out, type)
            out.write(value)
            return out.toByteArray()
        }

        fun avpU16(
            type: Int,
            value: Int,
            mandatory: Boolean,
        ): ByteArray = avpBytes(type, ByteCodec.u16Bytes(value), mandatory)

        fun avpU32(
            type: Int,
            value: Long,
            mandatory: Boolean,
        ): ByteArray = avpBytes(type, ByteCodec.u32Bytes(value), mandatory)

        fun parseAvpU16(
            avpData: ByteArray,
            targetType: Int,
        ): Int {
            var pos = 0
            while (pos + 6 <= avpData.size) {
                val flagsAndLen = ByteCodec.readU16(avpData, pos)
                val len = flagsAndLen and 0x03FF
                if (len < 6 || pos + len > avpData.size) break
                val vendor = ByteCodec.readU16(avpData, pos + 2)
                val type = ByteCodec.readU16(avpData, pos + 4)
                if (vendor == 0 && type == targetType && len >= 8) {
                    return ByteCodec.readU16(avpData, pos + 6)
                }
                pos += len
            }
            return 0
        }
    }
}
