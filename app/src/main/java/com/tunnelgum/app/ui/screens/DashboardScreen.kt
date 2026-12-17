package com.tunnelgum.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.tunnelgum.app.domain.model.ConnectionRecord
import com.tunnelgum.app.domain.model.DiagnosticProbeResult
import com.tunnelgum.app.domain.model.EngineMode
import com.tunnelgum.app.domain.model.LogEntry
import com.tunnelgum.app.domain.model.LogLevel
import com.tunnelgum.app.domain.model.LogSource
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.TunnelState
import com.tunnelgum.app.ui.components.Formatters
import com.tunnelgum.app.ui.components.MetricCard
import com.tunnelgum.app.ui.components.SectionHeader
import com.tunnelgum.app.ui.components.StatusPill
import com.tunnelgum.app.ui.components.ThroughputSparkline
import com.tunnelgum.app.ui.state.TunnelGumUiState
import com.tunnelgum.app.ui.theme.StatusConnected
import com.tunnelgum.app.ui.theme.StatusConnectedContainerDark
import com.tunnelgum.app.ui.theme.StatusConnectedContainerLight
import com.tunnelgum.app.ui.theme.StatusError
import com.tunnelgum.app.ui.theme.StatusErrorContainerDark
import com.tunnelgum.app.ui.theme.StatusErrorContainerLight
import com.tunnelgum.app.ui.theme.StatusWarning
import com.tunnelgum.app.ui.theme.StatusWarningContainerDark
import com.tunnelgum.app.ui.theme.StatusWarningContainerLight
import kotlinx.coroutines.delay

