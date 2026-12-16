package com.tunnelgum.app.engine.root

import com.topjohnwu.superuser.CallbackList
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

data class ShellResult(
    val exitCode: Int,
    val stdout: List<String> = emptyList(),
    val stderr: List<String> = emptyList(),
) {
    val isSuccess: Boolean get() = exitCode == 0
    val combinedOutput: String get() = (stdout + stderr).joinToString("\n")
}

interface RootShell {
    suspend fun isRootGranted(): Boolean

    suspend fun exec(command: String): ShellResult

    suspend fun execStreaming(
        command: String,
        onStdout: (String) -> Unit,
        onStderr: (String) -> Unit,
    ): Int
}

class LibsuRootShell : RootShell {
    override suspend fun isRootGranted(): Boolean =
        withContext(Dispatchers.IO) {
            runCatching { Shell.getShell().isRoot }.getOrDefault(false)
        }

    override suspend fun exec(command: String): ShellResult =
        withContext(Dispatchers.IO) {
            val stdout = mutableListOf<String>()
            val stderr = mutableListOf<String>()
            val result = Shell.cmd(command).to(stdout, stderr).exec()
            ShellResult(
                exitCode = result.code,
                stdout = stdout,
                stderr = stderr,
            )
        }

    /**
     * Runs long-lived daemons (charon, xl2tpd, sstpc, pptp) in a dedicated root Shell instance
     * so they never block libsu's shared singleton Shell used for control, polling, and Disconnect.
     */
    override suspend fun execStreaming(
        command: String,
        onStdout: (String) -> Unit,
        onStderr: (String) -> Unit,
    ): Int =
        withContext(Dispatchers.IO) {
            val dedicatedShell =
                Shell.Builder.create()
                    .setFlags(Shell.FLAG_MOUNT_MASTER)
                    .setTimeout(10)
                    .build()
            val cancelHandle =
                coroutineContext[Job]?.invokeOnCompletion {
                    runCatching { dedicatedShell.close() }
                }
            val outCallback =
                object : CallbackList<String>(Shell.EXECUTOR) {
                    override fun onAddElement(element: String) {
                        onStdout(element)
                    }
                }
            val errCallback =
                object : CallbackList<String>(Shell.EXECUTOR) {
                    override fun onAddElement(element: String) {
                        onStderr(element)
                    }
                }
            try {
                dedicatedShell.newJob().add(command).to(outCallback, errCallback).exec().code
            } finally {
                cancelHandle?.dispose()
                runCatching { dedicatedShell.close() }
            }
        }
}
