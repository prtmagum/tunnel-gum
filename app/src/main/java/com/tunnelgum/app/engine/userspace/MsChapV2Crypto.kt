package com.tunnelgum.app.engine.userspace

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

data class MppeMasterKeys(
    val sendKey: ByteArray,
    val recvKey: ByteArray,
)

/**
 * Pure Kotlin RFC 2759 MS-CHAPv2 authentication and RFC 3079 MPPE key derivation.
 * Zero external dependencies — runs identically on JVM unit tests and Android 12+.
 */
object MsChapV2Crypto {
    private val MAGIC_1 = "Magic server to client signing constant".toByteArray(StandardCharsets.US_ASCII)
    private val MAGIC_2 = "Pad to make it do more than one iteration".toByteArray(StandardCharsets.US_ASCII)
    private val MPPE_MASTER_MAGIC = "This is the MPPE Master Key".toByteArray(StandardCharsets.US_ASCII)
    private val MPPE_SEND_MAGIC =
        "On the client side, this is the send key; on the server side, it is the receive key."
            .toByteArray(StandardCharsets.US_ASCII)
    private val MPPE_RECV_MAGIC =
        "On the client side, this is the receive key; on the server side, it is the send key."
            .toByteArray(StandardCharsets.US_ASCII)
    private val SHSPAD1 = ByteArray(40) { 0x00 }
    private val SHSPAD2 = ByteArray(40) { 0xF2.toByte() }

    fun generateNtResponse(
        authenticatorChallenge: ByteArray,
        peerChallenge: ByteArray,
        username: String,
        password: String,
    ): ByteArray {
        val challenge = challengeHash(peerChallenge, authenticatorChallenge, username)
        val pwHash = ntPasswordHash(password)
        return challengeResponse(challenge, pwHash)
    }

    fun generateAuthenticatorResponse(
        password: String,
        ntResponse: ByteArray,
        peerChallenge: ByteArray,
        authenticatorChallenge: ByteArray,
        username: String,
    ): String {
        val pwHash = ntPasswordHash(password)
        val pwHashHash = md4(pwHash)
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(pwHashHash)
        sha1.update(ntResponse)
        sha1.update(MAGIC_1)
        val digest1 = sha1.digest()

        val challenge = challengeHash(peerChallenge, authenticatorChallenge, username)
        sha1.reset()
        sha1.update(digest1)
        sha1.update(challenge)
        sha1.update(MAGIC_2)
        return "S=" + ByteCodec.toHex(sha1.digest())
    }

    fun deriveMppeKeys(
        password: String,
        ntResponse: ByteArray,
    ): MppeMasterKeys {
        val pwHashHash = md4(ntPasswordHash(password))
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(pwHashHash)
        sha1.update(ntResponse)
        sha1.update(MPPE_MASTER_MAGIC)
        val masterKey = sha1.digest().copyOf(16)

        val sendKey = getAsymmetricStartKey(masterKey, MPPE_SEND_MAGIC)
        val recvKey = getAsymmetricStartKey(masterKey, MPPE_RECV_MAGIC)
        return MppeMasterKeys(sendKey = sendKey, recvKey = recvKey)
    }

    private fun getAsymmetricStartKey(
        masterKey: ByteArray,
        magic: ByteArray,
    ): ByteArray {
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(masterKey)
        sha1.update(SHSPAD1)
        sha1.update(magic)
        sha1.update(SHSPAD2)
        return sha1.digest().copyOf(16)
    }

    fun challengeHash(
        peerChallenge: ByteArray,
        authenticatorChallenge: ByteArray,
        username: String,
    ): ByteArray {
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(peerChallenge)
        sha1.update(authenticatorChallenge)
        sha1.update(stripDomain(username).toByteArray(StandardCharsets.US_ASCII))
        return sha1.digest().copyOf(8)
    }

    fun ntPasswordHash(password: String): ByteArray = md4(password.toByteArray(StandardCharsets.UTF_16LE))

    private fun stripDomain(username: String): String {
        val idx = username.lastIndexOf('\\')
        return if (idx >= 0) username.substring(idx + 1) else username
    }

    private fun challengeResponse(
        challenge: ByteArray,
        passwordHash: ByteArray,
    ): ByteArray {
        val padded = ByteArray(21)
        System.arraycopy(passwordHash, 0, padded, 0, minOf(passwordHash.size, 16))
        val out = ByteArray(24)
        System.arraycopy(desEncrypt(challenge, padded.copyOfRange(0, 7)), 0, out, 0, 8)
        System.arraycopy(desEncrypt(challenge, padded.copyOfRange(7, 14)), 0, out, 8, 8)
        System.arraycopy(desEncrypt(challenge, padded.copyOfRange(14, 21)), 0, out, 16, 8)
        return out
    }

