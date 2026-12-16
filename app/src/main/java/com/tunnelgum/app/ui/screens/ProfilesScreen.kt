package com.tunnelgum.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.TunnelState
import com.tunnelgum.app.ui.components.ProfileEditorDialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfilesScreen(
    profiles: List<Profile>,
    tunnelState: TunnelState,
    onSaveProfile: (Profile) -> List<String>,
    onDeleteProfile: (Profile) -> Unit,
    onDuplicateProfile: (Profile) -> Unit,
    onTogglePin: (Profile) -> Unit,
    onConnect: (Profile) -> Unit,
    onExportEncrypted: (passphrase: String) -> Unit,
    onExportRedacted: () -> Unit,
    onRequestImport: () -> Unit,
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var editingProfile by remember { mutableStateOf<Profile?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var deletingProfile by remember { mutableStateOf<Profile?>(null) }

    val availableTags =
        remember(profiles) {
            (listOf("Office", "MikroTik", "Home") + profiles.flatMap { it.tags }).distinct()
        }

    val filtered =
        remember(profiles, searchQuery, selectedTag) {
            profiles.filter { profile ->
                val matchesQuery =
                    searchQuery.isBlank() ||
                        profile.name.contains(searchQuery, ignoreCase = true) ||
                        profile.serverHost.contains(searchQuery, ignoreCase = true) ||
                        profile.protocol.displayName.contains(searchQuery, ignoreCase = true)
                val matchesTag = selectedTag == null || profile.tags.any { it.equals(selectedTag, ignoreCase = true) }
                matchesQuery && matchesTag
            }
        }

    val activeProfileId =
        when (tunnelState) {
            is TunnelState.Connected -> tunnelState.profileId
            is TunnelState.Connecting -> tunnelState.profileId
            is TunnelState.Reconnecting -> tunnelState.profileId
            else -> null
        }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateDialog = true },
                modifier = Modifier.testTag("add_profile_fab"),
            ) {
                Icon(Icons.Default.Add, contentDescription = "Add Profile")
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .testTag("profiles_screen"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onRequestImport,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import")
                    }
                    OutlinedButton(
                        onClick = { showExportDialog = true },
                        enabled = profiles.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Export")
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search profiles or hosts...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            item {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = selectedTag == null,
                        onClick = { selectedTag = null },
                        label = { Text("All (${profiles.size})") },
                    )
                    availableTags.forEach { tag ->
                        FilterChip(
                            selected = selectedTag == tag,
                            onClick = { selectedTag = if (selectedTag == tag) null else tag },
                            label = { Text(tag) },
                        )
                    }
                }
            }

            if (filtered.isEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("No Profiles Found", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text =
                                    "Tap + to create an L2TP/IPsec, SSTP, or PPTP Profile using built-in " +
                                        "MikroTik/Windows presets, or import a .tgum backup.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                items(filtered, key = { it.id }) { profile ->
                    ProfileItemCard(
                        profile = profile,
                        isActive = profile.id == activeProfileId,
                        onConnect = { onConnect(profile) },
                        onEdit = { editingProfile = profile },
                        onDuplicate = { onDuplicateProfile(profile) },
                        onTogglePin = { onTogglePin(profile) },
                        onDelete = { deletingProfile = profile },
                    )
                }
            }
        }
    }

    if (showCreateDialog) {
        ProfileEditorDialog(
            initialProfile = null,
            onDismiss = { showCreateDialog = false },
            onSave = onSaveProfile,
        )
    }

    editingProfile?.let { profile ->
        ProfileEditorDialog(
            initialProfile = profile,
            onDismiss = { editingProfile = null },
            onSave = onSaveProfile,
        )
    }

    if (showExportDialog) {
        ExportProfilesDialog(
            onDismiss = { showExportDialog = false },
            onExportEncrypted = { passphrase ->
                showExportDialog = false
                onExportEncrypted(passphrase)
            },
            onExportRedacted = {
                showExportDialog = false
                onExportRedacted()
            },
        )
    }

    deletingProfile?.let { profile ->
        AlertDialog(
            onDismissRequest = { deletingProfile = null },
            title = { Text("Delete Profile?") },
            text = { Text("Remove \"${profile.name}\" and its locally encrypted credentials permanently?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteProfile(profile)
                        deletingProfile = null
                    },
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingProfile = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileItemCard(
    profile: Profile,
    isActive: Boolean,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border =
            BorderStroke(
                width = if (isActive) 1.5.dp else 1.dp,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
            ),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = profile.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "${profile.serverHost}:${profile.port} · ${profile.username}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = profile.protocol.shortLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AssistChip(
                    onClick = {},
                    label = { Text(profile.routingMode.displayName) },
                )
                profile.tags.forEach { tag ->
                    AssistChip(onClick = {}, label = { Text(tag) })
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = onConnect) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isActive) "Reconnect" else "Connect")
                }
                Row {
                    IconButton(onClick = onTogglePin) {
                        Icon(
                            imageVector = if (profile.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                            contentDescription = "Pin for Quick Settings",
                            tint =
                                if (profile.isPinned) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                    IconButton(onClick = onDuplicate) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate Profile")
                    }
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit Profile")
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete Profile")
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportProfilesDialog(
    onDismiss: () -> Unit,
    onExportEncrypted: (String) -> Unit,
    onExportRedacted: () -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export Profiles") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text =
                        "Export an encrypted .tgum archive (with credentials protected by PBKDF2 + AES-GCM), " +
                            "or a redacted JSON template with all passwords and PSKs stripped.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase (min 6 chars for .tgum)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = passphrase.length >= 6,
                onClick = { onExportEncrypted(passphrase) },
            ) {
                Text("Encrypted .tgum")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onExportRedacted) {
                    Text("Redacted JSON")
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        },
    )
}
