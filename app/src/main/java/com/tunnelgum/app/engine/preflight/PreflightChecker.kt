package com.tunnelgum.app.engine.preflight

import com.tunnelgum.app.domain.model.CheckStatus
import com.tunnelgum.app.domain.model.EngineMode
import com.tunnelgum.app.domain.model.PreflightCheckItem
import com.tunnelgum.app.domain.model.PreflightReport
import com.tunnelgum.app.domain.model.RootProvider
import com.tunnelgum.app.engine.root.BinaryResolver
import com.tunnelgum.app.engine.root.RootShell

class PreflightChecker(
    private val rootShell: RootShell,
    private val binaryResolver: BinaryResolver,
    private val deviceAbiProvider: () -> String = { "arm64-v8a" },
) {
    suspend fun runAudit(
        customBinaryDir: String = "",
        engineMode: EngineMode = EngineMode.AUTO,
    ): PreflightReport {
        val now = System.currentTimeMillis()
        val items = mutableListOf<PreflightCheckItem>()

        items +=
            PreflightCheckItem(
                id = "vpn_service",
                title = "Non-Root Engine (Android VpnService)",
                category = "Engine",
                status = CheckStatus.PASS,
                detail = "Ready for L2TP/IPsec PSK, L2TP (Plain), and SSTP without root (PPTP requires Root)",
            )

        val rootGranted =
            if (engineMode == EngineMode.NON_ROOT) {
                false
            } else {
                rootShell.isRootGranted()
            }

        if (!rootGranted) {
            val rootStatus = if (engineMode == EngineMode.ROOT) CheckStatus.FAIL else CheckStatus.WARN
            val rootDetail =
                when (engineMode) {
                    EngineMode.NON_ROOT -> "Skipped because Engine Mode is set to Non-Root (VpnService)."
                    EngineMode.AUTO -> "No root detected. Auto mode will use Non-Root VpnService."
                    EngineMode.ROOT -> "Root permission was denied or no su provider responded."
                }
            val rootHint =
                when (engineMode) {
                    EngineMode.NON_ROOT ->
                        "Switch Engine Mode to Auto or Root in Settings to use kernel fast-path or PPTP."
                    EngineMode.AUTO -> "Grant root in KernelSU/BakaSU for kernel PPPoL2TP fast-path and PPTP."
                    EngineMode.ROOT -> "Grant superuser in KernelSU/BakaSU/Magisk or switch Engine Mode to Non-Root."
                }
            items +=
                PreflightCheckItem(
                    id = "root",
                    title = "Root Shell Access",
                    category = "Privilege",
                    status = rootStatus,
                    detail = rootDetail,
                    remediation = rootHint,
                )
            return PreflightReport(
                checkedAtEpochMs = now,
                rootGranted = false,
                rootProvider = RootProvider.NONE,
                rootVersion = if (engineMode == EngineMode.NON_ROOT) "Non-Root Mode" else "Unavailable",
                kernelRelease = "Android VpnService",
                deviceAbi = deviceAbiProvider(),
                items = items,
                binaries = emptyList(),
                engineMode = engineMode,
            )
        }

        val (provider, rootVersion) = detectRootProvider()
        val kernelRelease = rootShell.exec("uname -r").stdout.firstOrNull()?.trim().orEmpty().ifEmpty { "Unknown" }

        items +=
            PreflightCheckItem(
                id = "root",
                title = "Root Shell Access",
                category = "Privilege",
                status = CheckStatus.PASS,
                detail = "${provider.displayName} ($rootVersion)",
            )

        items +=
            checkDeviceNode(
                id = "dev_ppp",
                title = "PPP Character Device (/dev/ppp)",
                path = "/dev/ppp",
                remediation = "Kernel needs CONFIG_PPP enabled (or load ppp_generic module) for L2TP/SSTP/PPTP.",
            )

        items +=
            checkDeviceNode(
                id = "dev_tun",
                title = "TUN/TAP Device (/dev/net/tun)",
                path = "/dev/net/tun",
                remediation = "Kernel needs CONFIG_TUN enabled for virtual tunneling support.",
            )

        items += checkNetworkTools()
        items += checkKernelConfig(kernelRelease)

        val binaries = binaryResolver.resolveAll(customBinaryDir)
        binaries.forEach { binary ->
            items +=
                PreflightCheckItem(
                    id = "bin_${binary.name}",
                    title = "Binary: ${binary.name}",
                    category = "Native Binaries",
                    status = if (binary.isExecutable) CheckStatus.PASS else CheckStatus.WARN,
                    detail =
                        if (binary.isExecutable) {
                            "${binary.sourceLabel} (${binary.resolvedPath})"
                        } else {
                            "Not bundled or found in fallback paths"
                        },
                    remediation =
                        if (binary.isExecutable) {
                            null
                        } else {
                            "Run scripts/build-native-binaries.sh to populate jniLibs/arm64-v8a " +
                                "or configure a Custom Binary Directory in Settings."
                        },
                )
        }

        return PreflightReport(
            checkedAtEpochMs = now,
            rootGranted = true,
            rootProvider = provider,
            rootVersion = rootVersion,
            kernelRelease = kernelRelease,
            deviceAbi = deviceAbiProvider(),
            items = items,
            binaries = binaries,
            engineMode = engineMode,
        )
    }

    private suspend fun detectRootProvider(): Pair<RootProvider, String> {
        val versionOut =
            rootShell.exec("su -v 2>/dev/null || su -V 2>/dev/null").stdout
                .joinToString(" ")
                .trim()
        val ksuMarker =
            rootShell.exec("ls -d /data/adb/ksu /data/adb/ksud 2>/dev/null").stdout
                .joinToString(" ")
        val lower = "$versionOut $ksuMarker".lowercase()

        val provider =
            when {
                "bakasu" in lower -> RootProvider.BAKASU
                "sukisu" in lower -> RootProvider.SUKISU
                "kernelsu-next" in lower || "ksun" in lower -> RootProvider.KERNEL_SU_NEXT
                "kernelsu" in lower || "/data/adb/ksu" in lower -> RootProvider.KERNEL_SU
                "magisk" in lower -> RootProvider.MAGISK
                else -> RootProvider.GENERIC_SU
            }
        return provider to versionOut.ifEmpty { "Active" }
    }

    private suspend fun checkDeviceNode(
        id: String,
        title: String,
        path: String,
        remediation: String,
    ): PreflightCheckItem {
        val check = rootShell.exec("test -c $path && echo EXISTS")
        val exists = check.isSuccess && check.stdout.any { it.trim() == "EXISTS" }
        return PreflightCheckItem(
            id = id,
            title = title,
            category = "Kernel Devices",
            status = if (exists) CheckStatus.PASS else CheckStatus.FAIL,
            detail = if (exists) "$path is present and accessible" else "$path is missing",
            remediation = if (exists) null else remediation,
        )
    }

    private suspend fun checkNetworkTools(): PreflightCheckItem {
        val res = rootShell.exec("command -v ip >/dev/null 2>&1 && command -v iptables >/dev/null 2>&1 && echo READY")
        val ready = res.isSuccess && res.stdout.any { it.trim() == "READY" }
        return PreflightCheckItem(
            id = "net_tools",
            title = "Policy Routing & Firewall Tools (ip / iptables)",
            category = "Networking",
            status = if (ready) CheckStatus.PASS else CheckStatus.FAIL,
            detail =
                if (ready) {
                    "ip and iptables are available (compatible with kernel 4.14 and GKI)"
                } else {
                    "Missing ip or iptables in root PATH"
                },
            remediation = if (ready) null else "Ensure /system/bin/ip and /system/bin/iptables are installed.",
        )
    }

    private suspend fun checkKernelConfig(kernelRelease: String): List<PreflightCheckItem> {
        val cfgRes =
            rootShell.exec(
                "if [ -r /proc/config.gz ]; then gzip -dc /proc/config.gz 2>/dev/null | " +
                    "grep -E '^CONFIG_(PPP|PPP_MPPE|PPPOL2TP|PPTP|XFRM_USER|INET_ESP)='; " +
                    "else echo NO_CONFIG_GZ; fi",
            )
        if (cfgRes.stdout.any { it.trim() == "NO_CONFIG_GZ" }) {
            val xfrmCheck = rootShell.exec("ip xfrm state >/dev/null 2>&1 && echo XFRM_OK")
            val xfrmOk = xfrmCheck.stdout.any { it.trim() == "XFRM_OK" }
            return listOf(
                PreflightCheckItem(
                    id = "kernel_cfg",
                    title = "Kernel Config ($kernelRelease)",
                    category = "Kernel Capabilities",
                    status = if (xfrmOk) CheckStatus.WARN else CheckStatus.WARN,
                    detail =
                        "/proc/config.gz is not exposed; XFRM netlink probe " +
                            if (xfrmOk) "succeeded." else "unavailable.",
                    remediation = "Some kernels disable IKCONFIG. Verify protocols directly or inspect kernel build.",
                ),
            )
        }

        val flags = cfgRes.stdout.map { it.trim() }.toSet()
        return listOf(
            evaluateKernelFlag(
                id = "kcfg_ppp",
                title = "Kernel PPP & MPPE",
                present = flags.any { it.startsWith("CONFIG_PPP=") },
                optionalExtra = flags.any { it.startsWith("CONFIG_PPP_MPPE=") },
                passDetail =
                    "CONFIG_PPP enabled" +
                        if (flags.any { it.startsWith("CONFIG_PPP_MPPE=") }) " with MPPE" else " (MPPE absent)",
                failRemediation = "Enable CONFIG_PPP and CONFIG_PPP_MPPE in kernel config.",
            ),
            evaluateKernelFlag(
                id = "kcfg_l2tp_pptp",
                title = "Kernel L2TP / PPTP Modules",
                present = flags.any { it.startsWith("CONFIG_PPPOL2TP=") || it.startsWith("CONFIG_PPTP=") },
                optionalExtra = true,
                passDetail =
                    flags.filter { it.startsWith("CONFIG_PPPOL2TP=") || it.startsWith("CONFIG_PPTP=") }
                        .joinToString(", "),
                failRemediation =
                    "Userspace fallback works for SSTP/PPTP, " +
                        "but kernel L2TP benefits from CONFIG_PPPOL2TP.",
                missingIsWarn = true,
            ),
            evaluateKernelFlag(
                id = "kcfg_xfrm",
                title = "Kernel IPsec XFRM / ESP",
                present =
                    flags.any { it.startsWith("CONFIG_XFRM_USER=") } &&
                        flags.any { it.startsWith("CONFIG_INET_ESP=") },
                optionalExtra = true,
                passDetail = "CONFIG_XFRM_USER and CONFIG_INET_ESP enabled for L2TP/IPsec",
                failRemediation = "Enable CONFIG_XFRM_USER and CONFIG_INET_ESP for strongSwan L2TP/IPsec PSK.",
                missingIsWarn = true,
            ),
        )
    }

    private fun evaluateKernelFlag(
        id: String,
        title: String,
        present: Boolean,
        optionalExtra: Boolean,
        passDetail: String,
        failRemediation: String,
        missingIsWarn: Boolean = false,
    ): PreflightCheckItem {
        val status =
            when {
                present && optionalExtra -> CheckStatus.PASS
                present -> CheckStatus.WARN
                missingIsWarn -> CheckStatus.WARN
                else -> CheckStatus.FAIL
            }
        return PreflightCheckItem(
            id = id,
            title = title,
            category = "Kernel Capabilities",
            status = status,
            detail = if (present) passDetail else "Not detected in /proc/config.gz",
            remediation = if (status == CheckStatus.PASS) null else failRemediation,
        )
    }
}