    private fun desEncrypt(
        clear8: ByteArray,
        key7: ByteArray,
    ): ByteArray {
        val key8 = expandDesKey(key7)
        val cipher = Cipher.getInstance("DES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key8, "DES"))
        return cipher.doFinal(clear8)
    }

    private fun expandDesKey(k: ByteArray): ByteArray {
        val key =
            byteArrayOf(
                (k[0].toInt() and 0xFE).toByte(),
                (((k[0].toInt() shl 7) or ((k[1].toInt() and 0xFF) ushr 1)) and 0xFE).toByte(),
                (((k[1].toInt() shl 6) or ((k[2].toInt() and 0xFF) ushr 2)) and 0xFE).toByte(),
                (((k[2].toInt() shl 5) or ((k[3].toInt() and 0xFF) ushr 3)) and 0xFE).toByte(),
                (((k[3].toInt() shl 4) or ((k[4].toInt() and 0xFF) ushr 4)) and 0xFE).toByte(),
                (((k[4].toInt() shl 3) or ((k[5].toInt() and 0xFF) ushr 5)) and 0xFE).toByte(),
                (((k[5].toInt() shl 2) or ((k[6].toInt() and 0xFF) ushr 6)) and 0xFE).toByte(),
                ((k[6].toInt() shl 1) and 0xFE).toByte(),
            )
        for (i in key.indices) {
            val b = key[i].toInt() and 0xFE
            key[i] = (b or (Integer.bitCount(b) xor 1 and 1)).toByte()
        }
        return key
    }

    /** RFC 1320 MD4 implementation (not bundled in modern Android JCA). */
    fun md4(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8L
        val padLen = ((55 - input.size) and 63) + 1
        val msg = ByteArray(input.size + padLen + 8)
        System.arraycopy(input, 0, msg, 0, input.size)
        msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) {
            msg[msg.size - 8 + i] = ((bitLen ushr (i * 8)) and 0xFF).toByte()
        }

        val state = intArrayOf(0x67452301, 0xEFCDAB89.toInt(), 0x98BADCFE.toInt(), 0x10325476)
        val x = IntArray(16)
        var offset = 0
        while (offset < msg.size) {
            for (i in 0 until 16) {
                val j = offset + i * 4
                x[i] =
                    (msg[j].toInt() and 0xFF) or
                    ((msg[j + 1].toInt() and 0xFF) shl 8) or
                    ((msg[j + 2].toInt() and 0xFF) shl 16) or
                    ((msg[j + 3].toInt() and 0xFF) shl 24)
            }
            md4Transform(state, x)
            offset += 64
        }
        val out = ByteArray(16)
        for (i in 0 until 4) {
            out[i * 4] = (state[i] and 0xFF).toByte()
            out[i * 4 + 1] = ((state[i] ushr 8) and 0xFF).toByte()
            out[i * 4 + 2] = ((state[i] ushr 16) and 0xFF).toByte()
            out[i * 4 + 3] = ((state[i] ushr 24) and 0xFF).toByte()
        }
        return out
    }

    private fun md4Transform(
        state: IntArray,
        x: IntArray,
    ) {
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]

        val r1Shifts = intArrayOf(3, 7, 11, 19)
        for (i in 0 until 16) {
            val f = (b and c) or (b.inv() and d)
            val tmp = Integer.rotateLeft(a + f + x[i], r1Shifts[i and 3])
            a = d
            d = c
            c = b
            b = tmp
        }
        val r2Order = intArrayOf(0, 4, 8, 12, 1, 5, 9, 13, 2, 6, 10, 14, 3, 7, 11, 15)
        val r2Shifts = intArrayOf(3, 5, 9, 13)
        for (i in 0 until 16) {
            val g = (b and c) or (b and d) or (c and d)
            val tmp = Integer.rotateLeft(a + g + x[r2Order[i]] + 0x5A827999, r2Shifts[i and 3])
            a = d
            d = c
            c = b
            b = tmp
        }
        val r3Order = intArrayOf(0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15)
        val r3Shifts = intArrayOf(3, 9, 11, 15)
        for (i in 0 until 16) {
            val h = b xor c xor d
            val tmp = Integer.rotateLeft(a + h + x[r3Order[i]] + 0x6ED9EBA1, r3Shifts[i and 3])
            a = d
            d = c
            c = b
            b = tmp
        }
        state[0] += a
        state[1] += b
        state[2] += c
        state[3] += d
    }
}
