package com.tunnelgum.app

import com.tunnelgum.app.domain.model.AuthMethod
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.SstpCertMode
import com.tunnelgum.app.domain.model.VpnProtocol
import com.tunnelgum.app.engine.config.ProtocolConfigGenerator
import com.tunnelgum.app.engine.config.SecretRedactor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolConfigGeneratorTest {
    private val binaries =
        mapOf(
            "pppd" to "/data/app/lib/arm64/libpppd.so",
            "xl2tpd" to "/data/app/lib/arm64/libxl2tpd.so",
            "charon" to "/data/app/lib/arm64/libcharon.so",
            "swanctl" to "/data/app/lib/arm64/libswanctl.so",
            "sstpc" to "/data/app/lib/arm64/libsstpc.so",
            "pptp" to "/data/app/lib/arm64/libpptp.so",
        )

    @Test
    fun generatesStrongSwanAndXl2tpdPlanForL2tpIpsec() {
        val profile =
            Profile(
                name = "MikroTik",
                protocol = VpnProtocol.L2TP_IPSEC,
                serverHost = "203.0.113.10",
                username = "eng",
                password = "pw!",
                ipsecPsk = "psk-value",
                authMethod = AuthMethod.MSCHAPV2,
            )
        val plan = ProtocolConfigGenerator.generate(profile, "/data/user/0/com.tunnelgum.app/files/runtime", binaries)
        val swanctl = plan.filesToWrite.entries.first { it.key.endsWith("swanctl.conf") }.value
        val xl2tpd = plan.filesToWrite.entries.first { it.key.endsWith("xl2tpd.conf") }.value
        val ppp = plan.filesToWrite.entries.first { it.key.endsWith("options.ppp") }.value

        assertTrue(swanctl.contains("version = 1"))
        assertTrue(swanctl.contains("mode = transport"))
        assertTrue(swanctl.contains("local_ts = dynamic[17]"))
        assertTrue(swanctl.contains("remote_ts = dynamic[17/1701]"))
        assertTrue(swanctl.contains("secret = \"psk-value\""))
        assertFalse(xl2tpd.contains("force userspace = yes"))
        assertTrue(xl2tpd.contains("lns = 203.0.113.10\n"))
        assertFalse(xl2tpd.contains("lns = 203.0.113.10:1701"))
        assertFalse(xl2tpd.contains("ppp = "))
        assertTrue(ppp.contains("noauth"))
        assertTrue(ppp.contains("refuse-pap"))
        assertFalse(ppp.contains("require-mschap-v2"))
        val swanctlStep = plan.launchSteps.first { it.name == "swanctl-load" }
        assertTrue(swanctlStep.command.contains("--load-conns"))
        assertTrue(swanctlStep.command.contains("--initiate"))
        val xl2tpdStep = plan.launchSteps.first { it.name == "xl2tpd" }
        assertTrue(xl2tpdStep.command.contains("PPPD_PATH="))
        assertTrue(xl2tpdStep.command.contains("PPPOL2TP_PLUGIN_PATH="))
        val stepNames = plan.launchSteps.map { it.name }
        assertTrue(stepNames.containsAll(listOf("charon", "swanctl-load", "xl2tpd", "xl2tpd-dial")))
    }

    @Test
    fun generatesSstpSelfSignedAndPptpMppeConfigs() {
        val sstp =
            Profile(
                name = "SSTP Lab",
                protocol = VpnProtocol.SSTP,
                serverHost = "sstp.lab.local",
                port = 443,
                username = "u",
                password = "p",
                sstpCertMode = SstpCertMode.ALLOW_SELF_SIGNED,
            )
        val sstpPlan = ProtocolConfigGenerator.generate(sstp, "/tmp/rt", binaries)
        assertTrue(sstpPlan.launchSteps.first().command.contains("--cert-warn"))

        val pptp =
            Profile(
                name = "PPTP Legacy",
                protocol = VpnProtocol.PPTP,
                serverHost = "198.51.100.2",
                username = "u",
                password = "p",
                pptpRequireMppe128 = true,
                pptpMppeStateless = true,
            )
        val pptpPlan = ProtocolConfigGenerator.generate(pptp, "/tmp/rt", binaries)
        val pppOpts = pptpPlan.filesToWrite.entries.first { it.key.endsWith("options.ppp") }.value
        assertTrue(pppOpts.contains("require-mppe-128"))
        assertTrue(pppOpts.contains("mppe-stateless"))
    }

    @Test
    fun secretRedactorMasksKnownSecretsAndCliPasswords() {
        val raw = "sstpc --user admin --password 'MyPass99!' secret=MyPsk88! connected"
        val clean = SecretRedactor.redact(raw, listOf("MyPass99!", "MyPsk88!"))
        assertFalse(clean.contains("MyPass99!"))
        assertFalse(clean.contains("MyPsk88!"))
        assertTrue(clean.contains("[REDACTED]"))
    }
}
