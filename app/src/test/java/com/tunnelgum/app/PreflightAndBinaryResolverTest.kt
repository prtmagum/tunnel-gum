package com.tunnelgum.app

import com.tunnelgum.app.domain.model.CheckStatus
import com.tunnelgum.app.domain.model.EngineMode
import com.tunnelgum.app.domain.model.RootProvider
import com.tunnelgum.app.domain.model.VpnProtocol
import com.tunnelgum.app.engine.preflight.PreflightChecker
import com.tunnelgum.app.engine.root.BinaryResolver
import com.tunnelgum.app.engine.root.RootShell
import com.tunnelgum.app.engine.root.ShellResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeRootShell(
    private val rootGranted: Boolean = true,
    private val responder: (String) -> ShellResult = { ShellResult(0) },
) : RootShell {
    val executedCommands = mutableListOf<String>()

    override suspend fun isRootGranted(): Boolean = rootGranted

    override suspend fun exec(command: String): ShellResult {
        executedCommands += command
        return responder(command)
    }

    override suspend fun execStreaming(
        command: String,
        onStdout: (String) -> Unit,
        onStderr: (String) -> Unit,
    ): Int {
        executedCommands += command
        val res = responder(command)
        res.stdout.forEach(onStdout)
        res.stderr.forEach(onStderr)
        return res.exitCode
    }
}

class PreflightAndBinaryResolverTest {
    @Test
    fun detectsBakaSuKernel414AndBundledBinaries() =
        runTest {
            val shell =
                FakeRootShell(rootGranted = true) { cmd ->
                    when {
                        cmd.startsWith("su -v") -> ShellResult(0, listOf("1.0.3:BakaSU"))
                        cmd.startsWith("uname -r") -> ShellResult(0, listOf("4.14.355-surya-BakaSU"))
                        cmd.contains("test -c /dev/ppp") -> ShellResult(0, listOf("EXISTS"))
                        cmd.contains("test -c /dev/net/tun") -> ShellResult(0, listOf("EXISTS"))
                        cmd.contains("command -v ip") -> ShellResult(0, listOf("READY"))
                        cmd.contains("/proc/config.gz") ->
                            ShellResult(
                                0,
                                listOf(
                                    "CONFIG_PPP=y",
                                    "CONFIG_PPP_MPPE=y",
                                    "CONFIG_PPPOL2TP=y",
                                    "CONFIG_XFRM_USER=y",
                                    "CONFIG_INET_ESP=y",
                                ),
                            )
                        cmd.contains("/app/lib/arm64/libpppd.so") -> ShellResult(0, listOf("OK"))
                        cmd.contains("/app/lib/arm64/libsstpc.so") -> ShellResult(0, listOf("OK"))
                        else -> ShellResult(1)
                    }
                }
            val resolver = BinaryResolver("/app/lib/arm64", shell)
            val checker = PreflightChecker(shell, resolver) { "arm64-v8a" }

            val report = checker.runAudit(engineMode = EngineMode.ROOT)
            assertTrue(report.rootGranted)
            assertEquals(RootProvider.BAKASU, report.rootProvider)
            assertEquals("4.14.355-surya-BakaSU", report.kernelRelease)
            assertTrue(report.supportsProtocol(VpnProtocol.SSTP))
            assertFalse(report.supportsProtocol(VpnProtocol.L2TP_IPSEC))
            assertEquals(0, report.failedCount)
        }

    @Test
    fun reportsFailWhenRootDenied() =
        runTest {
            val shell = FakeRootShell(rootGranted = false)
            val resolver = BinaryResolver("/app/lib/arm64", shell)
            val checker = PreflightChecker(shell, resolver)

            val report = checker.runAudit(engineMode = EngineMode.ROOT)
            assertFalse(report.rootGranted)
            assertEquals(RootProvider.NONE, report.rootProvider)
            assertEquals(CheckStatus.FAIL, report.items.first { it.id == "root" }.status)
        }
}
