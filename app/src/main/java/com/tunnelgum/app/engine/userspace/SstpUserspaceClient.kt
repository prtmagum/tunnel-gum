package com.tunnelgum.app.engine.userspace

import com.tunnelgum.app.domain.model.LogLevel
import com.tunnelgum.app.domain.model.LogSource
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.SstpCertMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Pure Kotlin MS-SSTP userspace client over protected TLS SSLSocket.
 * Handles SSTP_DUPLEX_POST, CALL_CONNECT_REQUEST/ACK, Crypto Binding CMK, and PPP data framing.
 */
class SstpUserspaceClient(
    private val profile: Profile,
    private val protectSocket: (Socket) -> Boolean,
    private val logger: UserspaceLogger,
) {
    private var sslSocket: SSLSocket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private var serverCertSha256: ByteArray = ByteArray(32)
    private var serverNonce: ByteArray = ByteArray(32)
    private var cryptoBindingSent = false

    @Volatile
    private var closed = false

    fun establish(timeoutMs: Int = 15_000): Boolean {
        val rawSocket = Socket()
        if (!protectSocket(rawSocket)) {
            rawSocket.close()
            logger.log(LogSource.SSTPC, LogLevel.ERROR, "Failed to protect SSTP TCP socket")
            return false
        }
        rawSocket.connect(InetSocketAddress(profile.serverHost, profile.effectivePort), timeoutMs)
        val sslContext = buildSslContext()
        val tls =
            sslContext.socketFactory.createSocket(
                rawSocket,
                profile.serverHost,
                profile.effectivePort,
                true,
            ) as SSLSocket
        tls.soTimeout = timeoutMs
        tls.startHandshake()

        val peerCert = tls.session.peerCertificates.firstOrNull()
        if (peerCert != null) {
            serverCertSha256 = MessageDigest.getInstance("SHA-256").digest(peerCert.encoded)
        }
        sslSocket = tls
        input = DataInputStream(tls.inputStream)
        output = tls.outputStream

        logger.log(LogSource.SSTPC, LogLevel.INFO, "TLS established to ${profile.endpointDisplay}")
        if (!performHttpDuplexHandshake()) return false
        if (!performCallConnectHandshake()) return false
        tls.soTimeout = 500
        return true
    }

    fun sendPppFrame(pppFrame: ByteArray) {
        val out = output ?: return
        if (closed) return
        val totalLen = 4 + pppFrame.size
        val pkt =
            ByteCodec.concat(
                byteArrayOf(SSTP_VERSION, 0x00),
                ByteCodec.u16Bytes(totalLen),
                pppFrame,
            )
        synchronized(out) {
            out.write(pkt)
            out.flush()
        }
    }

    fun sendCallConnected(mppeKeys: MppeMasterKeys?) {
        if (cryptoBindingSent || closed) return
        cryptoBindingSent = true
        val bindingAttr = buildCryptoBindingAttr(mppeKeys)
        sendControlPacket(MSG_CALL_CONNECTED, listOf(bindingAttr))
        logger.log(LogSource.SSTPC, LogLevel.INFO, "Sent SSTP CALL_CONNECTED with crypto binding")
    }

    fun pollPppFrame(): ByteArray? {
        val dis = input ?: return null
        if (closed) return null
        return try {
            val header = ByteArray(4)
            dis.readFully(header)
            val isControl = (header[1].toInt() and 0x01) != 0
            val length = ByteCodec.readU16(header, 2) and 0x0FFF
            if (length < 4) return null
            val body = ByteArray(length - 4)
            dis.readFully(body)
            if (isControl) {
                handleControlBody(body)
                null
            } else {
                body
            }
        } catch (_: java.net.SocketTimeoutException) {
            null
        }
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { sendControlPacket(MSG_CALL_DISCONNECT, emptyList()) }
        runCatching { sslSocket?.close() }
    }

    private fun performHttpDuplexHandshake(): Boolean {
        val out = output ?: return false
        val dis = input ?: return false
        val guid = UUID.randomUUID().toString().uppercase()
        val req =
            "SSTP_DUPLEX_POST /sra_{BA195980-CD49-458b-9E23-C84EE0ADCD75}/ HTTP/1.1\r\n" +
                "Host: ${profile.serverHost}\r\n" +
                "Content-Length: 18446744073709551615\r\n" +
                "SSTPCORRELATIONID: {$guid}\r\n\r\n"
        out.write(req.toByteArray(StandardCharsets.US_ASCII))
        out.flush()

        val headerBuf = ByteArrayOutputStream()
        var matchedEnd = 0
        while (matchedEnd < 4) {
            val b = dis.read()
            if (b < 0) return false
            headerBuf.write(b)
            matchedEnd =
                when {
                    (matchedEnd == 0 || matchedEnd == 2) && b == '\r'.code -> matchedEnd + 1
                    (matchedEnd == 1 || matchedEnd == 3) && b == '\n'.code -> matchedEnd + 1
                    else -> 0
                }
        }
        val response = headerBuf.toString(StandardCharsets.US_ASCII.name())
        val ok = response.startsWith("HTTP/1.1 200")
        if (!ok) {
            logger.log(LogSource.SSTPC, LogLevel.ERROR, "SSTP HTTP handshake rejected: ${response.lines().first()}")
        }
        return ok
    }

    private fun performCallConnectHandshake(): Boolean {
        val encapAttr =
            ByteCodec.concat(
                byteArrayOf(0, ATTR_ENCAP_PROTOCOL_ID),
                ByteCodec.u16Bytes(6),
                ByteCodec.u16Bytes(1),
            )
        sendControlPacket(MSG_CALL_CONNECT_REQUEST, listOf(encapAttr))
        val dis = input ?: return false
        val header = ByteArray(4)
        dis.readFully(header)
        val len = ByteCodec.readU16(header, 2) and 0x0FFF
        if (len < 8) return false
        val body = ByteArray(len - 4)
        dis.readFully(body)
        val msgType = ByteCodec.readU16(body, 0)
        if (msgType != MSG_CALL_CONNECT_ACK) {
            logger.log(LogSource.SSTPC, LogLevel.ERROR, "Unexpected SSTP response msgType=$msgType")
            return false
        }
        if (body.size >= 40) {
            serverNonce = body.copyOfRange(body.size - 32, body.size)
        }
        logger.log(LogSource.SSTPC, LogLevel.INFO, "SSTP CALL_CONNECT_ACK received")
        return true
    }

    private fun handleControlBody(body: ByteArray) {
        if (body.size < 4) return
        when (ByteCodec.readU16(body, 0)) {
            MSG_ECHO_REQUEST -> sendControlPacket(MSG_ECHO_RESPONSE, emptyList())
            MSG_CALL_DISCONNECT -> {
                sendControlPacket(MSG_CALL_DISCONNECT_ACK, emptyList())
                closed = true
            }
            MSG_CALL_ABORT -> closed = true
        }
    }

    private fun buildCryptoBindingAttr(mppeKeys: MppeMasterKeys?): ByteArray {
        val hlak =
            if (mppeKeys != null) {
                ByteCodec.concat(mppeKeys.sendKey, mppeKeys.recvKey)
            } else {
                ByteArray(32)
            }
        val cmkSeed = "SSTP inner method derived CMK".toByteArray(StandardCharsets.US_ASCII)
        val cmkInput = ByteCodec.concat(cmkSeed, byteArrayOf(32, 0, 1))
        val cmk = hmacSha256(hlak, cmkInput)

        val bindingPayload =
            ByteCodec.concat(
                byteArrayOf(0, ATTR_CRYPTO_BINDING),
                ByteCodec.u16Bytes(104),
                byteArrayOf(0, 0, 0, HASH_PROTO_SHA256),
                serverNonce,
                serverCertSha256,
                ByteArray(32),
            )
        val fullCtrlForMac =
            ByteCodec.concat(
                byteArrayOf(SSTP_VERSION, 0x01),
                ByteCodec.u16Bytes(8 + bindingPayload.size),
                ByteCodec.u16Bytes(MSG_CALL_CONNECTED),
                ByteCodec.u16Bytes(1),
                bindingPayload,
            )
        val compoundMac = hmacSha256(cmk, fullCtrlForMac)
        System.arraycopy(compoundMac, 0, bindingPayload, bindingPayload.size - 32, 32)
        return bindingPayload
    }

    private fun sendControlPacket(
        msgType: Int,
        attrs: List<ByteArray>,
    ) {
        val out = output ?: return
        val attrStream = ByteArrayOutputStream()
        attrs.forEach { attrStream.write(it) }
        val attrBytes = attrStream.toByteArray()
        val pkt =
            ByteCodec.concat(
                byteArrayOf(SSTP_VERSION, 0x01),
                ByteCodec.u16Bytes(8 + attrBytes.size),
                ByteCodec.u16Bytes(msgType),
                ByteCodec.u16Bytes(attrs.size),
                attrBytes,
            )
        synchronized(out) {
            out.write(pkt)
            out.flush()
        }
    }

    private fun buildSslContext(): SSLContext {
        val ctx = SSLContext.getInstance("TLS")
        val trustManagers: Array<TrustManager>? =
            when (profile.sstpCertMode) {
                SstpCertMode.SYSTEM_CA -> null
                SstpCertMode.ALLOW_SELF_SIGNED ->
                    arrayOf(
                        object : X509TrustManager {
                            override fun checkClientTrusted(
                                chain: Array<X509Certificate>,
                                authType: String,
                            ) = Unit

                            override fun checkServerTrusted(
                                chain: Array<X509Certificate>,
                                authType: String,
                            ) = Unit

                            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                        },
                    )
                SstpCertMode.CUSTOM_CA -> {
                    val cf = CertificateFactory.getInstance("X.509")
                    val cert = cf.generateCertificate(ByteArrayInputStream(profile.sstpCustomCaPem.toByteArray()))
                    val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
                    ks.setCertificateEntry("custom-ca", cert)
                    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                    tmf.init(ks)
                    tmf.trustManagers
                }
            }
        ctx.init(null, trustManagers, SecureRandom())
        return ctx
    }

    private fun hmacSha256(
        key: ByteArray,
        data: ByteArray,
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    companion object {
        private const val SSTP_VERSION: Byte = 0x10
        private const val MSG_CALL_CONNECT_REQUEST = 0x0001
        private const val MSG_CALL_CONNECT_ACK = 0x0002
        private const val MSG_CALL_CONNECTED = 0x0004
        private const val MSG_CALL_ABORT = 0x0005
        private const val MSG_CALL_DISCONNECT = 0x0006
        private const val MSG_CALL_DISCONNECT_ACK = 0x0007
        private const val MSG_ECHO_REQUEST = 0x0008
        private const val MSG_ECHO_RESPONSE = 0x0009

        private const val ATTR_ENCAP_PROTOCOL_ID: Byte = 0x01
        private const val ATTR_CRYPTO_BINDING: Byte = 0x03
        private const val HASH_PROTO_SHA256: Byte = 0x02
    }
}
