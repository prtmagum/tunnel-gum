package com.tunnelgum.app.engine.userspace

import java.math.BigInteger
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class IkeHashAlg(
    val ikeId: Int,
    val espAuthId: Int,
    val hmacName: String,
    val digestName: String,
    val digestLen: Int,
    val espIcvLen: Int,
) {
    SHA1(2, 2, "HmacSHA1", "SHA-1", 20, 12),
    SHA256(4, 5, "HmacSHA256", "SHA-256", 32, 16),
}

enum class IkeCipherAlg(
    val ikeId: Int,
    val espId: Int,
    val jcaCipher: String,
    val jcaKeyAlg: String,
    val keyLenBytes: Int,
    val blockSize: Int,
) {
    AES128(7, 12, "AES/CBC/NoPadding", "AES", 16, 16),
    AES256(7, 12, "AES/CBC/NoPadding", "AES", 32, 16),
    DES3(5, 3, "DESede/CBC/NoPadding", "DESede", 24, 8),
}

enum class IkeDhGroup(
    val groupId: Int,
    val keySizeBytes: Int,
    primeHex: String,
) {
    MODP1024(
        groupId = 2,
        keySizeBytes = 128,
        primeHex =
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1" +
                "29024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
                "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245" +
                "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
                "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE65381" +
                "FFFFFFFFFFFFFFFF",
    ),
    MODP1536(
        groupId = 5,
        keySizeBytes = 192,
        primeHex =
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1" +
                "29024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
                "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245" +
                "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
                "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D" +
                "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F" +
                "83655D23DCA3AD961C62F356208552BB9ED529077096966D" +
                "670C354E4ABC9804F1746C08CA237327FFFFFFFFFFFFFFFF",
    ),
    MODP2048(
        groupId = 14,
        keySizeBytes = 256,
        primeHex =
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1" +
                "29024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
                "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245" +
                "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
                "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D" +
                "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F" +
                "83655D23DCA3AD961C62F356208552BB9ED529077096966D" +
                "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
                "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9" +
                "DE2BCBF6955817183995497CEA956AE515D2261898FA0510" +
                "15728E5A8AACAA68FFFFFFFFFFFFFFFF",
    ),
    ;

    val prime: BigInteger = BigInteger(primeHex, 16)
    val generator: BigInteger = BigInteger.valueOf(2)
}

data class DhKeyPair(
    val group: IkeDhGroup,
    val privateKey: BigInteger,
    val publicKeyBytes: ByteArray,
)

data class Phase1KeyInput(
    val psk: ByteArray,
    val ni: ByteArray,
    val nr: ByteArray,
    val gxy: ByteArray,
    val gxi: ByteArray,
    val gxr: ByteArray,
    val ckyI: ByteArray,
    val ckyR: ByteArray,
    val cipher: IkeCipherAlg,
    val hash: IkeHashAlg,
)

data class EspKeymatInput(
    val hash: IkeHashAlg,
    val skeyidD: ByteArray,
    val pfsGxy: ByteArray?,
    val spi: Long,
    val ni: ByteArray,
    val nr: ByteArray,
    val cipher: IkeCipherAlg,
    val espHash: IkeHashAlg,
)

data class Phase1Keys(
    val cipher: IkeCipherAlg,
    val hash: IkeHashAlg,
    val skeyid: ByteArray,
    val skeyidD: ByteArray,
    val skeyidA: ByteArray,
    val skeyidE: ByteArray,
    val encKey: ByteArray,
    var iv: ByteArray,
)

data class EspSaKeys(
    val spi: Long,
    val cipher: IkeCipherAlg,
    val hash: IkeHashAlg,
    val encKey: ByteArray,
    val authKey: ByteArray,
)

/**
 * Pure Kotlin RFC 2409 IKEv1 + RFC 4303 ESP Transport Mode cryptographic primitives.
 */
object IkeV1Crypto {
    fun generateDhKeyPair(group: IkeDhGroup): DhKeyPair {
        val priv = BigInteger(1, ByteCodec.randomBytes(32))
        val pub = group.generator.modPow(priv, group.prime)
        return DhKeyPair(group, priv, toFixedBytes(pub, group.keySizeBytes))
    }

