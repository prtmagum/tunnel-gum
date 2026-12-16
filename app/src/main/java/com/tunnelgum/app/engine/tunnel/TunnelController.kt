package com.tunnelgum.app.engine.tunnel

import com.tunnelgum.app.data.local.ProfileRepository
import com.tunnelgum.app.data.local.SettingsStore
import com.tunnelgum.app.domain.model.LogEntry
import com.tunnelgum.app.domain.model.LogLevel
import com.tunnelgum.app.domain.model.LogSource
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.RoutingMode
import com.tunnelgum.app.domain.model.TrafficStats
import com.tunnelgum.app.domain.model.TunnelState
import com.tunnelgum.app.engine.config.ProtocolConfigGenerator
import com.tunnelgum.app.engine.config.SecretRedactor
import com.tunnelgum.app.engine.root.BinaryResolver
import com.tunnelgum.app.engine.root.BinaryResolver.Companion.shellQuote
import com.tunnelgum.app.engine.root.RootShell
import com.tunnelgum.app.engine.routing.RoutingCommandBuilder
import com.tunnelgum.app.engine.routing.TrafficStatsParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong

class TunnelController(
    private val runtimeDir: String,
    private val rootShell: RootShell,
    private val binaryResolver: BinaryResolver,
    private val profileRepository: ProfileRepository,
    private val settingsStore: SettingsStore,
    private val scope: CoroutineScope,
    private val onForegroundServiceToggle: (active: Boolean) -> Unit = {},
) {
    private val mutex = Mutex()
    private val logBuffer = TunnelLogBuffer()

    private val _tunnelState = MutableStateFlow<TunnelState>(TunnelState.Disconnected)
    val tunnelState: StateFlow<TunnelState> = _tunnelState.asStateFlow()

    val logs: StateFlow<List<LogEntry>> = logBuffer.logs

    private var activeProfile: Profile? = null
    private var activeRecordId: Long? = null
    private var monitorJob: Job? = null
    private var daemonJob: Job? = null
    private var reconnectJob: Job? = null
    private var userInitiatedDisconnect = false

    suspend fun cleanupOrphansOnStartup() {
        if (!rootShell.isRootGranted()) return
        val cmds =
            RoutingCommandBuilder.buildFullCleanupCommands(
                runtimeDir = runtimeDir,
                includeKillSwitchTeardown = true,
            )
        cmds.forEach { rootShell.exec(it) }
        logBuffer.append(LogSource.SYSTEM, LogLevel.INFO, "Startup orphan cleanup completed cleanly.")
    }

    fun connect(profile: Profile) {
        scope.launch {
            connectInternal(profile, attempt = 0)
        }
    }

    fun disconnect(reason: String = "Disconnected by user") {
        scope.launch {
            disconnectInternal(reason = reason, keepKillSwitch = false)
        }
    }

    fun emergencyNetworkReset() {
        scope.launch {
            mutex.withLock {
                userInitiatedDisconnect = true
                cancelBackgroundJobs()
                logBuffer.append(LogSource.ROUTING, LogLevel.WARN, "Executing Emergency Network Reset...")
                val cmds =
                    RoutingCommandBuilder.buildFullCleanupCommands(
                        runtimeDir = runtimeDir,
                        includeKillSwitchTeardown = true,
                    )
                cmds.forEach { rootShell.exec(it) }
                finalizeActiveRecord("Emergency Network Reset")
                activeProfile = null
                _tunnelState.value = TunnelState.Disconnected
                onForegroundServiceToggle(false)
                logBuffer.append(
                    LogSource.ROUTING,
                    LogLevel.INFO,
                    "Emergency Network Reset complete. Device routes and DNS restored.",
                )
            }
        }
    }

    fun onUnderlyingNetworkChanged() {
        val profile = activeProfile ?: return
        val state = _tunnelState.value
        if (!profile.autoReconnect || userInitiatedDisconnect) return
        if (state is TunnelState.Connected) {
            logBuffer.append(
                LogSource.SYSTEM,
                LogLevel.WARN,
                "Underlying network changed; triggering seamless reconnect for ${profile.name}.",
            )
            scheduleReconnect(profile, attempt = 1, reason = "Network handover")
        }
    }

    fun clearLogs() = logBuffer.clear()

    fun currentSecretsForRedaction(): Set<String> = logBuffer.knownSecrets

    private suspend fun connectInternal(
        profile: Profile,
        attempt: Int,
    ) = mutex.withLock {
        userInitiatedDisconnect = false
        cancelBackgroundJobs()

        // Single active tunnel rule: cleanly tear down any existing tunnel before starting a new one.
        if (activeProfile != null && _tunnelState.value !is TunnelState.Disconnected) {
            teardownTunnelResources(keepKillSwitch = false)
            finalizeActiveRecord("Switched to ${profile.name}")
        }

        activeProfile = profile
        logBuffer.setSecrets(setOf(profile.password, profile.ipsecPsk))
        settingsStore.update { it.copy(lastUsedProfileId = profile.id) }

        _tunnelState.value =
            TunnelState.Connecting(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol,
                stage = "Checking root and binaries",
            )

        if (!rootShell.isRootGranted()) {
            failConnection(profile, "Root access denied. Grant superuser permission in KernelSU/BakaSU.")
            return@withLock
        }

        val customDir = settingsStore.settings.value.customBinaryDir
        val resolvedBinaries = resolveRequiredBinaries(profile, customDir)
        if (resolvedBinaries == null) {
            return@withLock
        }

        // Only start the Foreground Service after root and native binaries are verified.
        onForegroundServiceToggle(true)

        val serverEndpointIp = resolveHostToIp(profile.serverHost)
        logBuffer.append(
            LogSource.SYSTEM,
            LogLevel.INFO,
            "Starting ${profile.protocol.displayName} tunnel to ${profile.serverHost} ($serverEndpointIp)",
        )

        _tunnelState.value =
            TunnelState.Connecting(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol,
                stage = "Writing daemon configs",
            )

        val plan =
            ProtocolConfigGenerator.generate(
                profile = profile,
                runtimeDir = runtimeDir,
                binaries = resolvedBinaries,
            )

        writeRuntimeFiles(rootShell, runtimeDir, plan.filesToWrite)

        // Start foreground/background daemon steps
        _tunnelState.value =
            TunnelState.Connecting(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol,
                stage = "Establishing ${profile.protocol.shortLabel} handshake",
            )

        launchDaemons(profile, plan.launchSteps)

        val ifaceInfo = awaitPppInterface()
        if (ifaceInfo == null) {
            handleUnexpectedDrop(profile, attempt, "Timed out waiting for ppp0 interface")
            return@withLock
        }

        val resolvedDns = resolveEffectiveDns(rootShell, runtimeDir, profile)
        _tunnelState.value =
            TunnelState.Connecting(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol,
                stage = "Applying policy routing & DNS",
            )

        val routingCommands =
            RoutingCommandBuilder.buildApplyRoutingCommands(
                profile = profile,
                interfaceName = ifaceInfo.interfaceName,
                serverEndpointIp = serverEndpointIp,
                resolvedDnsServers = resolvedDns,
            )
        routingCommands.forEach { cmd ->
            val res = rootShell.exec(cmd)
            if (!res.isSuccess && res.stderr.isNotEmpty()) {
                logBuffer.append(LogSource.ROUTING, LogLevel.WARN, res.stderr.joinToString(" "))
            }
        }

        activeRecordId = profileRepository.startConnectionRecord(profile)
        val connectedAt = System.currentTimeMillis()
        _tunnelState.value =
            TunnelState.Connected(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol,
                interfaceName = ifaceInfo.interfaceName,
                assignedIp = ifaceInfo.localIp,
                gatewayIp = ifaceInfo.peerIp,
                activeDns = resolvedDns,
                routingMode = profile.routingMode,
                killSwitchActive = profile.routingMode == RoutingMode.FULL_TUNNEL && profile.killSwitchEnabled,
                connectedAtEpochMs = connectedAt,
            )
        logBuffer.append(
            LogSource.SYSTEM,
            LogLevel.INFO,
            "Tunnel connected on ${ifaceInfo.interfaceName} (${ifaceInfo.localIp} -> ${ifaceInfo.peerIp})",
        )
        startTrafficMonitor(profile, ifaceInfo.interfaceName)
    }

    private suspend fun resolveRequiredBinaries(
        profile: Profile,
        customDir: String,
    ): Map<String, String>? {
        val map = mutableMapOf<String, String>()
        val missing = mutableListOf<String>()
        for (name in profile.protocol.requiredBinaries) {
            val check = binaryResolver.resolve(name, customDir)
            val path = check.resolvedPath
            if (check.isExecutable && path != null) {
                map[name] = path
            } else {
                missing += name
            }
        }
        if (missing.isNotEmpty()) {
            failConnection(
                profile,
                "Missing native binaries: ${missing.joinToString(", ")}. Open Preflight for build instructions.",
            )
            return null
        }
        return map
    }

    private suspend fun launchDaemons(
        profile: Profile,
        steps: List<com.tunnelgum.app.engine.config.DaemonLaunchStep>,
    ) {
        for (step in steps) {
            val source = mapLogSource(step.name)
            if (step.pidFile.isNotEmpty()) {
                val cmdWithPid = "${step.command} & echo \$! > ${shellQuote(step.pidFile)}; wait"
                daemonJob =
                    scope.launch(Dispatchers.IO) {
                        val code =
                            rootShell.execStreaming(
                                command = cmdWithPid,
                                onStdout = { line -> logBuffer.append(source, LogLevel.INFO, line) },
                                onStderr = { line -> logBuffer.append(source, LogLevel.WARN, line) },
                            )
                        if (!userInitiatedDisconnect && _tunnelState.value is TunnelState.Connected) {
                            logBuffer.append(source, LogLevel.ERROR, "${step.name} exited unexpectedly (code $code)")
                            scheduleReconnect(profile, attempt = 1, reason = "${step.name} exited ($code)")
                        }
                    }
            } else {
                val res = rootShell.exec(step.command)
                res.stdout.forEach { logBuffer.append(source, LogLevel.INFO, it) }
                res.stderr.forEach { logBuffer.append(source, LogLevel.WARN, it) }
            }
            if (step.postStartDelayMs > 0L) {
                delay(step.postStartDelayMs)
            }
        }
    }

    private suspend fun awaitPppInterface(): com.tunnelgum.app.engine.routing.InterfaceAddressInfo? {
        repeat(PPP_POLL_ATTEMPTS) {
            if (userInitiatedDisconnect) return null
            val res = rootShell.exec("ip -4 addr show dev ppp0 2>/dev/null")
            if (res.isSuccess && res.stdout.isNotEmpty()) {
                val parsed = TrafficStatsParser.parseIpAddrOutput(res.stdout, "ppp0")
                if (parsed != null) return parsed
            }
            delay(PPP_POLL_INTERVAL_MS)
        }
        return null
    }

    private fun startTrafficMonitor(
        profile: Profile,
        interfaceName: String,
    ) {
        monitorJob?.cancel()
        monitorJob =
            scope.launch(Dispatchers.IO) {
                var previousRx = 0L
                var previousTx = 0L
                var initialized = false
                val rxHistory = ArrayDeque<Long>(SPARKLINE_CAPACITY)
                val txHistory = ArrayDeque<Long>(SPARKLINE_CAPACITY)

                while (isActive) {
                    delay(TRAFFIC_POLL_MS)
                    val res = rootShell.exec("cat /proc/net/dev")
                    val counters = TrafficStatsParser.parseProcNetDev(res.stdout, interfaceName)
                    if (counters == null) {
                        if (!userInitiatedDisconnect) {
                            logBuffer.append(LogSource.PPPD, LogLevel.ERROR, "$interfaceName disappeared.")
                            scheduleReconnect(profile, attempt = 1, reason = "$interfaceName dropped")
                        }
                        break
                    }
                    val rxRate = if (initialized) (counters.rxBytes - previousRx).coerceAtLeast(0L) else 0L
                    val txRate = if (initialized) (counters.txBytes - previousTx).coerceAtLeast(0L) else 0L
                    previousRx = counters.rxBytes
                    previousTx = counters.txBytes
                    initialized = true

                    if (rxHistory.size >= SPARKLINE_CAPACITY) rxHistory.removeFirst()
                    if (txHistory.size >= SPARKLINE_CAPACITY) txHistory.removeFirst()
                    rxHistory.addLast(rxRate)
                    txHistory.addLast(txRate)

                    val current = _tunnelState.value
                    if (current is TunnelState.Connected) {
                        _tunnelState.value =
                            current.copy(
                                trafficStats =
                                    TrafficStats(
                                        rxBytes = counters.rxBytes,
                                        txBytes = counters.txBytes,
                                        rxBytesPerSec = rxRate,
                                        txBytesPerSec = txRate,
                                        rxHistory = rxHistory.toList(),
                                        txHistory = txHistory.toList(),
                                    ),
                            )
                    }
                }
            }
    }

    private fun scheduleReconnect(
        profile: Profile,
        attempt: Int,
        reason: String,
    ) {
        reconnectJob?.cancel()
        reconnectJob =
            scope.launch {
                handleUnexpectedDrop(profile, attempt, reason)
            }
    }

    private suspend fun handleUnexpectedDrop(
        profile: Profile,
        attempt: Int,
        reason: String,
    ) {
        val holdKillSwitch = profile.routingMode == RoutingMode.FULL_TUNNEL && profile.killSwitchEnabled
        teardownTunnelResources(keepKillSwitch = holdKillSwitch)
        finalizeActiveRecord(reason)

        if (!profile.autoReconnect || userInitiatedDisconnect) {
            _tunnelState.value =
                TunnelState.Error(
                    profileId = profile.id,
                    profileName = profile.name,
                    message = reason,
                    killSwitchHolding = holdKillSwitch,
                )
            if (!holdKillSwitch) {
                onForegroundServiceToggle(false)
            }
            return
        }

        val nextAttempt = attempt.coerceAtLeast(1)
        val backoffSec = (3 * (1 shl (nextAttempt - 1).coerceAtMost(3))).coerceAtMost(30)
        _tunnelState.value =
            TunnelState.Reconnecting(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol,
                attempt = nextAttempt,
                nextRetrySec = backoffSec,
                killSwitchHolding = holdKillSwitch,
                reason = reason,
            )
        logBuffer.append(
            LogSource.SYSTEM,
            LogLevel.WARN,
            "Reconnecting ${profile.name} in ${backoffSec}s (attempt #$nextAttempt): $reason",
        )
        delay(backoffSec * 1_000L)
        if (!userInitiatedDisconnect) {
            connectInternal(profile, attempt = nextAttempt + 1)
        }
    }

    private suspend fun disconnectInternal(
        reason: String,
        keepKillSwitch: Boolean,
    ) = mutex.withLock {
        userInitiatedDisconnect = true
        val currentName = activeProfile?.name ?: "Tunnel"
        _tunnelState.value = TunnelState.Disconnecting(currentName)
        cancelBackgroundJobs()
        teardownTunnelResources(keepKillSwitch = keepKillSwitch)
        finalizeActiveRecord(reason)
        activeProfile = null
        _tunnelState.value = TunnelState.Disconnected
        onForegroundServiceToggle(false)
        logBuffer.append(LogSource.SYSTEM, LogLevel.INFO, reason)
    }

    private suspend fun teardownTunnelResources(keepKillSwitch: Boolean) {
        val cmds =
            RoutingCommandBuilder.buildFullCleanupCommands(
                runtimeDir = runtimeDir,
                includeKillSwitchTeardown = !keepKillSwitch,
            )
        cmds.forEach { rootShell.exec(it) }
    }

    private suspend fun finalizeActiveRecord(exitReason: String) {
        val recordId = activeRecordId ?: return
        val stats = (_tunnelState.value as? TunnelState.Connected)?.trafficStats ?: TrafficStats()
        profileRepository.finishConnectionRecord(
            recordId = recordId,
            rxBytes = stats.rxBytes,
            txBytes = stats.txBytes,
            exitReason = exitReason,
        )
        activeRecordId = null
    }

    private fun failConnection(
        profile: Profile,
        message: String,
    ) {
        logBuffer.append(LogSource.SYSTEM, LogLevel.ERROR, message)
        _tunnelState.value =
            TunnelState.Error(
                profileId = profile.id,
                profileName = profile.name,
                message = message,
            )
        onForegroundServiceToggle(false)
    }

    private fun cancelBackgroundJobs() {
        monitorJob?.cancel()
        monitorJob = null
        daemonJob?.cancel()
        daemonJob = null
        reconnectJob?.cancel()
        reconnectJob = null
    }

    companion object {
        private const val PPP_POLL_ATTEMPTS = 20
        private const val PPP_POLL_INTERVAL_MS = 500L
        private const val TRAFFIC_POLL_MS = 1_000L
        private const val SPARKLINE_CAPACITY = 30
    }
}

