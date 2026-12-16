package com.tunnelgum.app.engine.config

import com.tunnelgum.app.domain.model.AuthMethod
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.SstpCertMode
import com.tunnelgum.app.domain.model.VpnProtocol
import com.tunnelgum.app.engine.root.BinaryResolver.Companion.shellQuote

data class GeneratedProtocolPlan(
    val filesToWrite: Map<String, String>,
    val launchSteps: List<DaemonLaunchStep>,
)

data class DaemonLaunchStep(
    val name: String,
    val command: String,
    val pidFile: String,
    val postStartDelayMs: Long = 0L,
)

object ProtocolConfigGenerator {
    private data class PlanContext(
        val profile: Profile,
        val dir: String,
        val pppOptionsPath: String,
        val pppdPath: String,
        val binaries: Map<String, String>,
        val files: MutableMap<String, String> = linkedMapOf(),
        val steps: MutableList<DaemonLaunchStep> = mutableListOf(),
    )

    fun generate(
        profile: Profile,
        runtimeDir: String,
        binaries: Map<String, String>,
    ): GeneratedProtocolPlan {
        val dir = runtimeDir.trimEnd('/')
        val pppdPath = requireNotNull(binaries["pppd"]) { "Missing pppd binary." }
        val pppOptionsPath = "$dir/options.ppp"
        val ctx =
            PlanContext(
                profile = profile,
                dir = dir,
                pppOptionsPath = pppOptionsPath,
                pppdPath = pppdPath,
                binaries = binaries,
            )
        val ipUpPath = "$dir/ip-up.sh"
        ctx.files[ipUpPath] = buildIpUpScript(dir)
        ctx.files[pppOptionsPath] = buildPppOptions(profile, ipUpPath)

        when (profile.protocol) {
            VpnProtocol.L2TP -> appendL2tpSteps(ctx, withIpsec = false)
            VpnProtocol.L2TP_IPSEC -> appendL2tpSteps(ctx, withIpsec = true)
            VpnProtocol.SSTP -> appendSstpSteps(ctx)
            VpnProtocol.PPTP -> appendPptpSteps(ctx)
        }

        return GeneratedProtocolPlan(
            filesToWrite = ctx.files,
            launchSteps = ctx.steps,
        )
    }

    private fun appendL2tpSteps(
        ctx: PlanContext,
        withIpsec: Boolean,
    ) {
        val xl2tpdPath = requireNotNull(ctx.binaries["xl2tpd"]) { "Missing xl2tpd binary." }
        val xl2tpdConfPath = "${ctx.dir}/xl2tpd.conf"
        val controlPath = "${ctx.dir}/l2tp-control"

        if (withIpsec) {
            val charonPath = requireNotNull(ctx.binaries["charon"]) { "Missing strongSwan charon binary." }
            val swanctlPath = requireNotNull(ctx.binaries["swanctl"]) { "Missing strongSwan swanctl binary." }
            val strongswanConfPath = "${ctx.dir}/strongswan.conf"
            val viciSocketPath = "${ctx.dir}/charon.vici"
            val swanctlConfPath = "${ctx.dir}/swanctl.conf"
            ctx.files[strongswanConfPath] = buildStrongswanConfig(viciSocketPath)
            ctx.files[swanctlConfPath] = buildSwanctlConfig(ctx.profile)
            val envPrefix = "STRONGSWAN_CONF=${shellQuote(strongswanConfPath)}"
            val viciUri = "unix://$viciSocketPath"
            ctx.steps +=
                DaemonLaunchStep(
                    name = "charon",
                    command =
                        "rm -f ${shellQuote(viciSocketPath)}; " +
                            "$envPrefix ${shellQuote(charonPath)} --debug-ike 1 --debug-cfg 1 --debug-knl 1",
                    pidFile = "${ctx.dir}/charon.pid",
                    postStartDelayMs = 800L,
                )
            ctx.steps +=
                DaemonLaunchStep(
                    name = "swanctl-load",
                    command =
                        "for i in 1 2 3 4 5 6 7 8 9 10; do " +
                            "[ -S ${shellQuote(viciSocketPath)} ] && break; sleep 0.25; done; " +
                            "$envPrefix ${shellQuote(swanctlPath)} --load-creds --noprompt " +
                            "--uri ${shellQuote(viciUri)} --file ${shellQuote(swanctlConfPath)} && " +
                            "$envPrefix ${shellQuote(swanctlPath)} --load-conns " +
                            "--uri ${shellQuote(viciUri)} --file ${shellQuote(swanctlConfPath)} && " +
                            "$envPrefix ${shellQuote(swanctlPath)} --initiate " +
                            "--uri ${shellQuote(viciUri)} --child l2tp-transport",
                    pidFile = "",
                    postStartDelayMs = 1_000L,
                )
        }

        val pppol2tpPluginPath = "${ctx.pppdPath.substringBeforeLast('/')}/libpppol2tp.so"
        ctx.files[xl2tpdConfPath] = buildXl2tpdConfig(ctx.profile, ctx.pppOptionsPath)
        ctx.steps +=
            DaemonLaunchStep(
                name = "xl2tpd",
                command =
                    "rm -f ${shellQuote(controlPath)}; " +
                        "PPPD_PATH=${shellQuote(ctx.pppdPath)} " +
                        "PPPOL2TP_PLUGIN_PATH=${shellQuote(pppol2tpPluginPath)} " +
                        "${shellQuote(xl2tpdPath)} -D " +
                        "-c ${shellQuote(xl2tpdConfPath)} -C ${shellQuote(controlPath)} " +
                        "-p ${shellQuote("${ctx.dir}/xl2tpd.pid")}",
                pidFile = "${ctx.dir}/xl2tpd.pid",
                postStartDelayMs = 800L,
            )
        ctx.steps +=
            DaemonLaunchStep(
                name = "xl2tpd-dial",
                command =
                    "for i in 1 2 3 4 5; do [ -p ${shellQuote(controlPath)} ] && break; sleep 0.2; done; " +
                        "[ -p ${shellQuote(controlPath)} ] && echo 'c tunnelgum' > ${shellQuote(controlPath)}",
                pidFile = "",
            )
    }