@Composable
fun DashboardScreen(
    uiState: TunnelGumUiState,
    onConnect: (Profile) -> Unit,
    onDisconnect: () -> Unit,
    onEngineModeChange: (EngineMode) -> Unit,
    onOpenProfiles: () -> Unit,
    onRunPing: (String) -> Unit,
    onRunTcpProbe: (String, Int) -> Unit,
    onRunRouteInspector: () -> Unit,
    onClearLogs: () -> Unit,
    onClearHistory: () -> Unit,
    onCopiedLogs: () -> Unit,
) {
    var selectedSubTab by remember { mutableIntStateOf(0) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(uiState.tunnelState) {
        if (uiState.tunnelState is TunnelState.Connected) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }

    LazyColumn(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("dashboard_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            HeroTunnelCard(
                tunnelState = uiState.tunnelState,
                preferredProfile = uiState.preferredProfile,
                engineMode = uiState.settings.engineMode,
                nowMs = nowMs,
                onConnect = onConnect,
                onDisconnect = onDisconnect,
                onEngineModeChange = onEngineModeChange,
                onOpenProfiles = onOpenProfiles,
            )
        }

        if (uiState.tunnelState is TunnelState.Connected) {
            item {
                LiveMetricsSection(state = uiState.tunnelState, nowMs = nowMs)
            }
        }

        item {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val tabs = listOf("Logs (${uiState.logs.size})", "Diagnostics", "History")
                tabs.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = selectedSubTab == idx,
                        onClick = { selectedSubTab = idx },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = tabs.size),
                    ) {
                        Text(label, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        when (selectedSubTab) {
            0 ->
                item {
                    LiveLogPanel(
                        logs = uiState.logs,
                        onClear = onClearLogs,
                        onCopied = onCopiedLogs,
                    )
                }
            1 ->
                item {
                    DiagnosticsToolkitPanel(
                        defaultHost =
                            (uiState.tunnelState as? TunnelState.Connected)?.gatewayIp
                                ?: uiState.preferredProfile?.serverHost
                                ?: "1.1.1.1",
                        isRunning = uiState.isRunningProbe,
                        results = uiState.probeResults,
                        onRunPing = onRunPing,
                        onRunTcpProbe = onRunTcpProbe,
                        onRunRouteInspector = onRunRouteInspector,
                    )
                }
            2 -> {
                item {
                    SectionHeader(
                        title = "Recent Tunnel Sessions",
                        trailing = {
                            if (uiState.connectionHistory.isNotEmpty()) {
                                OutlinedButton(onClick = onClearHistory) {
                                    Text("Clear")
                                }
                            }
                        },
                    )
                }
                if (uiState.connectionHistory.isEmpty()) {
                    item {
                        EmptySubCard("No tunnel sessions recorded yet.")
                    }
                } else {
                    items(uiState.connectionHistory, key = { it.id }) { record ->
                        ConnectionRecordCard(record = record)
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroTunnelCard(
    tunnelState: TunnelState,
    preferredProfile: Profile?,
    engineMode: EngineMode,
    nowMs: Long,
    onConnect: (Profile) -> Unit,
    onDisconnect: () -> Unit,
    onEngineModeChange: (EngineMode) -> Unit,
    onOpenProfiles: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val visual =
        when (tunnelState) {
            is TunnelState.Connected ->
                StatusVisual(
                    label = "Connected",
                    dotColor = StatusConnected,
                    pillBg = if (dark) StatusConnectedContainerDark else StatusConnectedContainerLight,
                    pillFg = StatusConnected,
                )
            is TunnelState.Connecting ->
                StatusVisual(
                    label = "Connecting",
                    dotColor = StatusWarning,
                    pillBg = if (dark) StatusWarningContainerDark else StatusWarningContainerLight,
                    pillFg = StatusWarning,
                )
            is TunnelState.Reconnecting ->
                StatusVisual(
                    label = "Reconnecting #${tunnelState.attempt}",
                    dotColor = StatusWarning,
                    pillBg = if (dark) StatusWarningContainerDark else StatusWarningContainerLight,
                    pillFg = StatusWarning,
                )
            is TunnelState.Disconnecting ->
                StatusVisual(
                    label = "Disconnecting",
                    dotColor = StatusWarning,
                    pillBg = if (dark) StatusWarningContainerDark else StatusWarningContainerLight,
                    pillFg = StatusWarning,
                )
            is TunnelState.Error ->
                StatusVisual(
                    label = "Error",
                    dotColor = StatusError,
                    pillBg = if (dark) StatusErrorContainerDark else StatusErrorContainerLight,
                    pillFg = StatusError,
                )
            TunnelState.Disconnected ->
                StatusVisual(
                    label = "Disconnected",
                    dotColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    pillBg = MaterialTheme.colorScheme.surfaceVariant,
                    pillFg = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    label = visual.label,
                    dotColor = visual.dotColor,
                    containerColor = visual.pillBg,
                    contentColor = visual.pillFg,
                )
                if (tunnelState is TunnelState.Connected) {
                    Text(
                        text = Formatters.formatDuration(nowMs - tunnelState.connectedAtEpochMs),
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    AssistChip(
                        onClick = {
                            val entries = EngineMode.entries
                            val next = entries[(entries.indexOf(engineMode) + 1) % entries.size]
                            onEngineModeChange(next)
                        },
                        label = { Text("Engine: ${engineMode.displayName}") },
                        modifier = Modifier.testTag("dashboard_engine_chip"),
                    )
                }
            }

            when (tunnelState) {
                is TunnelState.Connected -> {
                    Text(
                        text = tunnelState.profileName,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text =
                            "${tunnelState.protocol.displayName} · ${tunnelState.activeEngine.shortLabel} · " +
                                tunnelState.routingMode.displayName +
                                if (tunnelState.killSwitchActive) " · Kill Switch" else "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is TunnelState.Connecting -> {
                    Text(text = tunnelState.profileName, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = tunnelState.stage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                is TunnelState.Reconnecting -> {
                    Text(text = tunnelState.profileName, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "Retrying in ${tunnelState.nextRetrySec}s · ${tunnelState.reason}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is TunnelState.Error -> {
                    Text(
                        text = tunnelState.profileName ?: "Tunnel Error",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = tunnelState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                is TunnelState.Disconnecting -> {
                    Text(
                        text = "Disconnecting ${tunnelState.profileName}...",
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                TunnelState.Disconnected -> {
                    Text(
                        text = preferredProfile?.name ?: "No Active Tunnel",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text =
                            if (preferredProfile != null) {
                                "${preferredProfile.protocol.displayName} · ${preferredProfile.serverHost}"
                            } else {
                                "Create a VPN Profile in the Profiles tab to establish a tunnel."
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val isActive =
                tunnelState is TunnelState.Connected ||
                    tunnelState is TunnelState.Connecting ||
                    tunnelState is TunnelState.Reconnecting

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isActive) {
                    Button(
                        onClick = onDisconnect,
                        colors = ButtonDefaults.buttonColors(containerColor = StatusError),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("disconnect_button"),
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Disconnect Tunnel")
                    }
                } else if (preferredProfile != null) {
                    Button(
                        onClick = { onConnect(preferredProfile) },
                        modifier =
                            Modifier
                                .weight(1f)
                                .testTag("quick_connect_button"),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Connect")
                    }
                    OutlinedButton(onClick = onOpenProfiles) {
                        Text("Switch")
                    }
                } else {
                    Button(
                        onClick = onOpenProfiles,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Create First Profile")
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveMetricsSection(
    state: TunnelState.Connected,
    nowMs: Long,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MetricCard(
                label = "Assigned IP",
                value = state.assignedIp,
                secondaryValue = "Interface: ${state.interfaceName}",
                modifier = Modifier.weight(1f),
            )
            MetricCard(
                label = "Gateway / DNS",
                value = state.gatewayIp,
                secondaryValue = state.activeDns.joinToString(", ").ifEmpty { "System DNS" },
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MetricCard(
                label = "Download (RX)",
                value = Formatters.formatRate(state.trafficStats.rxBytesPerSec),
                secondaryValue = "Total: ${Formatters.formatBytes(state.trafficStats.rxBytes)}",
                modifier = Modifier.weight(1f),
            )
            MetricCard(
                label = "Upload (TX)",
                value = Formatters.formatRate(state.trafficStats.txBytesPerSec),
                secondaryValue = "Total: ${Formatters.formatBytes(state.trafficStats.txBytes)}",
                modifier = Modifier.weight(1f),
            )
        }
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Live Throughput", style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = "Uptime ${Formatters.formatDuration(nowMs - state.connectedAtEpochMs)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                ThroughputSparkline(
                    rxSamples = state.trafficStats.rxHistory,
                    txSamples = state.trafficStats.txHistory,
                    rxColor = MaterialTheme.colorScheme.primary,
                    txColor = StatusConnected,
                )
            }
        }
    }
}

@Composable
private fun LiveLogPanel(
    logs: List<LogEntry>,
    onClear: () -> Unit,
    onCopied: () -> Unit,
) {
    var selectedSource by remember { mutableStateOf<LogSource?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current

    val filtered =
        remember(logs, selectedSource, searchQuery) {
            logs.filter { entry ->
                (selectedSource == null || entry.source == selectedSource) &&
                    (searchQuery.isBlank() || entry.message.contains(searchQuery, ignoreCase = true))
            }.takeLast(120)
        }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Real-Time Daemon Logs", style = MaterialTheme.typography.titleMedium)
                Row {
                    IconButton(
                        onClick = {
                            val text =
                                filtered.joinToString("\n") {
                                    "[${it.level.label}][${it.source.label}] ${it.message}"
                                }
                            clipboard.setText(AnnotatedString(text))
                            onCopied()
                        },
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy logs")
                    }
                    IconButton(onClick = onClear) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear logs")
                    }
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Filter log output...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = selectedSource == null,
                    onClick = { selectedSource = null },
                    label = { Text("All") },
                )
                LogSource.entries.forEach { src ->
                    FilterChip(
                        selected = selectedSource == src,
                        onClick = { selectedSource = if (selectedSource == src) null else src },
                        label = { Text(src.label) },
                    )
                }
            }

            if (filtered.isEmpty()) {
                Text(
                    text = "No daemon output yet. Connect a tunnel or run diagnostics to stream live logs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    filtered.forEach { entry ->
                        val tint =
                            when (entry.level) {
                                LogLevel.ERROR -> StatusError
                                LogLevel.WARN -> StatusWarning
                                LogLevel.INFO -> MaterialTheme.colorScheme.onSurface
                                LogLevel.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        Text(
                            text = "[${entry.source.label}] ${entry.message}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = tint,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsToolkitPanel(
    defaultHost: String,
    isRunning: Boolean,
    results: List<DiagnosticProbeResult>,
    onRunPing: (String) -> Unit,
    onRunTcpProbe: (String, Int) -> Unit,
    onRunRouteInspector: () -> Unit,
) {
    var targetHost by remember(defaultHost) { mutableStateOf(defaultHost) }
    var targetPort by remember { mutableStateOf("8291") }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Quick Diagnostics Toolkit", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = targetHost,
                        onValueChange = { targetHost = it },
                        label = { Text("Host / IP") },
                        singleLine = true,
                        modifier = Modifier.weight(2f),
                    )
                    OutlinedTextField(
                        value = targetPort,
                        onValueChange = { targetPort = it.filter(Char::isDigit) },
                        label = { Text("TCP Port") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AssistChip(onClick = { targetPort = "8291" }, label = { Text("Winbox 8291") })
                    AssistChip(onClick = { targetPort = "22" }, label = { Text("SSH 22") })
                    AssistChip(onClick = { targetPort = "3389" }, label = { Text("RDP 3389") })
                    AssistChip(onClick = { targetPort = "443" }, label = { Text("HTTPS 443") })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        enabled = !isRunning,
                        onClick = { onRunPing(targetHost) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Ping")
                    }
                    OutlinedButton(
                        enabled = !isRunning,
                        onClick = { onRunTcpProbe(targetHost, targetPort.toIntOrNull() ?: 8291) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("TCP Probe")
                    }
                }
                OutlinedButton(
                    enabled = !isRunning,
                    onClick = onRunRouteInspector,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Route, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Inspect Active Route Table (table 210)")
                }
                if (isRunning) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        results.forEach { res ->
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${res.kind.displayName} · ${res.target}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = if (res.success) "OK" else "FAIL",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (res.success) StatusConnected else StatusError,
                        )
                    }
                    Text(
                        text = res.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (res.rawOutput.isNotBlank()) {
                        Text(
                            text = res.rawOutput,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionRecordCard(record: ConnectionRecord) {
    val duration = record.endedAtEpochMs?.let { Formatters.formatDuration(it - record.startedAtEpochMs) } ?: "Active"
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "${record.profileName} (${record.protocol.shortLabel})",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = duration,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = "RX ${Formatters.formatBytes(record.rxBytes)} · TX ${Formatters.formatBytes(record.txBytes)}",
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = record.exitReason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EmptySubCard(message: String) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
        )
    }
}

private data class StatusVisual(
    val label: String,
    val dotColor: androidx.compose.ui.graphics.Color,
    val pillBg: androidx.compose.ui.graphics.Color,
    val pillFg: androidx.compose.ui.graphics.Color,
)
