package com.tunnelgum.app.engine.userspace

import com.tunnelgum.app.domain.model.LogLevel
import com.tunnelgum.app.domain.model.LogSource
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure Kotlin RFC 2409 (IKEv1 Main Mode + Quick Mode) + RFC 3947 (NAT-T UDP 4500) +
 * RFC 4303 (ESP Transport Mode) client implementing PacketTransport for non-root L2TP/IPsec PSK.
 */
class IkeV1EspClient(
    private val serverAddress: InetAddress,
    private val psk: String,
    private val remoteL2tpPort: Int = 1701,
    private val localL2tpPort: Int = 1701,
    private val protectSocket: (DatagramSocket) -> Boolean,
    private val logger: UserspaceLogger,
) : PacketTransport {
    private val random = SecureRandom()
    private val ckyI = ByteCodec.randomBytes(8)
    private var ckyR = ByteArray(8)
    private var localIpBytes = ByteArray(4)

    private var socket500: DatagramSocket? = null
    private var socket4500: DatagramSocket? = null
    private var useRfc3947 = true

    private var phase1Keys: Phase1Keys? = null
    private var inboundSa: EspSaKeys? = null
    private var outboundSa: EspSaKeys? = null
    private val outboundSeq = AtomicLong(1L)
    private var lastKeepaliveMs = 0L

    @Volatile
    private var closed = false

    fun establish(timeoutMs: Int = 15_000): Boolean {
        val sock500 = DatagramSocket().apply { soTimeout = 1_500 }
        val sock4500 = DatagramSocket().apply { soTimeout = 1_500 }
        if (!protectSocket(sock500) || !protectSocket(sock4500)) {
            sock500.close()
            sock4500.close()
            logger.log(LogSource.CHARON, LogLevel.ERROR, "Failed to protect IKE/ESP UDP sockets")
            return false
        }
        sock500.connect(serverAddress, IKE_PORT)
        sock4500.connect(serverAddress, NATT_PORT)
        socket500 = sock500
        socket4500 = sock4500
        localIpBytes = sock500.localAddress.address.takeIf { it.size == 4 } ?: byteArrayOf(10, 0, 0, 2)

        logger.log(
            LogSource.CHARON,
            LogLevel.INFO,
            "Initiating userspace IKEv1 Main Mode to ${serverAddress.hostAddress}",
        )
        val p1 = runMainMode(sock500, sock4500, timeoutMs) ?: return false
        phase1Keys = p1

        val quickOk = runQuickMode(sock4500, p1, timeoutMs)
        if (!quickOk) return false
        sock4500.soTimeout = 400
        lastKeepaliveMs = System.currentTimeMillis()
        return true
    }

    private val txLock = Any()

    override fun send(packet: ByteArray) {
        val sa = outboundSa ?: return
        val sock = socket4500 ?: return
        if (closed) return
        synchronized(txLock) {
            val esp =
                IkeV1Crypto.wrapEspTransportUdp(
                    sa = sa,
                    seqNum = outboundSeq.getAndIncrement(),
                    srcPort = localL2tpPort,
                    dstPort = remoteL2tpPort,
                    l2tpPayload = packet,
                )
            sock.send(DatagramPacket(esp, esp.size))
        }
    }

    override fun receive(timeoutMs: Int): ByteArray? {
        val sa = inboundSa ?: return null
        val sock = socket4500 ?: return null
        if (closed) return null
        maybeSendNatTKeepalive(sock)
        sock.soTimeout = timeoutMs.coerceAtLeast(50)
        val buf = ByteArray(2048)
        val dp = DatagramPacket(buf, buf.size)
        return try {
            sock.receive(dp)
            val data = buf.copyOf(dp.length)
            handleNattIncoming(sock, sa, data)
        } catch (_: SocketTimeoutException) {
            null
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { sendDeleteNotifications() }
        runCatching { socket500?.close() }
        runCatching { socket4500?.close() }
    }

    private fun runMainMode(
        sock500: DatagramSocket,
        sock4500: DatagramSocket,
        timeoutMs: Int,
    ): Phase1Keys? {
        val saBody = IkeV1Payloads.buildPhase1SaBody()
        val proposal = exchangeMainModeSa(sock500, saBody, timeoutMs) ?: return null
        val dhPair = IkeV1Crypto.generateDhKeyPair(proposal.dhGroup)
        val ni = ByteCodec.randomBytes(20)
        val (gxr, nr) = exchangeMainModeKe(sock500, proposal, dhPair, ni, timeoutMs) ?: return null
        val gxy = IkeV1Crypto.computeDhSharedSecret(dhPair, gxr)
        val keys =
            IkeV1Crypto.derivePhase1Keys(
                Phase1KeyInput(
                    psk = psk.toByteArray(StandardCharsets.UTF_8),
                    ni = ni,
                    nr = nr,
                    gxy = gxy,
                    gxi = dhPair.publicKeyBytes,
                    gxr = gxr,
                    ckyI = ckyI,
                    ckyR = ckyR,
                    cipher = proposal.cipher,
                    hash = proposal.hash,
                ),
            )
        return if (exchangeMainModeAuth(sock4500, keys, dhPair.publicKeyBytes, gxr, saBody, timeoutMs)) keys else null
    }

    private fun exchangeMainModeSa(
        sock500: DatagramSocket,
        saBody: ByteArray,
        timeoutMs: Int,
    ): Phase1Proposal? {
        val msg1Payloads =
            IkeV1Payloads.encodePayloads(
                listOf(
                    IkePayload(IkeV1Payloads.PAYLOAD_SA, saBody),
                    IkePayload(IkeV1Payloads.PAYLOAD_VID, IkeV1Payloads.VID_RFC3947),
                    IkePayload(IkeV1Payloads.PAYLOAD_VID, IkeV1Payloads.VID_NATT_DRAFT02),
                    IkePayload(IkeV1Payloads.PAYLOAD_VID, IkeV1Payloads.VID_DPD),
                ),
            )
        val msg1 =
            IkeV1Payloads.encodeIsakmpMessage(
                ckyI = ckyI,
                ckyR = ckyR,
                exchangeType = IkeV1Payloads.EXCHANGE_MAIN_MODE,
                flags = 0,
                messageId = 0L,
                firstPayloadType = IkeV1Payloads.PAYLOAD_SA,
                payloadBytes = msg1Payloads,
            )
        val msg2 = sendAndReceiveIke(sock500, msg1, isNatt = false, timeoutMs = timeoutMs) ?: return null
        ckyR = msg2.copyOfRange(8, 16)
        val m2Payloads = IkeV1Payloads.decodePayloads(msg2[16].toInt() and 0xFF, msg2, 28)
        val chosenSa = m2Payloads.firstOrNull { it.type == IkeV1Payloads.PAYLOAD_SA }?.body
        val proposal = chosenSa?.let { IkeV1Payloads.parseChosenPhase1Proposal(it) }
        if (proposal == null) {
            logger.log(
                LogSource.CHARON,
                LogLevel.ERROR,
                "Phase 1 SA rejected or unrecognized (payloads=${m2Payloads.map { it.type }})",
            )
            return null
        }
        val vids = m2Payloads.filter { it.type == IkeV1Payloads.PAYLOAD_VID }.map { it.body }
        useRfc3947 = vids.any { it.contentEquals(IkeV1Payloads.VID_RFC3947) } ||
            vids.none { it.contentEquals(IkeV1Payloads.VID_NATT_DRAFT02) }
        logger.log(
            LogSource.CHARON,
            LogLevel.INFO,
            "Phase 1 selected ${proposal.cipher}/${proposal.hash}/${proposal.dhGroup} (RFC3947=$useRfc3947)",
        )
        return proposal
    }

    private fun exchangeMainModeKe(
        sock500: DatagramSocket,
        proposal: Phase1Proposal,
        dhPair: DhKeyPair,
        ni: ByteArray,
        timeoutMs: Int,
    ): Pair<ByteArray, ByteArray>? {
        val natDType = if (useRfc3947) IkeV1Payloads.PAYLOAD_NAT_D else IkeV1Payloads.PAYLOAD_NAT_D_DRAFT
        val remoteNatD =
            IkeV1Crypto.digest(proposal.hash, ckyI, ckyR, serverAddress.address, ByteCodec.u16Bytes(IKE_PORT))
        // Force NAT-T UDP 4500 encapsulation (like strongSwan encap=yes) by perturbing local NAT-D hash
        val forcedLocalNatD = ByteCodec.randomBytes(proposal.hash.digestLen)
        val msg3Payloads =
            IkeV1Payloads.encodePayloads(
                listOf(
                    IkePayload(IkeV1Payloads.PAYLOAD_KE, dhPair.publicKeyBytes),
                    IkePayload(IkeV1Payloads.PAYLOAD_NONCE, ni),
                    IkePayload(natDType, remoteNatD),
                    IkePayload(natDType, forcedLocalNatD),
                ),
            )
        val msg3 =
            IkeV1Payloads.encodeIsakmpMessage(
                ckyI = ckyI,
                ckyR = ckyR,
                exchangeType = IkeV1Payloads.EXCHANGE_MAIN_MODE,
                flags = 0,
                messageId = 0L,
                firstPayloadType = IkeV1Payloads.PAYLOAD_KE,
                payloadBytes = msg3Payloads,
            )
        val msg4 = sendAndReceiveIke(sock500, msg3, isNatt = false, timeoutMs = timeoutMs) ?: return null
        val m4Payloads = IkeV1Payloads.decodePayloads(msg4[16].toInt() and 0xFF, msg4, 28)
        val gxr = m4Payloads.firstOrNull { it.type == IkeV1Payloads.PAYLOAD_KE }?.body
        val nr = m4Payloads.firstOrNull { it.type == IkeV1Payloads.PAYLOAD_NONCE }?.body
        return if (gxr != null && nr != null) gxr to nr else null
    }

    private fun exchangeMainModeAuth(
        sock4500: DatagramSocket,
        keys: Phase1Keys,
        gxi: ByteArray,
        gxr: ByteArray,
        saBody: ByteArray,
        timeoutMs: Int,
    ): Boolean {
        val idBody = IkeV1Payloads.buildIpv4IdBody(localIpBytes, protocol = 0, port = 0)
        val hashI = IkeV1Crypto.prf(keys.hash, keys.skeyid, gxi, gxr, ckyI, ckyR, saBody, idBody)
        val m5Plain =
            IkeV1Payloads.encodePayloads(
                listOf(
                    IkePayload(IkeV1Payloads.PAYLOAD_ID, idBody),
                    IkePayload(IkeV1Payloads.PAYLOAD_HASH, hashI),
                ),
            )
        val m5Cipher = IkeV1Crypto.encryptCbc(keys.cipher, keys.encKey, keys.iv, m5Plain)
        keys.iv = m5Cipher.copyOfRange(m5Cipher.size - keys.cipher.blockSize, m5Cipher.size)
        val msg5 =
            IkeV1Payloads.encodeIsakmpMessage(
                ckyI = ckyI,
                ckyR = ckyR,
                exchangeType = IkeV1Payloads.EXCHANGE_MAIN_MODE,
                flags = IkeV1Payloads.FLAG_ENCRYPTION,
                messageId = 0L,
                firstPayloadType = IkeV1Payloads.PAYLOAD_ID,
                payloadBytes = m5Cipher,
            )
        val msg6 = sendAndReceiveIke(sock4500, msg5, isNatt = true, timeoutMs = timeoutMs) ?: return false
        val m6Cipher = msg6.copyOfRange(28, msg6.size)
        if (m6Cipher.size < keys.cipher.blockSize) return false
        val m6Plain = IkeV1Crypto.decryptCbc(keys.cipher, keys.encKey, keys.iv, m6Cipher)
        keys.iv = m6Cipher.copyOfRange(m6Cipher.size - keys.cipher.blockSize, m6Cipher.size)
        val m6Payloads = IkeV1Payloads.decodePayloads(msg6[16].toInt() and 0xFF, m6Plain, 0)
        if (m6Payloads.none { it.type == IkeV1Payloads.PAYLOAD_HASH }) {
            logger.log(
                LogSource.CHARON,
                LogLevel.ERROR,
                "Phase 1 auth failed (msg6 payloads=${m6Payloads.map { it.type }}; check PSK)",
            )
            return false
        }
        logger.log(LogSource.CHARON, LogLevel.INFO, "Phase 1 IKE_SA established over NAT-T UDP 4500")
        return true
    }

    private fun runQuickMode(
        sock4500: DatagramSocket,
        p1: Phase1Keys,
        timeoutMs: Int,
    ): Boolean {
        val msgId = (random.nextInt().toLong() and 0x7FFFFFFFL).coerceAtLeast(1L)
        val inboundSpi = (random.nextInt().toLong() and 0x7FFFFFFFL).coerceAtLeast(0x100L)
        val encapMode = if (useRfc3947) 4 else 61444
        val natOaType = if (useRfc3947) IkeV1Payloads.PAYLOAD_NAT_OA else IkeV1Payloads.PAYLOAD_NAT_OA_DRAFT

        val pfsPair = IkeV1Crypto.generateDhKeyPair(IkeDhGroup.MODP1024)
        val qmNi = ByteCodec.randomBytes(20)
        val qmSaBody = IkeV1Payloads.buildPhase2SaBody(inboundSpi, encapMode)
        val idCi = IkeV1Payloads.buildIpv4IdBody(localIpBytes, IkeV1Crypto.IP_PROTO_UDP, port = 0)
        val idCr = IkeV1Payloads.buildIpv4IdBody(serverAddress.address, IkeV1Crypto.IP_PROTO_UDP, port = remoteL2tpPort)

        val tailPayloads =
            listOf(
                IkePayload(IkeV1Payloads.PAYLOAD_SA, qmSaBody),
                IkePayload(IkeV1Payloads.PAYLOAD_NONCE, qmNi),
                IkePayload(IkeV1Payloads.PAYLOAD_KE, pfsPair.publicKeyBytes),
                IkePayload(IkeV1Payloads.PAYLOAD_ID, idCi),
                IkePayload(IkeV1Payloads.PAYLOAD_ID, idCr),
                IkePayload(natOaType, IkeV1Payloads.buildNatOaBody(localIpBytes)),
                IkePayload(natOaType, IkeV1Payloads.buildNatOaBody(serverAddress.address)),
            )
        val hash1 =
            IkeV1Crypto.prf(
                p1.hash,
                p1.skeyidA,
                ByteCodec.u32Bytes(msgId),
                IkeV1Payloads.encodePayloads(tailPayloads),
            )
        val m1Plain = IkeV1Payloads.encodePayloads(listOf(IkePayload(IkeV1Payloads.PAYLOAD_HASH, hash1)) + tailPayloads)

        var qmIv = IkeV1Crypto.derivePhase2Iv(p1, msgId)
        val m1Cipher = IkeV1Crypto.encryptCbc(p1.cipher, p1.encKey, qmIv, m1Plain)
        qmIv = m1Cipher.copyOfRange(m1Cipher.size - p1.cipher.blockSize, m1Cipher.size)
        val qm1 =
            IkeV1Payloads.encodeIsakmpMessage(
                ckyI = ckyI,
                ckyR = ckyR,
                exchangeType = IkeV1Payloads.EXCHANGE_QUICK_MODE,
                flags = IkeV1Payloads.FLAG_ENCRYPTION,
                messageId = msgId,
                firstPayloadType = IkeV1Payloads.PAYLOAD_HASH,
                payloadBytes = m1Cipher,
            )

        val qm2 = sendAndReceiveIke(sock4500, qm1, isNatt = true, timeoutMs = timeoutMs) ?: return false
        val m2Cipher = qm2.copyOfRange(28, qm2.size)
        if (m2Cipher.size < p1.cipher.blockSize) return false
        val m2Plain = IkeV1Crypto.decryptCbc(p1.cipher, p1.encKey, qmIv, m2Cipher)
        qmIv = m2Cipher.copyOfRange(m2Cipher.size - p1.cipher.blockSize, m2Cipher.size)
        val m2Payloads = IkeV1Payloads.decodePayloads(qm2[16].toInt() and 0xFF, m2Plain, 0)

        val parsed = parseQuickModeResponse(m2Payloads) ?: return false
        val outboundSpi = parsed.outboundSpi
        val chosenP2 = parsed.proposal
        val qmNr = parsed.nr
        val respKe = parsed.peerKe
        val pfsGxy =
            if (chosenP2.pfsGroup != null && respKe != null) {
                IkeV1Crypto.computeDhSharedSecret(pfsPair, respKe)
            } else {
                null
            }

        val hash3 = IkeV1Crypto.prf(p1.hash, p1.skeyidA, byteArrayOf(0), ByteCodec.u32Bytes(msgId), qmNi, qmNr)
        val m3Plain = IkeV1Payloads.encodePayloads(listOf(IkePayload(IkeV1Payloads.PAYLOAD_HASH, hash3)))
        val m3Cipher = IkeV1Crypto.encryptCbc(p1.cipher, p1.encKey, qmIv, m3Plain)
        val qm3 =
            IkeV1Payloads.encodeIsakmpMessage(
                ckyI = ckyI,
                ckyR = ckyR,
                exchangeType = IkeV1Payloads.EXCHANGE_QUICK_MODE,
                flags = IkeV1Payloads.FLAG_ENCRYPTION,
                messageId = msgId,
                firstPayloadType = IkeV1Payloads.PAYLOAD_HASH,
                payloadBytes = m3Cipher,
            )
        sendIkeRaw(sock4500, qm3, isNatt = true)

        inboundSa =
            IkeV1Crypto.deriveEspKeymat(
                EspKeymatInput(p1.hash, p1.skeyidD, pfsGxy, inboundSpi, qmNi, qmNr, chosenP2.cipher, chosenP2.hash),
            )
        outboundSa =
            IkeV1Crypto.deriveEspKeymat(
                EspKeymatInput(p1.hash, p1.skeyidD, pfsGxy, outboundSpi, qmNi, qmNr, chosenP2.cipher, chosenP2.hash),
            )
        logger.log(
            LogSource.CHARON,
            LogLevel.INFO,
            "Phase 2 ESP CHILD_SA established (${chosenP2.cipher}/${chosenP2.hash}, " +
                "SPI in=${inboundSpi.toString(16)} out=${outboundSpi.toString(16)})",
        )
        return true
    }

    private fun parseQuickModeResponse(payloads: List<IkePayload>): QuickModeParsed? {
        val respSa = payloads.firstOrNull { it.type == IkeV1Payloads.PAYLOAD_SA }?.body
        val qmNr = payloads.firstOrNull { it.type == IkeV1Payloads.PAYLOAD_NONCE }?.body
        val chosen = respSa?.let { IkeV1Payloads.parseChosenPhase2(it) }
        val respKe = payloads.firstOrNull { it.type == IkeV1Payloads.PAYLOAD_KE }?.body
        return if (chosen != null && qmNr != null) {
            QuickModeParsed(chosen.first, chosen.second, qmNr, respKe)
        } else {
            null
        }
    }

    private fun handleNattIncoming(
        sock: DatagramSocket,
        sa: EspSaKeys,
        data: ByteArray,
    ): ByteArray? {
        if (data.size == 1 && data[0] == 0xFF.toByte()) return null
        if (data.size >= 32 && ByteCodec.readU32(data, 0) == 0L) {
            handleInboundIke(sock, data.copyOfRange(4, data.size))
            return null
        }
        return IkeV1Crypto.unwrapEspTransportUdp(sa, data)
    }

    private fun handleInboundIke(
        sock: DatagramSocket,
        ikePacket: ByteArray,
    ) {
        val p1 = phase1Keys ?: return
        val validInfo =
            ikePacket.size >= 28 + p1.cipher.blockSize &&
                (ikePacket[18].toInt() and 0xFF) == IkeV1Payloads.EXCHANGE_INFO &&
                ((ikePacket[19].toInt() and 0xFF) and IkeV1Payloads.FLAG_ENCRYPTION) != 0
        if (!validInfo) return

        val msgId = ByteCodec.readU32(ikePacket, 20)
        val plain =
            IkeV1Crypto.decryptCbc(
                p1.cipher,
                p1.encKey,
                IkeV1Crypto.derivePhase2Iv(p1, msgId),
                ikePacket.copyOfRange(28, ikePacket.size),
            )
        val payloads = IkeV1Payloads.decodePayloads(ikePacket[16].toInt() and 0xFF, plain, 0)
        val notify = payloads.firstOrNull { it.type == IkeV1Payloads.PAYLOAD_NOTIFY }?.body ?: return
        if (notify.size >= 12 && ByteCodec.readU16(notify, 6) == IkeV1Payloads.NOTIFY_DPD_R_U_THERE) {
            val seqOffset = 8 + (notify[5].toInt() and 0xFF)
            if (seqOffset + 4 <= notify.size) {
                sendDpdAck(sock, p1, notify.copyOfRange(seqOffset, seqOffset + 4))
            }
        }
    }

    private fun sendDpdAck(
        sock: DatagramSocket,
        p1: Phase1Keys,
        seqBytes: ByteArray,
    ) {
        val msgId = (random.nextInt().toLong() and 0x7FFFFFFFL).coerceAtLeast(1L)
        val notifyBody =
            ByteCodec.concat(
                ByteCodec.u32Bytes(1L),
                byteArrayOf(1, 16),
                ByteCodec.u16Bytes(IkeV1Payloads.NOTIFY_DPD_R_U_THERE_ACK),
                ckyI,
                ckyR,
                seqBytes,
            )
        val notifyPayload = IkePayload(IkeV1Payloads.PAYLOAD_NOTIFY, notifyBody)
        val encodedTail = IkeV1Payloads.encodePayloads(listOf(notifyPayload))
        val hash = IkeV1Crypto.prf(p1.hash, p1.skeyidA, ByteCodec.u32Bytes(msgId), encodedTail)
        val plain = IkeV1Payloads.encodePayloads(listOf(IkePayload(IkeV1Payloads.PAYLOAD_HASH, hash), notifyPayload))
        val iv = IkeV1Crypto.derivePhase2Iv(p1, msgId)
        val encrypted = IkeV1Crypto.encryptCbc(p1.cipher, p1.encKey, iv, plain)
        val msg =
            IkeV1Payloads.encodeIsakmpMessage(
                ckyI = ckyI,
                ckyR = ckyR,
                exchangeType = IkeV1Payloads.EXCHANGE_INFO,
                flags = IkeV1Payloads.FLAG_ENCRYPTION,
                messageId = msgId,
                firstPayloadType = IkeV1Payloads.PAYLOAD_HASH,
                payloadBytes = encrypted,
            )
        sendIkeRaw(sock, msg, isNatt = true)
    }

    private fun sendDeleteNotifications() {
        val sock = socket4500 ?: return
        val p1 = phase1Keys ?: return
        val spi = inboundSa?.spi ?: return
        val msgId = (random.nextInt().toLong() and 0x7FFFFFFFL).coerceAtLeast(1L)
        val delBody =
            ByteCodec.concat(
                ByteCodec.u32Bytes(1L),
                byteArrayOf(3, 4),
                ByteCodec.u16Bytes(1),
                ByteCodec.u32Bytes(spi),
            )
        val delPayload = IkePayload(IkeV1Payloads.PAYLOAD_DELETE, delBody)
        val hash =
            IkeV1Crypto.prf(
                p1.hash,
                p1.skeyidA,
                ByteCodec.u32Bytes(msgId),
                IkeV1Payloads.encodePayloads(listOf(delPayload)),
            )
        val plain = IkeV1Payloads.encodePayloads(listOf(IkePayload(IkeV1Payloads.PAYLOAD_HASH, hash), delPayload))
        val encrypted = IkeV1Crypto.encryptCbc(p1.cipher, p1.encKey, IkeV1Crypto.derivePhase2Iv(p1, msgId), plain)
        val msg =
            IkeV1Payloads.encodeIsakmpMessage(
                ckyI = ckyI,
                ckyR = ckyR,
                exchangeType = IkeV1Payloads.EXCHANGE_INFO,
                flags = IkeV1Payloads.FLAG_ENCRYPTION,
                messageId = msgId,
                firstPayloadType = IkeV1Payloads.PAYLOAD_HASH,
                payloadBytes = encrypted,
            )
        sendIkeRaw(sock, msg, isNatt = true)
    }

    private fun maybeSendNatTKeepalive(sock: DatagramSocket) {
        val now = System.currentTimeMillis()
        if (now - lastKeepaliveMs >= NATT_KEEPALIVE_MS) {
            lastKeepaliveMs = now
            runCatching { sock.send(DatagramPacket(byteArrayOf(0xFF.toByte()), 1)) }
        }
    }

    private fun sendAndReceiveIke(
        sock: DatagramSocket,
        ikePacket: ByteArray,
        isNatt: Boolean,
        timeoutMs: Int,
    ): ByteArray? {
        val deadline = System.currentTimeMillis() + timeoutMs
        val expectedExchange = ikePacket[18].toInt() and 0xFF
        val expectedMsgId = ByteCodec.readU32(ikePacket, 20)
        val buf = ByteArray(4096)
        var nextResendMs = 0L

        while (!closed && System.currentTimeMillis() < deadline) {
            val now = System.currentTimeMillis()
            if (now >= nextResendMs) {
                sendIkeRaw(sock, ikePacket, isNatt)
                nextResendMs = now + 2_000L
            }
            val matched = receiveIkePacketOnce(sock, buf, isNatt, expectedExchange, expectedMsgId)
            if (matched != null) return matched
        }
        logger.log(
            LogSource.CHARON,
            LogLevel.ERROR,
            "Timed out waiting for IKEv1 response (exchange=$expectedExchange)",
        )
        return null
    }

    private fun receiveIkePacketOnce(
        sock: DatagramSocket,
        buf: ByteArray,
        isNatt: Boolean,
        expectedExchange: Int,
        expectedMsgId: Long,
    ): ByteArray? {
        val dp = DatagramPacket(buf, buf.size)
        return try {
            sock.soTimeout = 1_000
            sock.receive(dp)
            val raw = buf.copyOf(dp.length)
            val stripped =
                if (isNatt && raw.size > 4 && ByteCodec.readU32(raw, 0) == 0L) {
                    raw.copyOfRange(4, raw.size)
                } else {
                    raw
                }
            if (stripped.size < 28) return null
            val ex = stripped[18].toInt() and 0xFF
            val rxMsgId = ByteCodec.readU32(stripped, 20)
            val matched =
                ex == expectedExchange &&
                    (expectedExchange != IkeV1Payloads.EXCHANGE_QUICK_MODE || rxMsgId == expectedMsgId)
            if (matched) {
                stripped
            } else {
                logger.log(
                    LogSource.CHARON,
                    LogLevel.INFO,
                    "Ignoring IKE packet exchange=$ex msgId=$rxMsgId while awaiting exchange=$expectedExchange",
                )
                null
            }
        } catch (_: SocketTimeoutException) {
            null
        }
    }

    private fun sendIkeRaw(
        sock: DatagramSocket,
        ikePacket: ByteArray,
        isNatt: Boolean,
    ) {
        val wire = if (isNatt) ByteCodec.concat(ByteArray(4), ikePacket) else ikePacket
        sock.send(DatagramPacket(wire, wire.size))
    }

    companion object {
        private const val IKE_PORT = 500
        private const val NATT_PORT = 4500
        private const val NATT_KEEPALIVE_MS = 20_000L
    }
}

private data class QuickModeParsed(
    val outboundSpi: Long,
    val proposal: Phase2Proposal,
    val nr: ByteArray,
    val peerKe: ByteArray?,
)
