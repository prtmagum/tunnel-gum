package com.tunnelgum.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.tunnelgum.app.data.crypto.CryptoEngine
import com.tunnelgum.app.di.AppContainer
import com.tunnelgum.app.engine.root.ShellResult
import com.tunnelgum.app.ui.screens.TunnelGumApp
import com.tunnelgum.app.ui.state.TunnelGumViewModel
import com.tunnelgum.app.ui.theme.TunnelGumTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class FakeCryptoEngine : CryptoEngine {
    override fun encrypt(plaintext: String): String = "enc:$plaintext"

    override fun decrypt(ciphertext: String): String = ciphertext.removePrefix("enc:")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TunnelGumUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun navigatesAllFourTabsAndCreatesProfile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeShell =
            FakeRootShell(rootGranted = true) { cmd ->
                when {
                    cmd.startsWith("su -v") -> ShellResult(0, listOf("1.0:BakaSU"))
                    cmd.startsWith("uname -r") -> ShellResult(0, listOf("4.14.355-surya"))
                    cmd.contains("test -c /dev/ppp") -> ShellResult(0, listOf("EXISTS"))
                    cmd.contains("test -c /dev/net/tun") -> ShellResult(0, listOf("EXISTS"))
                    cmd.contains("command -v ip") -> ShellResult(0, listOf("READY"))
                    else -> ShellResult(1)
                }
            }
        val container =
            AppContainer(
                context = context,
                rootShellOverride = fakeShell,
                cryptoEngineOverride = FakeCryptoEngine(),
                inMemoryDb = true,
            )
        val viewModel = TunnelGumViewModel(container)

        composeRule.setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            TunnelGumTheme {
                TunnelGumApp(uiState = state, viewModel = viewModel)
            }
        }

        // Dashboard visible by default
        composeRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()

        // Navigate to Profiles and create a new L2TP/IPsec Profile
        composeRule.onNodeWithTag("tab_profiles").performClick()
        composeRule.onNodeWithTag("profiles_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("add_profile_fab").performClick()
        composeRule.onNodeWithTag("profile_name_input").performTextInput("MikroTik Branch")
        composeRule.onNodeWithTag("profile_host_input").performTextInput("203.0.113.55")
        composeRule.onNodeWithTag("profile_username_input").performTextInput("netops")
        composeRule.onNodeWithTag("profile_password_input").performTextInput("SecretPass!")
        composeRule.onNodeWithTag("profile_psk_input").performTextInput("SecretPsk!")
        composeRule.onNodeWithTag("save_profile_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("MikroTik Branch").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // Navigate to Preflight & Settings
        composeRule.onNodeWithTag("tab_preflight").performClick()
        composeRule.onNodeWithTag("preflight_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("tab_settings").performClick()
        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()
        composeRule
            .onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("emergency_reset_button"))
        composeRule.onNodeWithTag("emergency_reset_button").assertIsDisplayed()

        container.database.close()
    }
}
