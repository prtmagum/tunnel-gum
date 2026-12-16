package com.tunnelgum.app.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.tunnelgum.app.domain.model.CheckStatus
import com.tunnelgum.app.domain.model.PreflightCheckItem
import com.tunnelgum.app.domain.model.PreflightReport
import com.tunnelgum.app.ui.components.MetricCard
import com.tunnelgum.app.ui.theme.StatusConnected
import com.tunnelgum.app.ui.theme.StatusError
import com.tunnelgum.app.ui.theme.StatusWarning

@Composable
fun PreflightScreen(
    report: PreflightReport?,
    isRunning: Boolean,
    onRerun: () -> Unit,
) {
    LazyColumn(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("preflight_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Environment Preflight Check", style = MaterialTheme.typography.titleLarge)
                            Text(
                                text =
                                    report?.let {
                                        "${it.rootProvider.displayName} · Kernel ${it.kernelRelease} · ${it.deviceAbi}"
                                    } ?: "Auditing root provider, kernel nodes, and native binaries...",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(
                            enabled = !isRunning,
                            onClick = onRerun,
                            modifier = Modifier.testTag("rerun_preflight_button"),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Recheck")
                        }
                    }
                    if (isRunning) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        if (report != null) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricCard(
                        label = "Passed",
                        value = report.passedCount.toString(),
                        modifier = Modifier.weight(1f),
                    )
                    MetricCard(
                        label = "Warnings",
                        value = report.warningCount.toString(),
                        modifier = Modifier.weight(1f),
                    )
                    MetricCard(
                        label = "Failed",
                        value = report.failedCount.toString(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            items(report.items, key = { it.id }) { item ->
                PreflightItemCard(item = item)
            }
        }
    }
}

@Composable
private fun PreflightItemCard(item: PreflightCheckItem) {
    val (icon, tint) =
        when (item.status) {
            CheckStatus.PASS -> Icons.Default.CheckCircle to StatusConnected
            CheckStatus.WARN -> Icons.Default.Warning to StatusWarning
            CheckStatus.FAIL -> Icons.Default.Error to StatusError
        }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = item.status.name,
                tint = tint,
                modifier = Modifier.size(22.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(text = item.title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = item.detail,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                item.remediation?.let { hint ->
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
