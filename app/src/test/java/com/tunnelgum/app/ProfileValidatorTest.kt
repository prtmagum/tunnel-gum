package com.tunnelgum.app

import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.RoutingMode
import com.tunnelgum.app.domain.model.SstpCertMode
import com.tunnelgum.app.domain.model.VpnProtocol
import com.tunnelgum.app.domain.validation.ProfileValidator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileValidatorTest {
    @Test
    fun validMikroTikL2tpIpsecProfilePasses() {
        val profile =
            Profile(
                name = "Office MikroTik",
                protocol = VpnProtocol.L2TP_IPSEC,
                serverHost = "vpn.office.local",
                port = 1701,
                username = "neteng",
                password = "secret-password",
                ipsecPsk = "super-psk",
                routingMode = RoutingMode.SPLIT_TUNNEL,
                splitRoutes = listOf("192.168.88.0/24", "10.20.0.0/16"),
                useServerDns = false,
                customDnsServers = listOf("1.1.1.1", "8.8.8.8"),
            )
        val result = ProfileValidator.validate(profile)
        assertTrue(result.errors.joinToString(), result.isValid)
    }

    @Test
    fun missingPskFailsForL2tpIpsec() {
        val profile =
            Profile(
                name = "Missing PSK",
                protocol = VpnProtocol.L2TP_IPSEC,
                serverHost = "203.0.113.10",
                username = "alice",
                ipsecPsk = "",
            )
        val result = ProfileValidator.validate(profile)
        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.contains("PSK") })
    }

    @Test
    fun invalidSplitRouteCidrAndDnsAreRejected() {
        val profile =
            Profile(
                name = "Bad Routes",
                protocol = VpnProtocol.PPTP,
                serverHost = "198.51.100.5",
                username = "bob",
                routingMode = RoutingMode.SPLIT_TUNNEL,
                splitRoutes = listOf("999.1.1.1/24", "10.0.0.0/99"),
                useServerDns = false,
                customDnsServers = listOf("not-an-ip"),
            )
        val result = ProfileValidator.validate(profile)
        assertFalse(result.isValid)
        assertTrue(result.errors.size >= 3)
    }

    @Test
    fun sstpCustomCaRequiresPemBlock() {
        val profile =
            Profile(
                name = "SSTP Custom CA",
                protocol = VpnProtocol.SSTP,
                serverHost = "sstp.home.arpa",
                username = "admin",
                sstpCertMode = SstpCertMode.CUSTOM_CA,
                sstpCustomCaPem = "invalid-cert",
            )
        val result = ProfileValidator.validate(profile)
        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.contains("PEM") })
    }
}
