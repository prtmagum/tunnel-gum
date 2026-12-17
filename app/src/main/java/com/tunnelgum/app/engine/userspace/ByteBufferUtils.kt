package com.tunnelgum.app.engine.userspace

import com.tunnelgum.app.domain.model.LogLevel
import com.tunnelgum.app.domain.model.LogSource
import java.io.ByteArrayOutputStream
import java.security.SecureRandom

interface UserspaceLogger {
    fun log(
        source: LogSource,
        level: LogLevel,
        message: String,
    )
}

interface PacketTransport {
    fun send(packet: ByteArray)

    fun receive(timeoutMs: Int): ByteArray?

    fun close()
}

object ByteCodec {
    private val secureRandom = SecureRandom()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

    fun readU16(
        data: ByteArray,
        offset: Int,
    ): Int = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    fun readU32(
        data: ByteArray,
        offset: Int,
    ): Long =
        ((data[offset].toLong() and 0xFF) shl 24) or
            ((data[offset + 1].toLong() and 0xFF) shl 16) or
            ((data[offset + 2].toLong() and 0xFF) shl 8) or
            (data[offset + 3].toLong() and 0xFF)

    fun writeU16(
        out: ByteArrayOutputStream,
        value: Int,
    ) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    fun writeU32(
        out: ByteArrayOutputStream,
        value: Long,
    ) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    fun u16Bytes(value: Int): ByteArray =
        byteArrayOf(
            ((value ushr 8) and 0xFF).toByte(),
            (value and 0xFF).toByte(),
        )

    fun u32Bytes(value: Long): ByteArray =
        byteArrayOf(
            ((value ushr 24) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            (value and 0xFF).toByte(),
        )

    fun concat(vararg chunks: ByteArray): ByteArray {
        val total = chunks.sumOf { it.size }
        val result = ByteArray(total)
        var pos = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, result, pos, chunk.size)
            pos += chunk.size
        }
        return result
    }

    fun formatIpv4(
        bytes: ByteArray,
        offset: Int = 0,
    ): String =
        "${bytes[offset].toInt() and 0xFF}." +
            "${bytes[offset + 1].toInt() and 0xFF}." +
            "${bytes[offset + 2].toInt() and 0xFF}." +
            "${bytes[offset + 3].toInt() and 0xFF}"

    fun parseIpv4(ip: String): ByteArray {
        val parts = ip.trim().split('.')
        require(parts.size == 4) { "Invalid IPv4 address: $ip" }
        return ByteArray(4) { idx -> (parts[idx].toInt() and 0xFF).toByte() }
    }

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
}
