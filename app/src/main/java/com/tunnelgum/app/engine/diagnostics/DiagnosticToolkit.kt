package com.tunnelgum.app.engine.diagnostics

import com.tunnelgum.app.domain.model.DiagnosticProbeResult
import com.tunnelgum.app.domain.model.LogEntry
import com.tunnelgum.app.domain.model.PreflightReport
import com.tunnelgum.app.domain.model.ProbeKind
import com.tunnelgum.app.domain.model.TunnelState
import com.tunnelgum.app.engine.config.SecretRedactor
import com.tunnelgum.app.engine.root.BinaryResolver.Companion.shellQuote
import com.tunnelgum.app.engine.root.RootShell
import com.tunnelgum.app.engine.routing.RoutingCommandBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

class DiagnosticToolkit(
    private val rootShell: RootShell,
) {
    suspend fun runPing(
        target: String,
        interfaceName: String?,
    ): DiagnosticProbeResult {
        val cleanTarget = target.trim()
        if (cleanTarget.isEmpty()) {
            return DiagnosticProbeResult(
                kind = ProbeKind.PING,
                target = "",
                success = false,
                summary = "Target host or IP is required.",
                rawOutput = "",
            )
        }
        val ifaceFlag = interfaceName?.takeIf { it.isNotBlank() }?.let { "-I ${shellQuote(it)} " }.orEmpty()
        val result = rootShell.exec("ping -c 3 -W 2 $ifaceFlag${shellQuote(cleanTarget)}")
        val summaryLine =
            result.stdout.lastOrNull { it.contains("rtt") || it.contains("packet loss") }
                ?: if (result.isSuccess) "Host reachable" else "Ping failed (exit ${result.exitCode})"
        return DiagnosticProbeResult(
            kind = ProbeKind.PING,
            target = cleanTarget,
            success = result.isSuccess,
            summary = summaryLine,
            rawOutput = result.combinedOutput.ifBlank { "No output" },
        )
    }

    suspend fun runTcpPortProbe(
        host: String,
        port: Int,
        timeoutMs: Int = 3_000,
    ): DiagnosticProbeResult =
        withContext(Dispatchers.IO) {
            val cleanHost = host.trim()
            if (cleanHost.isEmpty() || port !in 1..65535) {
                return@withContext DiagnosticProbeResult(
                    kind = ProbeKind.TCP_PORT,
                    target = "$cleanHost:$port",
                    success = false,
                    summary = "Invalid host or TCP port.",
                    rawOutput = "",
                )
            }
            val startMs = System.currentTimeMillis()
            runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(cleanHost, port), timeoutMs)
                }
                val elapsedMs = System.currentTimeMillis() - startMs
                DiagnosticProbeResult(
                    kind = ProbeKind.TCP_PORT,
                    target = "$cleanHost:$port",
                    success = true,
                    summary = "TCP $port open (${elapsedMs}ms)",
                    rawOutput = "Connected to $cleanHost:$port in ${elapsedMs}ms",
                )
            }.getOrElse { error ->
                DiagnosticProbeResult(
                    kind = ProbeKind.TCP_PORT,
                    target = "$cleanHost:$port",
                    success = false,
                    summary = "TCP $port unreachable: ${error.message ?: "timeout"}",
                    rawOutput = error.toString(),
                )
            }
        }

    suspend fun inspectRoutingTable(): DiagnosticProbeResult {
        val tableId = RoutingCommandBuilder.ROUTING_TABLE_ID
        val result =
            rootShell.exec(
                "echo '=== IP RULES ==='; ip rule list; " +
                    "echo '=== TABLE $tableId ==='; ip route show table $tableId; " +
                    "echo '=== PPP INTERFACES ==='; " +
                    "ip -4 addr show | grep -A 3 'ppp' || echo 'No active ppp interface'",
            )
        return DiagnosticProbeResult(
            kind = ProbeKind.ROUTE_TABLE,
            target = "table $tableId",
            success = result.isSuccess,
            summary = if (result.isSuccess) "Captured routing table $tableId snapshot" else "Failed to inspect routes",
            rawOutput = result.combinedOutput.ifBlank { "No route entries" },
        )
    }

    suspend fun buildRedactedDiagnosticBundle(
        tunnelState: TunnelState,
        preflightReport: PreflightReport?,
        logs: List<LogEntry>,
        knownSecrets: Collection<String> = emptyList(),
    ): String {
        val routeSnapshot = inspectRoutingTable()
        val rawBundle =
            buildString {
                appendLine("# Tunnel Gum Diagnostic Bundle")
                appendLine("Generated: ${System.currentTimeMillis()}")
                appendLine("Tunnel State: $tunnelState")
                appendLine()
                appendLine("## Preflight Summary")
                if (preflightReport == null) {
                    appendLine("Not executed yet.")
                } else {
                    appendLine("Root: ${preflightReport.rootProvider.displayName} (${preflightReport.rootVersion})")
                    appendLine("Kernel: ${preflightReport.kernelRelease} | ABI: ${preflightReport.deviceAbi}")
                    preflightReport.items.forEach { item ->
                        appendLine("- [${item.status}] ${item.title}: ${item.detail}")
                    }
                }
                appendLine()
                appendLine("## Routing Snapshot")
                appendLine(routeSnapshot.rawOutput)
                appendLine()
                appendLine("## Recent Daemon & Routing Logs (${logs.size} lines)")
                logs.takeLast(200).forEach { entry ->
                    appendLine("[${entry.level.label}][${entry.source.label}] ${entry.message}")
                }
            }
        return SecretRedactor.redact(rawBundle, knownSecrets)
    }
}