private suspend fun writeRuntimeFiles(
    rootShell: RootShell,
    runtimeDir: String,
    files: Map<String, String>,
) {
    val dirQuoted = shellQuote(runtimeDir)
    rootShell.exec("mkdir -p $dirQuoted && chmod 700 $dirQuoted")
    files.forEach { (path, content) ->
        val encoded = java.util.Base64.getEncoder().encodeToString(content.toByteArray(Charsets.UTF_8))
        rootShell.exec("echo '$encoded' | base64 -d > ${shellQuote(path)} && chmod 600 ${shellQuote(path)}")
    }
}

private suspend fun resolveEffectiveDns(
    rootShell: RootShell,
    runtimeDir: String,
    profile: Profile,
): List<String> {
    if (!profile.useServerDns && profile.customDnsServers.isNotEmpty()) {
        return profile.customDnsServers
    }
    val resolv = rootShell.exec("cat /etc/ppp/resolv.conf 2>/dev/null || cat $runtimeDir/resolv.conf 2>/dev/null")
    val parsed = TrafficStatsParser.parseResolvConf(resolv.stdout)
    return parsed.ifEmpty { profile.customDnsServers }
}

private class TunnelLogBuffer {
    private val counter = AtomicLong(1L)
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    var knownSecrets: Set<String> = emptySet()
        private set

