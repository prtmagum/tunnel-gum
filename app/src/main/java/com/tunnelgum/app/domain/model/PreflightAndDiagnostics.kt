package com.tunnelgum.app.domain.model

enum class CheckStatus {
    PASS,
    WARN,
    FAIL,
}

enum class RootProvider(val displayName: String) {
    KERNEL_SU("KernelSU"),
    BAKASU("BakaSU"),
    SUKISU("SukiSU"),
    KERNEL_SU_NEXT("KernelSU-Next"),
    MAGISK("Magisk"),
    GENERIC_SU("Root (su)"),
    NONE("No Root Access"),
}

data class PreflightCheckItem(
    val id: String,
    val title: String,
    val category: String,
    val status: CheckStatus,
    val detail: String,
    val remediation: String? = null,
)

data class BinaryCheck(
    val name: String,
    val resolvedPath: String?,
    val sourceLabel: String,
    val isExecutable: Boolean,
)

data class PreflightReport(
    val checkedAtEpochMs: Long,
    val rootGranted: Boolean,
    val rootProvider: RootProvider,
    val rootVersion: String,
    val kernelRelease: String,
    val deviceAbi: String,
    val items: List<PreflightCheckItem>,
    val binaries: List<BinaryCheck>,
    val engineMode: EngineMode = EngineMode.AUTO,
) {
    val passedCount: Int get() = items.count { it.status == CheckStatus.PASS }
    val warningCount: Int get() = items.count { it.status == CheckStatus.WARN }
    val failedCount: Int get() = items.count { it.status == CheckStatus.FAIL }

    fun supportsProtocol(protocol: VpnProtocol): Boolean {
        val rootReady =
            rootGranted &&
                protocol.requiredBinaries.all { bin -> binaries.any { it.name == bin && it.isExecutable } }
        return when (engineMode) {
            EngineMode.ROOT -> rootReady
            EngineMode.NON_ROOT -> protocol.supportsNonRoot
            EngineMode.AUTO -> rootReady || protocol.supportsNonRoot
        }
    }
}

enum class ProbeKind(val displayName: String) {
    PING("Ping"),
    TCP_PORT("TCP Port Probe"),
    ROUTE_TABLE("Active Routes"),
}

data class DiagnosticProbeResult(
    val kind: ProbeKind,
    val target: String,
    val success: Boolean,
    val summary: String,
    val rawOutput: String,
    val executedAtEpochMs: Long = System.currentTimeMillis(),
)

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val engineMode: EngineMode = EngineMode.AUTO,
    val customBinaryDir: String = "",
    val autoConnectOnBoot: Boolean = false,
    val bootProfileId: String? = null,
    val lastUsedProfileId: String? = null,
)