    private fun appendSstpSteps(ctx: PlanContext) {
        val sstpcPath = requireNotNull(ctx.binaries["sstpc"]) { "Missing sstpc binary." }
        val certFlags =
            buildList {
                when (ctx.profile.sstpCertMode) {
                    SstpCertMode.SYSTEM_CA -> Unit
                    SstpCertMode.CUSTOM_CA -> {
                        val caPath = "${ctx.dir}/sstp-ca.pem"
                        ctx.files[caPath] = ctx.profile.sstpCustomCaPem
                        add("--ca-cert ${shellQuote(caPath)}")
                    }
                    SstpCertMode.ALLOW_SELF_SIGNED -> add("--cert-warn")
                }
            }.joinToString(" ")
        val endpoint = ctx.profile.endpointDisplay
        val cmd =
            buildString {
                append("PPPD_PATH=")
                append(shellQuote(ctx.pppdPath))
                append(' ')
                append(shellQuote(sstpcPath))
                append(" --log-stderr --log-level 2 --save-server-route ")
                if (certFlags.isNotEmpty()) {
                    append(certFlags)
                    append(' ')
                }
                append("--user ")
                append(shellQuote(ctx.profile.username))
                append(" --password ")
                append(shellQuote(ctx.profile.password))
                append(' ')
                append(shellQuote(endpoint))
                append(" file ")
                append(shellQuote(ctx.pppOptionsPath))
            }
        ctx.steps +=
            DaemonLaunchStep(
                name = "sstpc",
                command = cmd,
                pidFile = "${ctx.dir}/sstpc.pid",
            )
    }

    private fun appendPptpSteps(ctx: PlanContext) {
        val pptpPath = requireNotNull(ctx.binaries["pptp"]) { "Missing pptp binary." }
        val ptyArg = "${shellQuote(pptpPath)} ${shellQuote(ctx.profile.serverHost)} --nolaunchpppd"
        val cmd =
            "${shellQuote(ctx.pppdPath)} nodetach pty ${shellQuote(ptyArg)} " +
                "file ${shellQuote(ctx.pppOptionsPath)}"
        ctx.steps +=
            DaemonLaunchStep(
                name = "pptp",
                command = cmd,
                pidFile = "${ctx.dir}/pptp.pid",
            )
    }

    fun buildPppOptions(
        profile: Profile,
        ipUpScriptPath: String? = null,
    ): String =
        buildString {
            appendLine("ipparam tunnelgum")
            appendLine("noauth")
            appendLine("nolock")
            appendLine("noipv6")
            appendLine("noresolvconf")
            if (!ipUpScriptPath.isNullOrBlank()) {
                appendLine("ip-up-script $ipUpScriptPath")
            }
            appendLine("noipdefault")
            appendLine("nodefaultroute")
            appendLine("nobsdcomp")
            appendLine("nodeflate")
            appendLine("novj")
            appendLine("mtu ${profile.mtu}")
            appendLine("mru ${profile.mru}")
            appendLine("lcp-echo-interval ${profile.lcpEchoIntervalSec}")
            appendLine("lcp-echo-failure ${profile.lcpEchoFailureCount}")
            appendLine("name ${quotePppValue(profile.username)}")
            appendLine("password ${quotePppValue(profile.password)}")
            if (profile.useServerDns) {
                appendLine("usepeerdns")
            }
            when (profile.authMethod) {
                AuthMethod.AUTO -> Unit
                AuthMethod.MSCHAPV2 -> {
                    appendLine("refuse-pap")
                    appendLine("refuse-chap")
                    appendLine("refuse-mschap")
                    appendLine("refuse-eap")
                }
                AuthMethod.CHAP -> {
                    appendLine("refuse-pap")
                    appendLine("refuse-eap")
                }
                AuthMethod.PAP -> {
                    appendLine("refuse-chap")
                    appendLine("refuse-mschap")
                    appendLine("refuse-mschap-v2")
                    appendLine("refuse-eap")
                }
            }
            if (profile.protocol == VpnProtocol.PPTP && profile.pptpRequireMppe128) {
                appendLine("require-mppe-128")
                if (profile.pptpMppeStateless) {
                    appendLine("mppe-stateless")
                }
            }
            appendLine("debug")
            appendLine("logfd 2")
        }