    fun computeDhSharedSecret(
        pair: DhKeyPair,
        peerPublicBytes: ByteArray,
    ): ByteArray {
        val peerPub = BigInteger(1, peerPublicBytes)
        val shared = peerPub.modPow(pair.privateKey, pair.group.prime)
        return toFixedBytes(shared, pair.group.keySizeBytes)
    }

    fun prf(
        hash: IkeHashAlg,
        key: ByteArray,
        vararg inputs: ByteArray,
    ): ByteArray {
        val mac = Mac.getInstance(hash.hmacName)
        mac.init(SecretKeySpec(key, hash.hmacName))
        inputs.forEach { mac.update(it) }
        return mac.doFinal()
    }

    fun digest(
        hash: IkeHashAlg,
        vararg inputs: ByteArray,
    ): ByteArray {
        val md = MessageDigest.getInstance(hash.digestName)
        inputs.forEach { md.update(it) }
        return md.digest()
    }

    fun derivePhase1Keys(input: Phase1KeyInput): Phase1Keys {
        val skeyid = prf(input.hash, input.psk, input.ni, input.nr)
        val skeyidD = prf(input.hash, skeyid, input.gxy, input.ckyI, input.ckyR, byteArrayOf(0))
        val skeyidA = prf(input.hash, skeyid, skeyidD, input.gxy, input.ckyI, input.ckyR, byteArrayOf(1))
        val skeyidE = prf(input.hash, skeyid, skeyidA, input.gxy, input.ckyI, input.ckyR, byteArrayOf(2))

        val encKey = expandKey(input.hash, skeyidE, input.cipher.keyLenBytes)
        val initialIv = digest(input.hash, input.gxi, input.gxr).copyOf(input.cipher.blockSize)
        return Phase1Keys(
            cipher = input.cipher,
            hash = input.hash,
            skeyid = skeyid,
            skeyidD = skeyidD,
            skeyidA = skeyidA,
            skeyidE = skeyidE,
            encKey = encKey,
            iv = initialIv,
        )
    }

    fun derivePhase2Iv(
        phase1: Phase1Keys,
        messageId: Long,
    ): ByteArray = digest(phase1.hash, phase1.iv, ByteCodec.u32Bytes(messageId)).copyOf(phase1.cipher.blockSize)

    fun deriveEspKeymat(input: EspKeymatInput): EspSaKeys {
        val needed = input.cipher.keyLenBytes + input.espHash.digestLen
        val protoByte = byteArrayOf(3) // PROTO_IPSEC_ESP
        val spiBytes = ByteCodec.u32Bytes(input.spi)
        val out = ByteArray(needed)
        var filled = 0
        var prev = ByteArray(0)

        while (filled < needed) {
            val block =
                if (input.pfsGxy != null) {
                    if (prev.isEmpty()) {
                        prf(input.hash, input.skeyidD, input.pfsGxy, protoByte, spiBytes, input.ni, input.nr)
                    } else {
                        prf(input.hash, input.skeyidD, prev, input.pfsGxy, protoByte, spiBytes, input.ni, input.nr)
                    }
                } else {
                    if (prev.isEmpty()) {
                        prf(input.hash, input.skeyidD, protoByte, spiBytes, input.ni, input.nr)
                    } else {
                        prf(input.hash, input.skeyidD, prev, protoByte, spiBytes, input.ni, input.nr)
                    }
                }
            val copyLen = minOf(block.size, needed - filled)
            System.arraycopy(block, 0, out, filled, copyLen)
            filled += copyLen
            prev = block
        }
        return EspSaKeys(
            spi = input.spi,
            cipher = input.cipher,
            hash = input.espHash,
            encKey = out.copyOfRange(0, input.cipher.keyLenBytes),
            authKey = out.copyOfRange(input.cipher.keyLenBytes, needed),
        )
    }

