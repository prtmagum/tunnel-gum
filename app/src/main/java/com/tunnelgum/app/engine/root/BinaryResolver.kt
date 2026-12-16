package com.tunnelgum.app.engine.root

import com.tunnelgum.app.domain.model.BinaryCheck

class BinaryResolver(
    private val nativeLibraryDir: String,
    private val rootShell: RootShell,
) {
    suspend fun resolveAll(customBinaryDir: String = ""): List<BinaryCheck> =
        ALL_BINARIES.map { binary -> resolve(binary, customBinaryDir) }

    suspend fun resolve(
        binaryName: String,
        customBinaryDir: String = "",
    ): BinaryCheck {
        val candidates = buildCandidates(binaryName, customBinaryDir)
        for ((path, sourceLabel) in candidates) {
            val check = rootShell.exec("test -x ${shellQuote(path)} && echo OK")
            if (check.isSuccess && check.stdout.any { it.trim() == "OK" }) {
                return BinaryCheck(
                    name = binaryName,
                    resolvedPath = path,
                    sourceLabel = sourceLabel,
                    isExecutable = true,
                )
            }
        }
        return BinaryCheck(
            name = binaryName,
            resolvedPath = null,
            sourceLabel = "Not Found",
            isExecutable = false,
        )
    }

    fun buildCandidates(
        binaryName: String,
        customBinaryDir: String = "",
    ): List<Pair<String, String>> {
        val candidates = mutableListOf<Pair<String, String>>()
        val trimmedNative = nativeLibraryDir.trimEnd('/')
        if (trimmedNative.isNotEmpty()) {
            candidates += "$trimmedNative/lib$binaryName.so" to "Bundled (jniLibs)"
        }
        val trimmedCustom = customBinaryDir.trim().trimEnd('/')
        if (trimmedCustom.isNotEmpty()) {
            candidates += "$trimmedCustom/$binaryName" to "Custom Path"
            candidates += "$trimmedCustom/lib$binaryName.so" to "Custom Path"
        }
        candidates += "/data/adb/modules/tunnel-gum-binaries/bin/$binaryName" to "KernelSU Module"
        candidates += "/data/adb/ksu/bin/$binaryName" to "KernelSU Bin"
        candidates += "/system/bin/$binaryName" to "System"
        candidates += "/system/xbin/$binaryName" to "System"
        candidates += "/vendor/bin/$binaryName" to "Vendor"
        return candidates
    }

    companion object {
        val ALL_BINARIES = listOf("pppd", "xl2tpd", "charon", "swanctl", "sstpc", "pptp")

        fun shellQuote(value: String): String = "'${value.replace("'", "'\"'\"'")}'"
    }
}