    fun setSecrets(secrets: Set<String>) {
        knownSecrets = secrets.filter { it.isNotBlank() }.toSet()
    }

    fun append(
        source: LogSource,
        level: LogLevel,
        rawMessage: String,
    ) {
        val sanitized = SecretRedactor.redact(rawMessage, knownSecrets)
        val entry =
            LogEntry(
                id = counter.getAndIncrement(),
                timestampEpochMs = System.currentTimeMillis(),
                source = source,
                level = level,
                message = sanitized,
            )
        val current = _logs.value
        _logs.value =
            if (current.size >= MAX_LOG_ENTRIES) {
                current.drop(current.size - MAX_LOG_ENTRIES + 1) + entry
            } else {
                current + entry
            }
    }

    fun clear() {
        _logs.value = emptyList()
    }

    companion object {
        private const val MAX_LOG_ENTRIES = 500
    }
}

private fun resolveHostToIp(host: String): String =
    runCatching {
        InetAddress.getByName(host).hostAddress ?: host
    }.getOrDefault(host)

private fun mapLogSource(stepName: String): LogSource =
    when {
        stepName.startsWith("xl2tpd") -> LogSource.XL2TPD
        stepName.startsWith("charon") || stepName.startsWith("swanctl") -> LogSource.CHARON
        stepName.startsWith("sstpc") -> LogSource.SSTPC
        stepName.startsWith("pptp") -> LogSource.PPTP
        stepName.startsWith("pppd") -> LogSource.PPPD
        else -> LogSource.SYSTEM
    }