    fun encryptCbc(
        cipherAlg: IkeCipherAlg,
        key: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
    ): ByteArray {
        val rem = plaintext.size % cipherAlg.blockSize
        val padded =
            if (rem == 0) {
                plaintext
            } else {
                val padLen = cipherAlg.blockSize - rem
                ByteCodec.concat(plaintext, ByteArray(padLen))
            }
        val cipher = Cipher.getInstance(cipherAlg.jcaCipher)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, cipherAlg.jcaKeyAlg), IvParameterSpec(iv))
        return cipher.doFinal(padded)
    }

    fun decryptCbc(
        cipherAlg: IkeCipherAlg,
        key: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance(cipherAlg.jcaCipher)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, cipherAlg.jcaKeyAlg), IvParameterSpec(iv))
        return cipher.doFinal(ciphertext)
    }

    fun wrapEspTransportUdp(
        sa: EspSaKeys,
        seqNum: Long,
        srcPort: Int,
        dstPort: Int,
        l2tpPayload: ByteArray,
    ): ByteArray {
        val udpLen = 8 + l2tpPayload.size
        // UDP checksum 0 is valid in IPv4 (RFC 768)
        val udpPacket =
            ByteCodec.concat(
                ByteCodec.u16Bytes(srcPort),
                ByteCodec.u16Bytes(dstPort),
                ByteCodec.u16Bytes(udpLen),
                byteArrayOf(0, 0),
                l2tpPayload,
            )
        val block = sa.cipher.blockSize
        val padLen = (block - ((udpPacket.size + 2) % block)) % block
        val padding = ByteArray(padLen) { idx -> (idx + 1).toByte() }
        val plain = ByteCodec.concat(udpPacket, padding, byteArrayOf(padLen.toByte(), IP_PROTO_UDP.toByte()))

        val iv = ByteCodec.randomBytes(block)
        val encrypted = encryptCbc(sa.cipher, sa.encKey, iv, plain)
        val espAuthData = ByteCodec.concat(ByteCodec.u32Bytes(sa.spi), ByteCodec.u32Bytes(seqNum), iv, encrypted)
        val icv = prf(sa.hash, sa.authKey, espAuthData).copyOf(sa.hash.espIcvLen)
        return ByteCodec.concat(espAuthData, icv)
    }

    fun unwrapEspTransportUdp(
        sa: EspSaKeys,
        espPacket: ByteArray,
    ): ByteArray? {
        val block = sa.cipher.blockSize
        val icvLen = sa.hash.espIcvLen
        val validHeader = espPacket.size >= 8 + block + block + icvLen && ByteCodec.readU32(espPacket, 0) == sa.spi
        if (!validHeader) return null

        val authLen = espPacket.size - icvLen
        val authData = espPacket.copyOfRange(0, authLen)
        val expectedIcv = prf(sa.hash, sa.authKey, authData).copyOf(icvLen)
        val actualIcv = espPacket.copyOfRange(authLen, espPacket.size)
        val ciphertext = espPacket.copyOfRange(8 + block, authLen)
        val validCrypto =
            MessageDigest.isEqual(expectedIcv, actualIcv) &&
                ciphertext.isNotEmpty() &&
                ciphertext.size % block == 0
        if (!validCrypto) return null

        val iv = espPacket.copyOfRange(8, 8 + block)
        val plain = decryptCbc(sa.cipher, sa.encKey, iv, ciphertext)
        val nextHeader = plain[plain.size - 1].toInt() and 0xFF
        val padLen = plain[plain.size - 2].toInt() and 0xFF
        val udpEnd = plain.size - 2 - padLen
        if (nextHeader != IP_PROTO_UDP || udpEnd < 8) return null

        val udpLen = ByteCodec.readU16(plain, 4).coerceAtMost(udpEnd)
        return if (udpLen > 8) plain.copyOfRange(8, udpLen) else null
    }

    private fun expandKey(
        hash: IkeHashAlg,
        skeyidE: ByteArray,
        neededBytes: Int,
    ): ByteArray {
        if (skeyidE.size >= neededBytes) return skeyidE.copyOf(neededBytes)
        val out = ByteArray(neededBytes)
        var prev = prf(hash, skeyidE, byteArrayOf(0))
        var filled = 0
        while (filled < neededBytes) {
            val copyLen = minOf(prev.size, neededBytes - filled)
            System.arraycopy(prev, 0, out, filled, copyLen)
            filled += copyLen
            if (filled < neededBytes) {
                prev = prf(hash, skeyidE, prev)
            }
        }
        return out
    }

    private fun toFixedBytes(
        value: BigInteger,
        size: Int,
    ): ByteArray {
        val raw = value.toByteArray()
        val out = ByteArray(size)
        if (raw.size >= size) {
            System.arraycopy(raw, raw.size - size, out, 0, size)
        } else {
            System.arraycopy(raw, 0, out, size - raw.size, raw.size)
        }
        return out
    }

    const val IP_PROTO_UDP = 17
}
