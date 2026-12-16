package com.tunnelgum.app

import com.tunnelgum.app.data.crypto.ImportResult
import com.tunnelgum.app.data.crypto.TgumArchiveCodec
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.RoutingMode
import com.tunnelgum.app.domain.model.VpnProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TgumArchiveCodecTest {
    private val sampleProfiles =
        listOf(
            Profile(
                name = "MikroTik HQ",
                protocol = VpnProtocol.L2TP_IPSEC,
                serverHost = "203.0.113.42",
                username = "ops",
                password = "TopSecretPassword123!",
                ipsecPsk = "SuperSecretPsk456!",
                routingMode = RoutingMode.SPLIT_TUNNEL,
                splitRoutes = listOf("192.168.88.0/24"),
                tags = listOf("Office", "MikroTik"),
            ),
        )

    @Test
    fun encryptedTgumRoundTripPreservesSecretsAndHidesPlaintext() {
        val encrypted = TgumArchiveCodec.exportEncryptedTgum(sampleProfiles, passphrase = "correct-horse-battery")
        assertFalse(encrypted.contains("TopSecretPassword123!"))
        assertFalse(encrypted.contains("SuperSecretPsk456!"))

        val needsPass = TgumArchiveCodec.importBundle(encrypted, passphrase = null)
        assertTrue(needsPass is ImportResult.PassphraseRequired)

        val wrongPass = TgumArchiveCodec.importBundle(encrypted, passphrase = "wrong-password")
        assertTrue(wrongPass is ImportResult.Failure)

        val ok = TgumArchiveCodec.importBundle(encrypted, passphrase = "correct-horse-battery")
        assertTrue(ok is ImportResult.Success)
        val success = ok as ImportResult.Success
        assertFalse(success.redacted)
        assertEquals(1, success.profiles.size)
        assertEquals("TopSecretPassword123!", success.profiles.first().password)
        assertEquals("SuperSecretPsk456!", success.profiles.first().ipsecPsk)
        assertEquals(listOf("Office", "MikroTik"), success.profiles.first().tags)
    }

    @Test
    fun redactedJsonExportStripsPasswordAndPsk() {
        val exported = TgumArchiveCodec.exportRedactedJson(sampleProfiles)
        assertFalse(exported.contains("TopSecretPassword123!"))
        assertFalse(exported.contains("SuperSecretPsk456!"))

        val imported = TgumArchiveCodec.importBundle(exported)
        assertTrue(imported is ImportResult.Success)
        val success = imported as ImportResult.Success
        assertTrue(success.redacted)
        assertEquals("", success.profiles.first().password)
        assertEquals("", success.profiles.first().ipsecPsk)
        assertEquals("MikroTik HQ", success.profiles.first().name)
    }
}
