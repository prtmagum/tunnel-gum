package com.tunnelgum.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tunnelgum.app.data.crypto.CryptoEngine
import com.tunnelgum.app.di.AppContainer
import com.tunnelgum.app.domain.model.EngineMode
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.TunnelState
import com.tunnelgum.app.domain.model.VpnProtocol
import com.tunnelgum.app.engine.root.ShellResult
import com.tunnelgum.app.engine.tunnel.TunnelController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class PassThroughCrypto : CryptoEngine {
    override fun encrypt(plaintext: String): String = plaintext

    override fun decrypt(ciphertext: String): String = ciphertext
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TunnelControllerLifecycleTest {
    @Test
    fun missingBinariesDoesNotStartForegroundServiceAndTransitionsToError() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val fakeShell = FakeRootShell(rootGranted = true) { ShellResult(1) }
            val container =
                AppContainer(
                    context = context,
                    rootShellOverride = fakeShell,
                    cryptoEngineOverride = PassThroughCrypto(),
                    inMemoryDb = true,
                )
            container.settingsStore.update { it.copy(engineMode = EngineMode.ROOT) }
            val fgsEvents = mutableListOf<Boolean>()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val controller =
                TunnelController(
                    runtimeDir = container.runtimeDir,
                    rootShell = fakeShell,
                    binaryResolver = container.binaryResolver,
                    profileRepository = container.profileRepository,
                    settingsStore = container.settingsStore,
                    scope = CoroutineScope(dispatcher),
                    onForegroundServiceToggle = { active -> fgsEvents += active },
                )

            val profile =
                Profile(
                    name = "Test SSTP",
                    protocol = VpnProtocol.SSTP,
                    serverHost = "203.0.113.10",
                    username = "user",
                    password = "pw",
                )
            controller.connect(profile)
            advanceUntilIdle()

            assertFalse("FGS must not be started when binaries are missing", fgsEvents.any { it })
            val state = controller.tunnelState.value
            assertTrue("Expected Error state but got $state", state is TunnelState.Error)
            assertTrue((state as TunnelState.Error).message.contains("Missing native binaries"))

            container.database.close()
        }

    @Test
    fun disconnectImmediatelyCancelsReconnectingLoopWithoutDeadlock() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val fakeShell =
                FakeRootShell(rootGranted = true) { cmd ->
                    when {
                        cmd.startsWith("test -x") -> ShellResult(0, listOf("OK"))
                        else -> ShellResult(0)
                    }
                }
            val container =
                AppContainer(
                    context = context,
                    rootShellOverride = fakeShell,
                    cryptoEngineOverride = PassThroughCrypto(),
                    inMemoryDb = true,
                )
            val dispatcher = StandardTestDispatcher(testScheduler)
            val controller =
                TunnelController(
                    runtimeDir = container.runtimeDir,
                    rootShell = fakeShell,
                    binaryResolver = container.binaryResolver,
                    profileRepository = container.profileRepository,
                    settingsStore = container.settingsStore,
                    scope = CoroutineScope(dispatcher),
                    onForegroundServiceToggle = {},
                )

            val profile =
                Profile(
                    name = "Retry Loop Test",
                    protocol = VpnProtocol.L2TP,
                    serverHost = "203.0.113.10",
                    username = "user",
                    password = "pw",
                    autoReconnect = true,
                )
            controller.connect(profile)
            testScheduler.advanceTimeBy(15_000L)
            testScheduler.runCurrent()

            assertTrue(
                "Expected Reconnecting state but got ${controller.tunnelState.value}",
                controller.tunnelState.value is TunnelState.Reconnecting,
            )

            controller.disconnect()
            advanceUntilIdle()

            assertTrue(
                "Disconnect must break Reconnecting immediately, got ${controller.tunnelState.value}",
                controller.tunnelState.value is TunnelState.Disconnected,
            )

            container.database.close()
        }

    @Test
    fun nonRootModeRejectsPptpWithClearGuidance() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val fakeShell = FakeRootShell(rootGranted = false)
            val container =
                AppContainer(
                    context = context,
                    rootShellOverride = fakeShell,
                    cryptoEngineOverride = PassThroughCrypto(),
                    inMemoryDb = true,
                )
            container.settingsStore.update { it.copy(engineMode = EngineMode.NON_ROOT) }
            val dispatcher = StandardTestDispatcher(testScheduler)
            val controller =
                TunnelController(
                    runtimeDir = container.runtimeDir,
                    rootShell = fakeShell,
                    binaryResolver = container.binaryResolver,
                    profileRepository = container.profileRepository,
                    settingsStore = container.settingsStore,
                    scope = CoroutineScope(dispatcher),
                )

            val pptpProfile =
                Profile(
                    name = "Legacy PPTP",
                    protocol = VpnProtocol.PPTP,
                    serverHost = "203.0.113.10",
                    username = "user",
                    password = "pw",
                )
            controller.connect(pptpProfile)
            advanceUntilIdle()

            val state = controller.tunnelState.value
            assertTrue("Expected Error state for PPTP in Non-Root mode, got $state", state is TunnelState.Error)
            assertTrue((state as TunnelState.Error).message.contains("requires Root Engine"))

            container.database.close()
        }
}
