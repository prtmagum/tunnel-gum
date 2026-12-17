package com.tunnelgum.app.engine.userspace

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

data class IkePayload(
    val type: Int,
    val body: ByteArray,
)

data class Phase1Proposal(
    val transformNum: Int,
    val cipher: IkeCipherAlg,
    val hash: IkeHashAlg,
    val dhGroup: IkeDhGroup,
)

data class Phase2Proposal(
    val transformNum: Int,
    val cipher: IkeCipherAlg,
    val hash: IkeHashAlg,
    val pfsGroup: IkeDhGroup?,
)

/**
 * RFC 2408 / 2409 / 3947 ISAKMP & IKEv1 wire payload encoder/decoder.
 */
object IkeV1Payloads {
    const val PAYLOAD_NONE = 0
    const val PAYLOAD_SA = 1
    const val PAYLOAD_PROPOSAL = 2
    const val PAYLOAD_TRANSFORM = 3
    const val PAYLOAD_KE = 4
    const val PAYLOAD_ID = 5
    const val PAYLOAD_HASH = 8
    const val PAYLOAD_NONCE = 10
    const val PAYLOAD_NOTIFY = 11
    const val PAYLOAD_DELETE = 12
    const val PAYLOAD_VID = 13
    const val PAYLOAD_NAT_D = 20
    const val PAYLOAD_NAT_OA = 21
    const val PAYLOAD_NAT_D_DRAFT = 130
    const val PAYLOAD_NAT_OA_DRAFT = 131

    const val EXCHANGE_MAIN_MODE = 2
    const val EXCHANGE_INFO = 5
    const val EXCHANGE_QUICK_MODE = 32

    const val FLAG_ENCRYPTION = 0x01
    const val NOTIFY_DPD_R_U_THERE = 36136
    const val NOTIFY_DPD_R_U_THERE_ACK = 36137

    val VID_RFC3947: ByteArray = md5Ascii("RFC 3947")
    val VID_NATT_DRAFT02: ByteArray = md5Ascii("draft-ietf-ipsec-nat-t-ike-02\n")
    val VID_DPD: ByteArray =
        byteArrayOf(
            0xAF.toByte(),
            0xCA.toByte(),
            0xD7.toByte(),
            0x13,
            0x68,
            0xA1.toByte(),
            0xF1.toByte(),
            0xC9.toByte(),
            0x6B,
            0x86.toByte(),
            0x96.toByte(),
            0xFC.toByte(),
            0x77,
            0x57,
            0x01,
            0x00,
        )

    val DEFAULT_PHASE1_PROPOSALS =
        listOf(
            Phase1Proposal(1, IkeCipherAlg.AES256, IkeHashAlg.SHA1, IkeDhGroup.MODP1024),
            Phase1Proposal(2, IkeCipherAlg.AES128, IkeHashAlg.SHA1, IkeDhGroup.MODP1024),
            Phase1Proposal(3, IkeCipherAlg.AES256, IkeHashAlg.SHA256, IkeDhGroup.MODP2048),
            Phase1Proposal(4, IkeCipherAlg.AES128, IkeHashAlg.SHA256, IkeDhGroup.MODP2048),
            Phase1Proposal(5, IkeCipherAlg.AES256, IkeHashAlg.SHA1, IkeDhGroup.MODP2048),
            Phase1Proposal(6, IkeCipherAlg.AES128, IkeHashAlg.SHA1, IkeDhGroup.MODP2048),
            Phase1Proposal(7, IkeCipherAlg.DES3, IkeHashAlg.SHA1, IkeDhGroup.MODP1024),
        )

    val DEFAULT_PHASE2_PROPOSALS =
        listOf(
            Phase2Proposal(1, IkeCipherAlg.AES256, IkeHashAlg.SHA1, IkeDhGroup.MODP1024),
            Phase2Proposal(2, IkeCipherAlg.AES128, IkeHashAlg.SHA1, IkeDhGroup.MODP1024),
            Phase2Proposal(3, IkeCipherAlg.AES256, IkeHashAlg.SHA1, null),
            Phase2Proposal(4, IkeCipherAlg.AES128, IkeHashAlg.SHA1, null),
            Phase2Proposal(5, IkeCipherAlg.AES256, IkeHashAlg.SHA256, null),
            Phase2Proposal(6, IkeCipherAlg.AES128, IkeHashAlg.SHA256, null),
            Phase2Proposal(7, IkeCipherAlg.DES3, IkeHashAlg.SHA1, null),
        )

    fun encodeIsakmpMessage(
        ckyI: ByteArray,
        ckyR: ByteArray,
        exchangeType: Int,
        flags: Int,
        messageId: Long,
        firstPayloadType: Int,
        payloadBytes: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream(28 + payloadBytes.size)
        out.write(ckyI)
        out.write(ckyR)
        out.write(firstPayloadType and 0xFF)
        out.write(0x10) // Version 1.0
        out.write(exchangeType and 0xFF)
        out.write(flags and 0xFF)
        ByteCodec.writeU32(out, messageId)
        ByteCodec.writeU32(out, (28 + payloadBytes.size).toLong())
        out.write(payloadBytes)
        return out.toByteArray()
    }

