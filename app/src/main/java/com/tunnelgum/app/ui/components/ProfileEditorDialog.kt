package com.tunnelgum.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tunnelgum.app.domain.model.AuthMethod
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.RoutingMode
import com.tunnelgum.app.domain.model.SstpCertMode
import com.tunnelgum.app.domain.model.VendorPreset
import com.tunnelgum.app.domain.model.VpnProtocol

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProfileEditorDialog(
    initialProfile: Profile?,
    onDismiss: () -> Unit,
    onSave: (Profile) -> List<String>,
) {
    val isEditing = initialProfile != null
    var draft by remember(initialProfile) {
        mutableStateOf(
            initialProfile ?: Profile(
                name = "",
                protocol = VpnProtocol.L2TP_IPSEC,
                serverHost = "",
                username = "",
            ),
        )
    }
    var portText by remember(draft.id, draft.protocol) { mutableStateOf(draft.port.toString()) }
    var mtuText by remember(draft.id) { mutableStateOf(draft.mtu.toString()) }
    var mruText by remember(draft.id) { mutableStateOf(draft.mru.toString()) }
    var splitRoutesText by remember(draft.id) { mutableStateOf(draft.splitRoutes.joinToString("\n")) }
    var customDnsText by remember(draft.id) { mutableStateOf(draft.customDnsServers.joinToString(", ")) }
    var tagsText by remember(draft.id) { mutableStateOf(draft.tags.joinToString(", ")) }
    var showPassword by remember { mutableStateOf(false) }
    var showPsk by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var validationErrors by remember { mutableStateOf<List<String>>(emptyList()) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = { Text(if (isEditing) "Edit Profile" else "New Profile") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Close")
                        }
                    },
                    actions = {
                        TextButton(
                            modifier = Modifier.testTag("save_profile_button"),
                            onClick = {
                                val parsedRoutes =
                                    splitRoutesText
                                        .split("\n", ",")
                                        .map { it.trim() }
                                        .filter { it.isNotEmpty() }
                                val parsedDns =
                                    customDnsText
                                        .split(",", " ", "\n")
                                        .map { it.trim() }
                                        .filter { it.isNotEmpty() }
                                val parsedTags =
                                    tagsText
                                        .split(",")
                                        .map { it.trim() }
                                        .filter { it.isNotEmpty() }
                                        .distinct()

                                val finalized =
                                    draft.copy(
                                        port = portText.toIntOrNull() ?: draft.protocol.defaultPort,
                                        mtu = mtuText.toIntOrNull() ?: Profile.DEFAULT_MTU,
                                        mru = mruText.toIntOrNull() ?: Profile.DEFAULT_MRU,
                                        splitRoutes = parsedRoutes,
                                        customDnsServers = parsedDns,
                                        tags = parsedTags,
                                    )
                                val errors = onSave(finalized)
                                if (errors.isEmpty()) {
                                    onDismiss()
                                } else {
                                    validationErrors = errors
                                }
                            },
                        ) {
                            Text("Save")
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (validationErrors.isNotEmpty()) {
                    Card(
                        colors =
                            CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                            ),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            validationErrors.forEach { err ->
                                Text(
                                    text = "• $err",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }
                }

                if (!isEditing) {
                    Text(
                        text = "Quick Vendor Presets",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VendorPreset.entries.forEach { preset ->
                            AssistChip(
                                onClick = {
                                    val seeded = preset.createDraftProfile()
                                    draft = seeded
                                    portText = seeded.port.toString()
                                    mtuText = seeded.mtu.toString()
                                    mruText = seeded.mru.toString()
                                    splitRoutesText = seeded.splitRoutes.joinToString("\n")
                                    tagsText = seeded.tags.joinToString(", ")
                                },
                                label = { Text(preset.displayName) },
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { draft = draft.copy(name = it) },
                    label = { Text("Profile Name") },
                    placeholder = { Text("e.g. Office MikroTik") },
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("profile_name_input"),
                )

                Text(
                    text = "Protocol",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VpnProtocol.entries.forEach { protocol ->
                        FilterChip(
                            selected = draft.protocol == protocol,
                            onClick = {
                                draft = draft.copy(protocol = protocol, port = protocol.defaultPort)
                                portText = protocol.defaultPort.toString()
                            },
                            label = { Text(protocol.displayName) },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = draft.serverHost,
                        onValueChange = { draft = draft.copy(serverHost = it) },
                        label = { Text("Server Host / IP") },
                        placeholder = { Text("vpn.example.com") },
                        singleLine = true,
                        modifier =
                            Modifier
                                .weight(2f)
                                .testTag("profile_host_input"),
                    )
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter(Char::isDigit) },
                        label = { Text("Port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }

                OutlinedTextField(
                    value = draft.username,
                    onValueChange = { draft = draft.copy(username = it) },
                    label = { Text("Username") },
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("profile_username_input"),
                )

                OutlinedTextField(
                    value = draft.password,
                    onValueChange = { draft = draft.copy(password = it) },
                    label = { Text("Password (encrypted locally)") },
                    singleLine = true,
                    visualTransformation =
                        if (showPassword) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            val visibilityIcon =
                                if (showPassword) {
                                    Icons.Default.VisibilityOff
                                } else {
                                    Icons.Default.Visibility
                                }
                            Icon(
                                imageVector = visibilityIcon,
                                contentDescription = "Toggle password visibility",
                            )
                        }
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("profile_password_input"),
                )

                if (draft.protocol == VpnProtocol.L2TP_IPSEC) {
                    OutlinedTextField(
                        value = draft.ipsecPsk,
                        onValueChange = { draft = draft.copy(ipsecPsk = it) },
                        label = { Text("IPsec Pre-Shared Key (PSK)") },
                        singleLine = true,
                        visualTransformation =
                            if (showPsk) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                        trailingIcon = {
                            IconButton(onClick = { showPsk = !showPsk }) {
                                val pskIcon =
                                    if (showPsk) {
                                        Icons.Default.VisibilityOff
                                    } else {
                                        Icons.Default.Visibility
                                    }
                                Icon(
                                    imageVector = pskIcon,
                                    contentDescription = "Toggle PSK visibility",
                                )
                            }
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("profile_psk_input"),
                    )
                }

                if (draft.protocol == VpnProtocol.SSTP) {
                    Text(
                        text = "SSTP TLS Certificate Mode",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SstpCertMode.entries.forEach { mode ->
                            FilterChip(
                                selected = draft.sstpCertMode == mode,
                                onClick = { draft = draft.copy(sstpCertMode = mode) },
                                label = { Text(mode.displayName) },
                            )
                        }
                    }
                    if (draft.sstpCertMode == SstpCertMode.ALLOW_SELF_SIGNED) {
                        Text(
                            text =
                                "Warning: Disabling TLS verification trusts self-signed certificates. " +
                                    "Use only for trusted lab/MikroTik endpoints.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (draft.sstpCertMode == SstpCertMode.CUSTOM_CA) {
                        OutlinedTextField(
                            value = draft.sstpCustomCaPem,
                            onValueChange = { draft = draft.copy(sstpCustomCaPem = it) },
                            label = { Text("Custom CA Certificate (PEM)") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                OutlinedTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it },
                    label = { Text("Profile Tags (comma-separated)") },
                    placeholder = { Text("Office, MikroTik, Home") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                HorizontalDivider()

                Text(
                    text = "Routing Mode",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RoutingMode.entries.forEach { mode ->
                        FilterChip(
                            selected = draft.routingMode == mode,
                            onClick = { draft = draft.copy(routingMode = mode) },
                            label = { Text(mode.displayName) },
                        )
                    }
                }

                if (draft.routingMode == RoutingMode.FULL_TUNNEL) {
                    ToggleRow(
                        title = "Bypass Local LAN",
                        subtitle = "Keep 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16 direct",
                        checked = draft.bypassLocalLan,
                        onCheckedChange = { draft = draft.copy(bypassLocalLan = it) },
                    )
                    ToggleRow(
                        title = "Kill Switch (Fail-Closed)",
                        subtitle = "Block non-tunnel traffic via iptables if ppp0 drops unexpectedly",
                        checked = draft.killSwitchEnabled,
                        onCheckedChange = { draft = draft.copy(killSwitchEnabled = it) },
                    )
                } else {
                    OutlinedTextField(
                        value = splitRoutesText,
                        onValueChange = { splitRoutesText = it },
                        label = { Text("Split Routes (CIDR per line)") },
                        placeholder = { Text("192.168.88.0/24\n10.20.0.0/16") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                ToggleRow(
                    title = "Use Server-Pushed DNS",
                    subtitle = "Apply DNS pushed by PPP server (usepeerdns)",
                    checked = draft.useServerDns,
                    onCheckedChange = { draft = draft.copy(useServerDns = it) },
                )

                if (!draft.useServerDns) {
                    OutlinedTextField(
                        value = customDnsText,
                        onValueChange = { customDnsText = it },
                        label = { Text("Custom DNS (IPv4, comma-separated)") },
                        placeholder = { Text("1.1.1.1, 8.8.8.8") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                ToggleRow(
                    title = "Auto-Reconnect",
                    subtitle = "Reconnect with exponential backoff on drops or network handovers",
                    checked = draft.autoReconnect,
                    onCheckedChange = { draft = draft.copy(autoReconnect = it) },
                )

                OutlinedButton(
                    onClick = { showAdvanced = !showAdvanced },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (showAdvanced) "Hide Advanced Protocol Options" else "Show Advanced Protocol Options")
                    Icon(
                        imageVector = if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                    )
                }

                if (showAdvanced) {
                    Text(
                        text = "Authentication Method",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AuthMethod.entries.forEach { method ->
                            FilterChip(
                                selected = draft.authMethod == method,
                                onClick = { draft = draft.copy(authMethod = method) },
                                label = { Text(method.displayName) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = mtuText,
                            onValueChange = { mtuText = it.filter(Char::isDigit) },
                            label = { Text("MTU") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = mruText,
                            onValueChange = { mruText = it.filter(Char::isDigit) },
                            label = { Text("MRU") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (draft.protocol == VpnProtocol.L2TP_IPSEC) {
                        OutlinedTextField(
                            value = draft.ipsecIdentifier,
                            onValueChange = { draft = draft.copy(ipsecIdentifier = it) },
                            label = { Text("IPsec Local Identifier (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draft.ipsecProposal,
                            onValueChange = { draft = draft.copy(ipsecProposal = it) },
                            label = { Text("IKEv1 / ESP Proposals") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (draft.protocol == VpnProtocol.PPTP) {
                        ToggleRow(
                            title = "Require MPPE-128",
                            subtitle = "Enforce 128-bit Microsoft Point-to-Point Encryption",
                            checked = draft.pptpRequireMppe128,
                            onCheckedChange = { draft = draft.copy(pptpRequireMppe128 = it) },
                        )
                        ToggleRow(
                            title = "MPPE Stateless",
                            subtitle = "Enable stateless MPPE (improves MikroTik RouterOS compatibility)",
                            checked = draft.pptpMppeStateless,
                            onCheckedChange = { draft = draft.copy(pptpMppeStateless = it) },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = {
                        val parsedRoutes =
                            splitRoutesText
                                .split("\n", ",")
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                        val parsedDns =
                            customDnsText
                                .split(",", " ", "\n")
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                        val parsedTags =
                            tagsText
                                .split(",")
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                                .distinct()
                        val finalized =
                            draft.copy(
                                port = portText.toIntOrNull() ?: draft.protocol.defaultPort,
                                mtu = mtuText.toIntOrNull() ?: Profile.DEFAULT_MTU,
                                mru = mruText.toIntOrNull() ?: Profile.DEFAULT_MRU,
                                splitRoutes = parsedRoutes,
                                customDnsServers = parsedDns,
                                tags = parsedTags,
                            )
                        val errors = onSave(finalized)
                        if (errors.isEmpty()) onDismiss() else validationErrors = errors
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (isEditing) "Update Profile" else "Create Profile")
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