    fun buildXl2tpdConfig(
        profile: Profile,
        pppOptionsPath: String,
    ): String =
        buildString {
            appendLine("[global]")
            appendLine("port = 0")
            appendLine("access control = no")
            appendLine("debug state = yes")
            appendLine()
            appendLine("[lac tunnelgum]")
            appendLine("lns = ${profile.endpointDisplay}")
            appendLine("ppp debug = yes")
            appendLine("pppoptfile = $pppOptionsPath")
            appendLine("length bit = yes")
            appendLine("autodial = no")
            appendLine("redial = no")
        }

    fun buildStrongswanConfig(viciSocketPath: String): String =
        buildString {
            appendLine("charon {")
            appendLine("    install_routes = no")
            appendLine("    install_virtual_ip = no")
            appendLine("    plugins {")
            appendLine("        vici {")
            appendLine("            socket = unix://$viciSocketPath")
            appendLine("        }")
            appendLine("    }")
            appendLine("}")
        }

    fun buildSwanctlConfig(profile: Profile): String {
        val proposals = profile.ipsecProposal.trim().ifEmpty { Profile.DEFAULT_IPSEC_PROPOSAL }
        val localIdLine =
            profile.ipsecIdentifier.trim().takeIf { it.isNotEmpty() }
                ?.let { "            id = \"$it\"\n" }
                ?: ""
        return buildString {
            appendLine("connections {")
            appendLine("    tunnelgum-l2tp {")
            appendLine("        version = 1")
            appendLine("        remote_addrs = ${profile.serverHost}")
            appendLine("        proposals = $proposals")
            appendLine("        encap = yes")
            appendLine("        local {")
            appendLine("            auth = psk")
            append(localIdLine)
            appendLine("        }")
            appendLine("        remote {")
            appendLine("            auth = psk")
            appendLine("        }")
            appendLine("        children {")
            appendLine("            l2tp-transport {")
            appendLine("                mode = transport")
            appendLine("                local_ts = dynamic[17]")
            appendLine("                remote_ts = dynamic[17/${profile.effectivePort}]")
            appendLine("                esp_proposals = ${Profile.DEFAULT_ESP_PROPOSAL}")
            appendLine("            }")
            appendLine("        }")
            appendLine("    }")
            appendLine("}")
            appendLine()
            appendLine("secrets {")
            appendLine("    ike-tunnelgum {")
            appendLine("        secret = \"${escapeDoubleQuoted(profile.ipsecPsk)}\"")
            appendLine("    }")
            appendLine("}")
        }
    }

    private fun buildIpUpScript(runtimeDir: String): String =
        buildString {
            appendLine("#!/system/bin/sh")
            appendLine("RESOLV=${shellQuote("${runtimeDir.trimEnd('/')}/resolv.conf")}")
            appendLine(": > \"\$RESOLV\"")
            appendLine("[ -n \"\$DNS1\" ] && echo \"nameserver \$DNS1\" >> \"\$RESOLV\"")
            appendLine("[ -n \"\$DNS2\" ] && echo \"nameserver \$DNS2\" >> \"\$RESOLV\"")
            appendLine("exit 0")
        }

    private fun quotePppValue(value: String): String = "\"${escapeDoubleQuoted(value)}\""

    private fun escapeDoubleQuoted(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")
}

object SecretRedactor {
    private val keyValuePattern =
        Regex(
            """(?i)(password|secret|psk|--password)\s*([=:\s])\s*("[^"]*"|'[^']*'|\S+)""",
        )

    fun redact(
        line: String,
        knownSecrets: Collection<String> = emptyList(),
    ): String {
        var sanitized = line
        knownSecrets
            .filter { it.length >= 3 }
            .sortedByDescending { it.length }
            .forEach { secret ->
                sanitized = sanitized.replace(secret, "[REDACTED]")
            }
        return keyValuePattern.replace(sanitized) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}[REDACTED]"
        }
    }
}
