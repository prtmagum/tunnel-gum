package com.tunnelgum.app.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.core.content.FileProvider
import com.tunnelgum.app.data.crypto.ImportResult
import com.tunnelgum.app.domain.model.EngineMode
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.ui.state.TunnelGumUiState
import com.tunnelgum.app.ui.state.TunnelGumViewModel
import kotlinx.coroutines.launch
import java.io.File

private enum class AppTab(
    val label: String,
    val icon: ImageVector,
    val testTag: String,
) {
    DASHBOARD("Dashboard", Icons.Default.Dashboard, "tab_dashboard"),
    PROFILES("Profiles", Icons.Default.VpnKey, "tab_profiles"),
    PREFLIGHT("Preflight", Icons.AutoMirrored.Filled.FactCheck, "tab_preflight"),
    SETTINGS("Settings", Icons.Default.Settings, "tab_settings"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TunnelGumApp(
    uiState: TunnelGumUiState,
    viewModel: TunnelGumViewModel,
) {
    var selectedTabIndex by remember { mutableIntStateOf(0) }
    var showAboutScreen by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    BackHandler(enabled = showAboutScreen) {
        showAboutScreen = false
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pendingImportPayload by remember { mutableStateOf<String?>(null) }
    var importPassphrase by remember { mutableStateOf("") }
    var pendingVpnConsentProfile by remember { mutableStateOf<Profile?>(null) }

    val vpnConsentLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val target = pendingVpnConsentProfile
            pendingVpnConsentProfile = null
            if (result.resultCode == Activity.RESULT_OK && target != null) {
                viewModel.connect(target)
            } else if (target != null) {
                viewModel.showMessage("VPN permission is required for Non-Root mode.")
            }
        }

    fun requestConnect(profile: Profile) {
        scope.launch {
            val useNonRoot = viewModel.requiresVpnConsent(profile)
            if (useNonRoot) {
                val prepareResult = runCatching { VpnService.prepare(context) }
                val prepareIntent = prepareResult.getOrNull()
                android.util.Log.d(
                    "TunnelGum",
                    "VpnService.prepare -> intent=${prepareIntent != null} err=${prepareResult.exceptionOrNull()}",
                )
                if (prepareIntent != null) {
                    pendingVpnConsentProfile = profile
                    vpnConsentLauncher.launch(prepareIntent)
                    return@launch
                }
            }
            viewModel.connect(profile)
        }
    }

    fun updateEngineMode(mode: EngineMode) {
        viewModel.updateSettings(refreshPreflight = true) { it.copy(engineMode = mode) }
        viewModel.showMessage("VPN Engine switched to ${mode.displayName}")
    }

    val openDocumentLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val content =
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            if (content.isNullOrBlank()) {
                viewModel.showMessage("Could not read selected file.")
                return@rememberLauncherForActivityResult
            }
            viewModel.importProfiles(content, passphrase = null) { result ->
                if (result is ImportResult.PassphraseRequired) {
                    pendingImportPayload = content
                    importPassphrase = ""
                }
            }
        }

    LaunchedEffect(uiState.snackbarMessage) {
        val message = uiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.showMessage(null)
    }

    val currentTab = AppTab.entries[selectedTabIndex]

    Scaffold(
        topBar = {
            if (!showAboutScreen) {
                TopAppBar(
                    title = { Text("Tunnel Gum") },
                )
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (!showAboutScreen) {
                NavigationBar {
                    AppTab.entries.forEachIndexed { index, tab ->
                        NavigationBarItem(
                            modifier = Modifier.testTag(tab.testTag),
                            selected = selectedTabIndex == index,
                            onClick = { selectedTabIndex = index },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            if (showAboutScreen) {
                AboutScreen(
                    onBack = { showAboutScreen = false },
                    onShowMessage = viewModel::showMessage,
                )
            } else {
                when (currentTab) {
                    AppTab.DASHBOARD ->
                        DashboardScreen(
                            uiState = uiState,
                            onConnect = ::requestConnect,
                            onDisconnect = viewModel::disconnect,
                            onEngineModeChange = ::updateEngineMode,
                            onOpenProfiles = { selectedTabIndex = AppTab.PROFILES.ordinal },
                            onRunPing = viewModel::runPingProbe,
                            onRunTcpProbe = viewModel::runTcpProbe,
                            onRunRouteInspector = viewModel::runRouteInspector,
                            onClearLogs = viewModel::clearLogs,
                            onClearHistory = viewModel::clearConnectionHistory,
                            onCopiedLogs = { viewModel.showMessage("Logs copied to clipboard") },
                        )

                    AppTab.PROFILES ->
                        ProfilesScreen(
                            profiles = uiState.profiles,
                            tunnelState = uiState.tunnelState,
                            onSaveProfile = viewModel::saveProfile,
                            onDeleteProfile = viewModel::deleteProfile,
                            onDuplicateProfile = viewModel::duplicateProfile,
                            onTogglePin = viewModel::togglePin,
                            onConnect = { profile ->
                                requestConnect(profile)
                                selectedTabIndex = AppTab.DASHBOARD.ordinal
                            },
                            onExportEncrypted = { passphrase ->
                                scope.launch {
                                    val data = viewModel.exportProfiles(passphrase)
                                    shareExportFile(context, "tunnel-gum-backup.tgum", data, "application/octet-stream")
                                }
                            },
                            onExportRedacted = {
                                scope.launch {
                                    val data = viewModel.exportProfiles(passphrase = null)
                                    shareExportFile(context, "tunnel-gum-templates.json", data, "application/json")
                                }
                            },
                            onRequestImport = {
                                openDocumentLauncher.launch(arrayOf("*/*"))
                            },
                        )

                    AppTab.PREFLIGHT ->
                        PreflightScreen(
                            report = uiState.preflightReport,
                            isRunning = uiState.isRunningPreflight,
                            onRerun = viewModel::runPreflightCheck,
                        )

                    AppTab.SETTINGS ->
                        SettingsScreen(
                            settings = uiState.settings,
                            profiles = uiState.profiles,
                            onEngineModeChange = ::updateEngineMode,
                            onThemeModeChange = { mode ->
                                viewModel.updateSettings { it.copy(themeMode = mode) }
                            },
                            onDynamicColorChange = { enabled ->
                                viewModel.updateSettings { it.copy(dynamicColor = enabled) }
                            },
                            onCustomBinaryDirSave = { dir ->
                                viewModel.updateSettings(refreshPreflight = true) {
                                    it.copy(customBinaryDir = dir.trim())
                                }
                                viewModel.showMessage("Saved custom binary path and refreshed Preflight")
                            },
                            onAutoConnectOnBootChange = { enabled, targetId ->
                                viewModel.updateSettings {
                                    it.copy(autoConnectOnBoot = enabled, bootProfileId = targetId)
                                }
                            },
                            onExportDiagnosticBundle = {
                                scope.launch {
                                    val bundle = viewModel.buildDiagnosticBundle()
                                    shareExportFile(context, "tunnel-gum-diagnostics.txt", bundle, "text/plain")
                                }
                            },
                            onEmergencyNetworkReset = viewModel::emergencyNetworkReset,
                            onOpenAbout = { showAboutScreen = true },
                        )
                }
            }
        }
    }

    pendingImportPayload?.let { payload ->
        AlertDialog(
            onDismissRequest = { pendingImportPayload = null },
            title = { Text("Enter .tgum Passphrase") },
            text = {
                OutlinedTextField(
                    value = importPassphrase,
                    onValueChange = { importPassphrase = it },
                    label = { Text("Archive Passphrase") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val phrase = importPassphrase
                        pendingImportPayload = null
                        viewModel.importProfiles(payload, passphrase = phrase) {}
                    },
                ) {
                    Text("Decrypt & Import")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingImportPayload = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

private fun shareExportFile(
    context: Context,
    fileName: String,
    content: String,
    mimeType: String,
) {
    val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
    val outFile = File(exportDir, fileName)
    outFile.writeText(content)
    val uri =
        FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            outFile,
        )
    val intent =
        Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    context.startActivity(Intent.createChooser(intent, "Share $fileName"))
}
