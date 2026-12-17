package com.tunnelgum.app.ui.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.tunnelgum.app.data.crypto.ImportResult
import com.tunnelgum.app.di.AppContainer
import com.tunnelgum.app.domain.model.AppSettings
import com.tunnelgum.app.domain.model.ConnectionRecord
import com.tunnelgum.app.domain.model.DiagnosticProbeResult
import com.tunnelgum.app.domain.model.LogEntry
import com.tunnelgum.app.domain.model.PreflightReport
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.TunnelState
import com.tunnelgum.app.domain.validation.ProfileValidator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TunnelGumUiState(
    val profiles: List<Profile> = emptyList(),
    val tunnelState: TunnelState = TunnelState.Disconnected,
    val logs: List<LogEntry> = emptyList(),
    val connectionHistory: List<ConnectionRecord> = emptyList(),
    val preflightReport: PreflightReport? = null,
    val isRunningPreflight: Boolean = false,
    val probeResults: List<DiagnosticProbeResult> = emptyList(),
    val isRunningProbe: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val snackbarMessage: String? = null,
) {
    val preferredProfile: Profile?
        get() =
            profiles.firstOrNull { it.isPinned }
                ?: settings.lastUsedProfileId?.let { id -> profiles.firstOrNull { it.id == id } }
                ?: profiles.firstOrNull()
}

private data class TransientUiState(
    val preflightReport: PreflightReport? = null,
    val isRunningPreflight: Boolean = false,
    val probeResults: List<DiagnosticProbeResult> = emptyList(),
    val isRunningProbe: Boolean = false,
    val snackbarMessage: String? = null,
)