    fun encodePayloads(payloads: List<IkePayload>): ByteArray {
        val out = ByteArrayOutputStream()
        payloads.forEachIndexed { idx, payload ->
            val nextType = if (idx + 1 < payloads.size) payloads[idx + 1].type else PAYLOAD_NONE
            out.write(nextType and 0xFF)
            out.write(0)
            ByteCodec.writeU16(out, 4 + payload.body.size)
            out.write(payload.body)
        }
        return out.toByteArray()
    }

    fun decodePayloads(
        firstPayloadType: Int,
        data: ByteArray,
        startOffset: Int = 0,
    ): List<IkePayload> {
        val result = mutableListOf<IkePayload>()
        var currentType = firstPayloadType
        var pos = startOffset
        while (currentType != PAYLOAD_NONE && pos + 4 <= data.size) {
            val nextType = data[pos].toInt() and 0xFF
            val len = ByteCodec.readU16(data, pos + 2)
            if (len < 4 || pos + len > data.size) break
            result += IkePayload(currentType, data.copyOfRange(pos + 4, pos + len))
            pos += len
            currentType = nextType
        }
        return result
    }

    fun buildPhase1SaBody(proposals: List<Phase1Proposal> = DEFAULT_PHASE1_PROPOSALS): ByteArray {
        val transformsOut = ByteArrayOutputStream()
        proposals.forEachIndexed { idx, prop ->
            val attrs = buildPhase1TransformAttrs(prop)
            val isLast = idx == proposals.lastIndex
            transformsOut.write(if (isLast) 0 else PAYLOAD_TRANSFORM)
            transformsOut.write(0)
            ByteCodec.writeU16(transformsOut, 8 + attrs.size)
            transformsOut.write(prop.transformNum)
            transformsOut.write(1) // KEY_IKE
            ByteCodec.writeU16(transformsOut, 0)
            transformsOut.write(attrs)
        }
        val transformsBytes = transformsOut.toByteArray()
        val propOut = ByteArrayOutputStream()
        propOut.write(0) // last proposal
        propOut.write(0)
        ByteCodec.writeU16(propOut, 8 + transformsBytes.size)
        propOut.write(1) // proposal #1
        propOut.write(1) // PROTO_ISAKMP
        propOut.write(0) // SPI size
        propOut.write(proposals.size)
        propOut.write(transformsBytes)

        val saOut = ByteArrayOutputStream()
        ByteCodec.writeU32(saOut, 1L) // IPsec DOI
        ByteCodec.writeU32(saOut, 1L) // SIT_IDENTITY_ONLY
        saOut.write(propOut.toByteArray())
        return saOut.toByteArray()
    }

    fun parseChosenPhase1Proposal(saBody: ByteArray): Phase1Proposal? {
        if (saBody.size < 16) return null
        val spiSize = saBody[14].toInt() and 0xFF
        val transformStart = 16 + spiSize
        if (transformStart + 8 > saBody.size) return null
        val chosenNum = saBody[transformStart + 4].toInt() and 0xFF
        val transformEnd = (transformStart + ByteCodec.readU16(saBody, transformStart + 2)).coerceAtMost(saBody.size)
        val attrs = parseTransformTvAttrs(saBody, transformStart + 8, transformEnd)

        val cipher =
            when (attrs[1]) {
                5 -> IkeCipherAlg.DES3
                7 -> if (attrs[14] == 256) IkeCipherAlg.AES256 else IkeCipherAlg.AES128
                else -> return null
            }
        val hash =
            when (attrs[2]) {
                4 -> IkeHashAlg.SHA256
                else -> IkeHashAlg.SHA1
            }
        val dhGroup =
            when (attrs[4]) {
                5 -> IkeDhGroup.MODP1536
                14 -> IkeDhGroup.MODP2048
                else -> IkeDhGroup.MODP1024
            }
        return Phase1Proposal(chosenNum, cipher, hash, dhGroup)
    }

    fun buildPhase2SaBody(
        inboundSpi: Long,
        udpEncapMode: Int,
        proposals: List<Phase2Proposal> = DEFAULT_PHASE2_PROPOSALS,
    ): ByteArray {
        val transformsOut = ByteArrayOutputStream()
        proposals.forEachIndexed { idx, prop ->
            val attrs = buildPhase2TransformAttrs(prop, udpEncapMode)
            val isLast = idx == proposals.lastIndex
            transformsOut.write(if (isLast) 0 else PAYLOAD_TRANSFORM)
            transformsOut.write(0)
            ByteCodec.writeU16(transformsOut, 8 + attrs.size)
            transformsOut.write(prop.transformNum)
            transformsOut.write(prop.cipher.espId)
            ByteCodec.writeU16(transformsOut, 0)
            transformsOut.write(attrs)
        }
        val transformsBytes = transformsOut.toByteArray()
        val propOut = ByteArrayOutputStream()
        propOut.write(0)
        propOut.write(0)
        ByteCodec.writeU16(propOut, 12 + transformsBytes.size)
        propOut.write(1) // proposal #1
        propOut.write(3) // PROTO_IPSEC_ESP
        propOut.write(4) // SPI size = 4
        propOut.write(proposals.size)
        ByteCodec.writeU32(propOut, inboundSpi)
        propOut.write(transformsBytes)

        val saOut = ByteArrayOutputStream()
        ByteCodec.writeU32(saOut, 1L)
        ByteCodec.writeU32(saOut, 1L)
        saOut.write(propOut.toByteArray())
        return saOut.toByteArray()
    }

