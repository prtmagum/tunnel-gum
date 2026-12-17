package com.tunnelgum.app

import com.tunnelgum.app.domain.model.AuthMethod
import com.tunnelgum.app.domain.model.CheckStatus
import com.tunnelgum.app.domain.model.EngineMode
import com.tunnelgum.app.domain.model.LogLevel
import com.tunnelgum.app.domain.model.LogSource
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.VpnProtocol
import com.tunnelgum.app.engine.preflight.PreflightChecker
import com.tunnelgum.app.engine.root.BinaryResolver
import com.tunnelgum.app.engine.root.RootShell
import com.tunnelgum.app.engine.root.ShellResult
import com.tunnelgum.app.engine.userspace.ByteCodec
import com.tunnelgum.app.engine.userspace.EspKeymatInput
import com.tunnelgum.app.engine.userspace.IkeCipherAlg
import com.tunnelgum.app.engine.userspace.IkeDhGroup
import com.tunnelgum.app.engine.userspace.IkeHashAlg
import com.tunnelgum.app.engine.userspace.IkeV1Crypto
import com.tunnelgum.app.engine.userspace.IkeV1Payloads
import com.tunnelgum.app.engine.userspace.L2tpV2Client
import com.tunnelgum.app.engine.userspace.MsChapV2Crypto
import com.tunnelgum.app.engine.userspace.Phase1KeyInput
import com.tunnelgum.app.engine.userspace.PppSession
import com.tunnelgum.app.engine.userspace.UserspaceLogger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserspaceEngineTest {
    private val noopLogger =
        object : UserspaceLogger {
            override fun log(
                source: LogSource,
                level: LogLevel,
                message: String,
            ) = Unit
        }

    @Test
    fun md4AndMsChapV2MatchRfc2759TestVectors() {
        // RFC 1320 MD4("") == 31d6cfe0d16ae931b73c59d7e0c089c0
        assertEquals("31D6CFE0D16AE931B73C59D7E0C089C0", ByteCodec.toHex(MsChapV2Crypto.md4(ByteArray(0))))
        // RFC 1320 MD4("abc") == a448017aaf21d8525fc10ae87aa6729d
        assertEquals("A448017AAF21D8525FC10AE87AA6729D", ByteCodec.toHex(MsChapV2Crypto.md4("abc".toByteArray())))

        // RFC 2759 Section 9.2 official test vector
        val authChallenge = hexToBytes("5B5D7C7D7B3F2F3E3C2C602132262628")
        val peerChallenge = hexToBytes("21402324255E262A28295F2B3A337C7E")
        val ntResp =
            MsChapV2Crypto.generateNtResponse(
                authenticatorChallenge = authChallenge,
                peerChallenge = peerChallenge,
                username = "User",
                password = "clientPass",
            )
        assertEquals(
            "82309ECD8D708B5EA08FAA3981CD83544233114A3D85D6DF",
            ByteCodec.toHex(ntResp),
        )
        val authResp =
            MsChapV2Crypto.generateAuthenticatorResponse(
                password = "clientPass",
                ntResponse = ntResp,
                peerChallenge = peerChallenge,
                authenticatorChallenge = authChallenge,
                username = "User",
            )
        assertEquals("S=407A5589115FD0D6209F510FE9C04566932CDA56", authResp)

        val mppe = MsChapV2Crypto.deriveMppeKeys("clientPass", ntResp)
        assertEquals(16, mppe.sendKey.size)
        assertEquals(16, mppe.recvKey.size)
    }

    @Test
    fun ikeV1DhAndEspTransportUdpRoundTripAndTamperRejection() {
        val alice = IkeV1Crypto.generateDhKeyPair(IkeDhGroup.MODP1024)
        val bob = IkeV1Crypto.generateDhKeyPair(IkeDhGroup.MODP1024)
        val secretA = IkeV1Crypto.computeDhSharedSecret(alice, bob.publicKeyBytes)
        val secretB = IkeV1Crypto.computeDhSharedSecret(bob, alice.publicKeyBytes)
        assertArrayEquals(secretA, secretB)

        val phase1 =
            IkeV1Crypto.derivePhase1Keys(
                Phase1KeyInput(
                    psk = "my-secret-psk".toByteArray(),
                    ni = ByteCodec.randomBytes(20),
                    nr = ByteCodec.randomBytes(20),
                    gxy = secretA,
                    gxi = alice.publicKeyBytes,
                    gxr = bob.publicKeyBytes,
                    ckyI = ByteCodec.randomBytes(8),
                    ckyR = ByteCodec.randomBytes(8),
                    cipher = IkeCipherAlg.AES128,
                    hash = IkeHashAlg.SHA1,
                ),
            )
        val espSa =
            IkeV1Crypto.deriveEspKeymat(
                EspKeymatInput(
                    hash = IkeHashAlg.SHA1,
                    skeyidD = phase1.skeyidD,
                    pfsGxy = secretA,
                    spi = 0x12345678L,
                    ni = ByteCodec.randomBytes(20),
                    nr = ByteCodec.randomBytes(20),
                    cipher = IkeCipherAlg.AES256,
                    espHash = IkeHashAlg.SHA1,
                ),
            )

        val l2tpPayload = "HELLO-L2TP-FRAME".toByteArray()
        val espWire = IkeV1Crypto.wrapEspTransportUdp(espSa, seqNum = 1L, srcPort = 1701, dstPort = 1701, l2tpPayload)
        val unwrapped = IkeV1Crypto.unwrapEspTransportUdp(espSa, espWire)
        assertNotNull(unwrapped)
        assertArrayEquals(l2tpPayload, unwrapped)

        // Flip a byte in ciphertext and ensure ICV verification rejects the packet
        val tampered = espWire.copyOf()
        tampered[20] = (tampered[20].toInt() xor 0xFF).toByte()
        assertNull(IkeV1Crypto.unwrapEspTransportUdp(espSa, tampered))
    }

    @Test
    fun ikeV1ProposalsAndL2tpAvpCodecRoundTrip() {
        val p1Sa = IkeV1Payloads.buildPhase1SaBody()
        val parsedP1 = IkeV1Payloads.parseChosenPhase1Proposal(p1Sa)
        assertNotNull(parsedP1)
        assertEquals(IkeCipherAlg.AES256, parsedP1?.cipher)

        // Responder re-numbering chosen AES-128 transform to #1 (MikroTik RouterOS behavior)
        val aes128Resp =
            IkeV1Payloads.buildPhase1SaBody(
                listOf(
                    com.tunnelgum.app.engine.userspace.Phase1Proposal(
                        1,
                        IkeCipherAlg.AES128,
                        IkeHashAlg.SHA1,
                        IkeDhGroup.MODP1024,
                    ),
                ),
            )
        assertEquals(IkeCipherAlg.AES128, IkeV1Payloads.parseChosenPhase1Proposal(aes128Resp)?.cipher)

        val p2Sa = IkeV1Payloads.buildPhase2SaBody(inboundSpi = 0xAABBCCDDL, udpEncapMode = 4)
        val parsedP2 = IkeV1Payloads.parseChosenPhase2(p2Sa)
        assertNotNull(parsedP2)
        assertEquals(0xAABBCCDDL, parsedP2?.first)
        assertEquals(IkeCipherAlg.AES256, parsedP2?.second?.cipher)
        assertEquals(IkeDhGroup.MODP1024, parsedP2?.second?.pfsGroup)

        val avps =
            ByteCodec.concat(
                L2tpV2Client.avpU16(0, 2, mandatory = true),
                L2tpV2Client.avpU16(9, 4321, mandatory = true),
            )
        assertEquals(2, L2tpV2Client.parseAvpU16(avps, 0))
        assertEquals(4321, L2tpV2Client.parseAvpU16(avps, 9))
    }

    @Test
    fun pppSessionNegotiatesLcpPapIpcpAndForwardsIpPackets() {
        val sentFrames = mutableListOf<ByteArray>()
        val deliveredIp = mutableListOf<ByteArray>()
        val profile =
            Profile(
                name = "Test",
                protocol = VpnProtocol.L2TP_IPSEC,
                serverHost = "203.0.113.10",
                username = "vpnuser",
                password = "secret",
                authMethod = AuthMethod.PAP,
                useServerDns = true,
            )
        val ppp =
            PppSession(
                profile = profile,
                sendFrame = { sentFrames += it },
                onIpPacket = { deliveredIp += it },
                logger = noopLogger,
            )
        ppp.start()
        assertEquals(1, sentFrames.size)

        // Peer sends LCP Configure-Request requesting PAP (0xC023)
        ppp.handleIncomingFrame(hexToBytes("FF03C021010100080304C023"))
        // Peer acks our LCP Configure-Request
        val ourLcpId = sentFrames.first()[5]
        ppp.handleIncomingFrame(byteArrayOf(0xFF.toByte(), 0x03, 0xC0.toByte(), 0x21, 0x02, ourLcpId, 0x00, 0x04))
        // Peer acks PAP
        ppp.handleIncomingFrame(hexToBytes("FF03C02302020004"))
        // Peer sends IPCP Configure-Request with gateway 10.10.0.1
        ppp.handleIncomingFrame(hexToBytes("FF0380210103000A03060A0A0001"))
        // Peer NAKs our 0.0.0.0 IP & DNS with 10.10.0.25 and DNS 1.1.1.1
        ppp.handleIncomingFrame(hexToBytes("FF0380210304001003060A0A0019810601010101"))
        // Peer ACKs our updated IPCP Configure-Request
        ppp.handleIncomingFrame(hexToBytes("FF03802102050004"))

        val cfg = ppp.networkConfig
        assertNotNull(cfg)
        assertEquals("10.10.0.25", cfg?.localIp)
        assertEquals("10.10.0.1", cfg?.peerIp)
        assertEquals(listOf("1.1.1.1"), cfg?.dnsServers)

        // Verify IPv4 data frame delivery
        val sampleIp = byteArrayOf(0x45, 0x00, 0x00, 0x14)
        ppp.handleIncomingFrame(ByteCodec.concat(byteArrayOf(0xFF.toByte(), 0x03, 0x00, 0x21), sampleIp))
        assertEquals(1, deliveredIp.size)
        assertArrayEquals(sampleIp, deliveredIp.first())
    }

    @Test
    fun preflightInNonRootModePassesVpnServiceAndSupportsL2tpAndSstpWithoutRoot() =
        runBlocking {
            val noRootShell =
                object : RootShell {
                    override suspend fun isRootGranted(): Boolean = false

                    override suspend fun exec(command: String): ShellResult = ShellResult(1, emptyList(), emptyList())

                    override suspend fun execStreaming(
                        command: String,
                        onStdout: (String) -> Unit,
                        onStderr: (String) -> Unit,
                    ): Int = 1
                }
            val checker = PreflightChecker(noRootShell, BinaryResolver("/nonexistent", noRootShell))
            val report = checker.runAudit(engineMode = EngineMode.NON_ROOT)
            assertTrue(report.items.any { it.id == "vpn_service" && it.status == CheckStatus.PASS })
            assertEquals(0, report.failedCount)
            assertTrue(report.supportsProtocol(VpnProtocol.L2TP_IPSEC))
            assertTrue(report.supportsProtocol(VpnProtocol.L2TP))
            assertTrue(report.supportsProtocol(VpnProtocol.SSTP))
            assertFalse(report.supportsProtocol(VpnProtocol.PPTP))
        }

    private fun hexToBytes(hex: String): ByteArray {
        val len = hex.length / 2
        return ByteArray(len) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
