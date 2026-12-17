package com.tunnelgum.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.tunnelgum.app.BuildConfig
import com.tunnelgum.app.domain.model.AppSettings
import com.tunnelgum.app.domain.model.EngineMode
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.ThemeMode
import com.tunnelgum.app.ui.theme.StatusError

@Composable
fun SettingsScreen(
    settings: AppSettings,
    profiles: List<Profile>,
    onEngineModeChange: (EngineMode) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    onCustomBinaryDirSave: (String) -> Unit,
    onAutoConnectOnBootChange: (Boolean, String?) -> Unit,
    onExportDiagnosticBundle: () -> Unit,
    onEmergencyNetworkReset: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    var binaryDirDraft by remember(settings.customBinaryDir) { mutableStateOf(settings.customBinaryDir) }
    var showResetConfirm by remember { mutableStateOf(false) }

    LazyColumn(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("settings_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            SettingsCard(title = "VPN Engine") {
                Text(
                    text = "Execution Mode",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier.fillMaxWidth().testTag("engine_mode_selector"),
                ) {
                    EngineMode.entries.forEachIndexed { idx, mode ->
                        SegmentedButton(
                            selected = settings.engineMode == mode,
                            onClick = { onEngineModeChange(mode) },
                            shape = SegmentedButtonDefaults.itemShape(idx, EngineMode.entries.size),
                        ) {
                            Text(mode.displayName)
                        }
                    }
                }
                val engineDescription =
                    when (settings.engineMode) {
                        EngineMode.AUTO ->
                            "Automatically uses Root Kernel Fast-Path when KernelSU/BakaSU + binaries are ready, " +
                                "and falls back to Non-Root Android VpnService on unrooted devices."
                        EngineMode.ROOT ->
                            "Kernel Fast-Path via libsu (strongSwan, xl2tpd, pppd, sstpc, pptp). " +
                                "Supports PPTP, hotspot routing, and runs alongside other VpnService apps."
                        EngineMode.NON_ROOT ->
                            "Pure Android VpnService userspace engine — no root required. " +
                                "Supports L2TP/IPsec PSK, L2TP (Plain), and SSTP (PPTP requires Root)."
                    }
                Text(
                    text = engineDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            SettingsCard(title = "Appearance") {
                Text(
                    text = "Theme Mode",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { idx, mode ->
                        SegmentedButton(
                            selected = settings.themeMode == mode,
                            onClick = { onThemeModeChange(mode) },
                            shape = SegmentedButtonDefaults.itemShape(idx, ThemeMode.entries.size),
                        ) {
                            Text(mode.displayName)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Material You Dynamic Color", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "Off keeps Tunnel Gum's signature Blue palette",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.dynamicColor,
                        onCheckedChange = onDynamicColorChange,
                    )
                }
            }
        }

        item {
            SettingsCard(title = "Native Binary Resolution") {
                Text(
                    text =
                        "Bundled binaries in jniLibs/arm64-v8a are prioritized first. Set a fallback directory " +
                            "if you supply pppd/xl2tpd/charon/sstpc/pptp via a KernelSU/BakaSU module.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = binaryDirDraft,
                    onValueChange = { binaryDirDraft = it },
                    label = { Text("Custom Binary Directory (optional)") },
                    placeholder = { Text("/data/adb/modules/tunnel-gum-binaries/bin") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = { onCustomBinaryDirSave(binaryDirDraft) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Save & Re-Run Preflight")
                }
            }
        }

        item {
            SettingsCard(title = "Automation") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Auto-Connect on Boot", style = MaterialTheme.typography.bodyLarge)
                        val targetName =
                            profiles.firstOrNull { it.id == settings.bootProfileId }?.name
                                ?: profiles.firstOrNull { it.isPinned }?.name
                                ?: "Pinned / Last Used Profile"
                        Text(
                            text = "Target: $targetName",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.autoConnectOnBoot,
                        onCheckedChange = { enabled ->
                            val targetId =
                                settings.bootProfileId
                                    ?: profiles.firstOrNull { it.isPinned }?.id
                                    ?: profiles.firstOrNull()?.id
                            onAutoConnectOnBootChange(enabled, targetId)
                        },
                    )
                }
            }
        }

        item {
            SettingsCard(title = "Diagnostics & Safety") {
                OutlinedButton(
                    onClick = onExportDiagnosticBundle,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export Redacted Diagnostic Bundle")
                }
                Button(
                    onClick = { showResetConfirm = true },
                    colors = ButtonDefaults.buttonColors(containerColor = StatusError),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("emergency_reset_button"),
                ) {
                    Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Emergency Network Reset")
                }
                Text(
                    text =
                        "Kills any orphaned VPN daemons and removes Tunnel Gum's isolated table 210 rules, " +
                            "DNS redirects, and Kill Switch chains without touching system rules.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("settings_about_row"),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenAbout)
                            .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(text = "About", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Tunnel Gum v${BuildConfig.VERSION_NAME} · Source code & licenses",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("Run Emergency Network Reset?") },
            text = {
                Text(
                    "This terminates all Tunnel Gum daemons and removes Tunnel Gum's routing, DNS, " +
                        "and Kill Switch rules immediately.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetConfirm = false
                        onEmergencyNetworkReset()
                    },
                ) {
                    Text("Reset Now", color = StatusError)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