    fun parseChosenPhase2(saBody: ByteArray): Pair<Long, Phase2Proposal>? {
        if (saBody.size < 20) return null
        val spiSize = saBody[14].toInt() and 0xFF
        if (spiSize != 4) return null
        val outboundSpi = ByteCodec.readU32(saBody, 16)
        val transformStart = 20
        if (transformStart + 8 > saBody.size) return null
        val chosenNum = saBody[transformStart + 4].toInt() and 0xFF
        val transformId = saBody[transformStart + 5].toInt() and 0xFF
        val transformEnd = (transformStart + ByteCodec.readU16(saBody, transformStart + 2)).coerceAtMost(saBody.size)
        val attrs = parseTransformTvAttrs(saBody, transformStart + 8, transformEnd)

        val cipher =
            when (transformId) {
                3 -> IkeCipherAlg.DES3
                12 -> if (attrs[6] == 256) IkeCipherAlg.AES256 else IkeCipherAlg.AES128
                else -> return null
            }
        val hash =
            when (attrs[5]) {
                5 -> IkeHashAlg.SHA256
                else -> IkeHashAlg.SHA1
            }
        val pfs =
            when (attrs[3]) {
                2 -> IkeDhGroup.MODP1024
                5 -> IkeDhGroup.MODP1536
                14 -> IkeDhGroup.MODP2048
                else -> null
            }
        return outboundSpi to Phase2Proposal(chosenNum, cipher, hash, pfs)
    }

    private fun parseTransformTvAttrs(
        data: ByteArray,
        start: Int,
        end: Int,
    ): Map<Int, Int> {
        val attrs = mutableMapOf<Int, Int>()
        var pos = start
        while (pos + 4 <= end) {
            val typeField = ByteCodec.readU16(data, pos)
            val isTv = (typeField and 0x8000) != 0
            val attrType = typeField and 0x7FFF
            val valOrLen = ByteCodec.readU16(data, pos + 2)
            if (isTv) {
                attrs[attrType] = valOrLen
                pos += 4
            } else {
                pos += 4 + valOrLen
            }
        }
        return attrs
    }

    fun buildIpv4IdBody(
        ipBytes: ByteArray,
        protocol: Int,
        port: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream(8)
        out.write(1) // ID_IPV4_ADDR
        out.write(protocol and 0xFF)
        ByteCodec.writeU16(out, port)
        out.write(ipBytes)
        return out.toByteArray()
    }

    fun buildNatOaBody(ipBytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8)
        out.write(1) // ID_IPV4_ADDR
        out.write(0)
        ByteCodec.writeU16(out, 0)
        out.write(ipBytes)
        return out.toByteArray()
    }

    private fun buildPhase1TransformAttrs(prop: Phase1Proposal): ByteArray {
        val out = ByteArrayOutputStream()
        writeTvAttr(out, 1, prop.cipher.ikeId) // Encryption
        if (prop.cipher != IkeCipherAlg.DES3) {
            writeTvAttr(out, 14, prop.cipher.keyLenBytes * 8) // Key length in bits
        }
        writeTvAttr(out, 2, prop.hash.ikeId) // Hash
        writeTvAttr(out, 3, 1) // Auth = PSK
        writeTvAttr(out, 4, prop.dhGroup.groupId) // DH Group
        writeTvAttr(out, 11, 1) // Life type = seconds
        writeTvAttr(out, 12, 28800) // Life duration = 8h
        return out.toByteArray()
    }

    private fun buildPhase2TransformAttrs(
        prop: Phase2Proposal,
        encapMode: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        writeTvAttr(out, 1, 1) // Life type = seconds
        writeTvAttr(out, 2, 3600) // Life duration = 1h
        writeTvAttr(out, 4, encapMode) // Encapsulation mode (UDP-Encapsulated-Transport)
        writeTvAttr(out, 5, prop.hash.espAuthId) // Auth algorithm
        if (prop.cipher != IkeCipherAlg.DES3) {
            writeTvAttr(out, 6, prop.cipher.keyLenBytes * 8) // Key length in bits
        }
        prop.pfsGroup?.let { group ->
            writeTvAttr(out, 3, group.groupId) // PFS Group Description
        }
        return out.toByteArray()
    }

    private fun writeTvAttr(
        out: ByteArrayOutputStream,
        type: Int,
        value: Int,
    ) {
        ByteCodec.writeU16(out, 0x8000 or type)
        ByteCodec.writeU16(out, value)
    }

    private fun md5Ascii(text: String): ByteArray =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.US_ASCII))
}