class TunnelGumViewModel(
    private val container: AppContainer,
) : ViewModel() {
    private val transientState = MutableStateFlow(TransientUiState())

    val uiState: StateFlow<TunnelGumUiState> =
        combine(
            container.profileRepository.observeProfiles(),
            container.tunnelController.tunnelState,
            container.tunnelController.logs,
            container.profileRepository.observeConnectionHistory(),
            container.settingsStore.settings,
            transientState,
        ) { values ->
            @Suppress("UNCHECKED_CAST")
            val profiles = values[0] as List<Profile>
            val tunnelState = values[1] as TunnelState

            @Suppress("UNCHECKED_CAST")
            val logs = values[2] as List<LogEntry>

            @Suppress("UNCHECKED_CAST")
            val history = values[3] as List<ConnectionRecord>
            val settings = values[4] as AppSettings
            val transient = values[5] as TransientUiState

            TunnelGumUiState(
                profiles = profiles,
                tunnelState = tunnelState,
                logs = logs,
                connectionHistory = history,
                preflightReport = transient.preflightReport,
                isRunningPreflight = transient.isRunningPreflight,
                probeResults = transient.probeResults,
                isRunningProbe = transient.isRunningProbe,
                settings = settings,
                snackbarMessage = transient.snackbarMessage,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = TunnelGumUiState(),
        )

    init {
        runPreflightCheck()
    }

    fun saveProfile(profile: Profile): List<String> {
        val validation = ProfileValidator.validate(profile)
        if (!validation.isValid) {
            return validation.errors
        }
        viewModelScope.launch {
            container.profileRepository.saveProfile(profile)
            showMessage("Saved profile \"${profile.name}\"")
        }
        return emptyList()
    }

    fun deleteProfile(profile: Profile) {
        viewModelScope.launch {
            container.profileRepository.deleteProfile(profile.id)
            showMessage("Deleted profile \"${profile.name}\"")
        }
    }

    fun duplicateProfile(profile: Profile) {
        viewModelScope.launch {
            val copy = container.profileRepository.duplicateProfile(profile.id)
            if (copy != null) {
                showMessage("Duplicated as \"${copy.name}\"")
            }
        }
    }

    fun togglePin(profile: Profile) {
        viewModelScope.launch {
            container.profileRepository.togglePin(profile.id)
            val action = if (profile.isPinned) "Unpinned" else "Pinned"
            showMessage("$action \"${profile.name}\" for Quick Settings Tile")
        }
    }

    fun connect(profile: Profile) = container.tunnelController.connect(profile)

    suspend fun requiresVpnConsent(profile: Profile): Boolean = container.tunnelController.willUseNonRootEngine(profile)

    fun disconnect() = container.tunnelController.disconnect()

    fun emergencyNetworkReset() {
        container.tunnelController.emergencyNetworkReset()
        showMessage("Emergency Network Reset executed")
    }

    fun clearLogs() = container.tunnelController.clearLogs()

    fun clearConnectionHistory() {
        viewModelScope.launch {
            container.profileRepository.clearConnectionHistory()
            showMessage("Connection history cleared")
        }
    }

    fun runPreflightCheck() {
        viewModelScope.launch {
            transientState.value = transientState.value.copy(isRunningPreflight = true)
            val currentSettings = container.settingsStore.settings.value
            val report =
                container.preflightChecker.runAudit(
                    customBinaryDir = currentSettings.customBinaryDir,
                    engineMode = currentSettings.engineMode,
                )
            transientState.value =
                transientState.value.copy(
                    preflightReport = report,
                    isRunningPreflight = false,
                )
        }
    }

    fun runPingProbe(target: String) =
        launchProbe(viewModelScope, transientState) {
            val iface = (container.tunnelController.tunnelState.value as? TunnelState.Connected)?.interfaceName
            container.diagnosticToolkit.runPing(target, iface)
        }

    fun runTcpProbe(
        host: String,
        port: Int,
    ) = launchProbe(viewModelScope, transientState) {
        container.diagnosticToolkit.runTcpPortProbe(host, port)
    }

    fun runRouteInspector() =
        launchProbe(viewModelScope, transientState) {
            container.diagnosticToolkit.inspectRoutingTable()
        }

    suspend fun exportProfiles(passphrase: String?): String =
        if (passphrase != null) {
            container.profileRepository.exportEncrypted(passphrase)
        } else {
            container.profileRepository.exportRedacted()
        }

    fun importProfiles(
        rawText: String,
        passphrase: String? = null,
        onResult: (ImportResult) -> Unit,
    ) {
        viewModelScope.launch {
            val result = container.profileRepository.importFromText(rawText, passphrase)
            when (result) {
                is ImportResult.Success -> {
                    val note = if (result.redacted) " (redacted—enter credentials)" else ""
                    showMessage("Imported ${result.profiles.size} profile(s)$note")
                }
                is ImportResult.Failure -> showMessage(result.reason)
                ImportResult.PassphraseRequired -> Unit
            }
            onResult(result)
        }
    }

    suspend fun buildDiagnosticBundle(): String =
        container.diagnosticToolkit.buildRedactedDiagnosticBundle(
            tunnelState = container.tunnelController.tunnelState.value,
            preflightReport = transientState.value.preflightReport,
            logs = container.tunnelController.logs.value,
            knownSecrets = container.tunnelController.currentSecretsForRedaction(),
        )

    fun updateSettings(
        refreshPreflight: Boolean = false,
        transform: (AppSettings) -> AppSettings,
    ) {
        container.settingsStore.update(transform)
        if (refreshPreflight) runPreflightCheck()
    }

    fun showMessage(message: String?) {
        transientState.value = transientState.value.copy(snackbarMessage = message)
    }
}

private fun launchProbe(
    scope: kotlinx.coroutines.CoroutineScope,
    transientState: MutableStateFlow<TransientUiState>,
    probeAction: suspend () -> DiagnosticProbeResult,
) {
    scope.launch {
        transientState.value = transientState.value.copy(isRunningProbe = true)
        val result = probeAction()
        val next = (listOf(result) + transientState.value.probeResults).take(15)
        transientState.value =
            transientState.value.copy(
                probeResults = next,
                isRunningProbe = false,
            )
    }
}

class TunnelGumViewModelFactory(
    private val container: AppContainer,
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return TunnelGumViewModel(container) as T
    }
}
