package com.tunnelgum.app.engine.root

import com.topjohnwu.superuser.CallbackList
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

    override suspend fun execStreaming(
        command: String,
        onStdout: (String) -> Unit,
        onStderr: (String) -> Unit,
    ): Int =
        withContext(Dispatchers.IO) {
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
            Shell.cmd(command).to(outCallback, errCallback).exec().code
        }
}
