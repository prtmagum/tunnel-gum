package com.tunnelgum.app.engine.tunnel

import com.tunnelgum.app.data.local.ProfileRepository
import com.tunnelgum.app.data.local.SettingsStore
import com.tunnelgum.app.domain.model.EngineMode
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
import com.tunnelgum.app.engine.userspace.UserspaceLogger
import com.tunnelgum.app.engine.userspace.UserspaceTunnelRunner
import com.tunnelgum.app.engine.userspace.VpnServiceBridge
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
    private val vpnServiceBridge: VpnServiceBridge? = null,
) {
    private val cleanupMutex = Mutex()
    private val logBuffer = TunnelLogBuffer()

    private val _tunnelState = MutableStateFlow<TunnelState>(TunnelState.Disconnected)
    val tunnelState: StateFlow<TunnelState> = _tunnelState.asStateFlow()

    val logs: StateFlow<List<LogEntry>> = logBuffer.logs

    @Volatile
    private var activeProfile: Profile? = null

    @Volatile
    private var userInitiatedDisconnect = false

    @Volatile
    private var activeUserspaceRunner: UserspaceTunnelRunner? = null

    private var activeRecordId: Long? = null
    private var lifecycleJob: Job? = null
    private var monitorJob: Job? = null
    private val daemonJobs = mutableListOf<Job>()

    suspend fun cleanupOrphansOnStartup() {
        if (settingsStore.settings.value.engineMode == EngineMode.NON_ROOT) return
        if (!rootShell.isRootGranted()) return
        val cmds =
            RoutingCommandBuilder.buildFullCleanupCommands(
                runtimeDir = runtimeDir,
                includeKillSwitchTeardown = true,
            )
        cmds.forEach { rootShell.exec(it) }
        logBuffer.append(LogSource.SYSTEM, LogLevel.INFO, "Startup orphan cleanup completed cleanly.")
    }

    suspend fun willUseNonRootEngine(profile: Profile): Boolean {
        val settings = settingsStore.settings.value
        val resolved =
            determineEffectiveEngine(
                preferred = settings.engineMode,
                customBinaryDir = settings.customBinaryDir,
                profile = profile,
                rootShell = rootShell,
                binaryResolver = binaryResolver,
            )
        return resolved == EngineMode.NON_ROOT
    }

    fun connect(profile: Profile) {
        userInitiatedDisconnect = false
        cancelAllJobs()
        lifecycleJob =
            scope.launch {
                runConnectLifecycle(profile)
            }
    }

    fun disconnect(reason: String = "Disconnected by user") {
        userInitiatedDisconnect = true
        val currentName = activeProfile?.name ?: "Tunnel"
        cancelAllJobs()
        _tunnelState.value = TunnelState.Disconnecting(currentName)
        scope.launch {
            cleanupMutex.withLock {
                teardownTunnelResources(keepKillSwitch = false)
                finalizeActiveRecord(reason)
                activeProfile = null
                _tunnelState.value = TunnelState.Disconnected
                onForegroundServiceToggle(false)
                logBuffer.append(LogSource.SYSTEM, LogLevel.INFO, reason)
            }
        }
    }

    fun emergencyNetworkReset() {
        userInitiatedDisconnect = true
        cancelAllJobs()
        scope.launch {
            cleanupMutex.withLock {
                logBuffer.append(LogSource.ROUTING, LogLevel.WARN, "Executing Emergency Network Reset...")
                teardownTunnelResources(keepKillSwitch = false)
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
            triggerReconnect(profile, reason = "Network handover")
        }
    }

    fun clearLogs() = logBuffer.clear()

    fun currentSecretsForRedaction(): Set<String> = logBuffer.knownSecrets

    private suspend fun runConnectLifecycle(
        profile: Profile,
        initialAttempt: Int = 0,
    ) {
        var attempt = initialAttempt
        while (!userInitiatedDisconnect) {
            val outcome = attemptSingleConnect(profile)
            if (outcome !is ConnectOutcome.RetryableFailure) return

            val holdKillSwitch = profile.routingMode == RoutingMode.FULL_TUNNEL && profile.killSwitchEnabled
            teardownTunnelResources(keepKillSwitch = holdKillSwitch)
            finalizeActiveRecord(outcome.reason)

            if (!profile.autoReconnect || userInitiatedDisconnect) {
                _tunnelState.value =
                    TunnelState.Error(
                        profileId = profile.id,
                        profileName = profile.name,
                        message = outcome.reason,
                        killSwitchHolding = holdKillSwitch,
                    )
                if (!holdKillSwitch) {
                    onForegroundServiceToggle(false)
                }
                return
            }

            attempt += 1
            val backoffSec = (3 * (1 shl (attempt - 1).coerceAtMost(3))).coerceAtMost(30)
            _tunnelState.value =
                TunnelState.Reconnecting(
                    profileId = profile.id,
                    profileName = profile.name,
                    protocol = profile.protocol,
                    attempt = attempt,
                    nextRetrySec = backoffSec,
                    killSwitchHolding = holdKillSwitch,
                    reason = outcome.reason,
                )
            logBuffer.append(
                LogSource.SYSTEM,
                LogLevel.WARN,
                "Reconnecting ${profile.name} in ${backoffSec}s (attempt #$attempt): ${outcome.reason}",
            )
            delay(backoffSec * 1_000L)
        }
    }

    private suspend fun attemptSingleConnect(profile: Profile): ConnectOutcome {
        if (activeProfile != null && _tunnelState.value !is TunnelState.Disconnected) {
            teardownTunnelResources(keepKillSwitch = false)
            finalizeActiveRecord("Switched to ${profile.name}")
        }

        activeProfile = profile
        logBuffer.setSecrets(setOf(profile.password, profile.ipsecPsk))
        settingsStore.update { it.copy(lastUsedProfileId = profile.id) }

        if (willUseNonRootEngine(profile)) {
            return connectNonRoot(profile)
        }

        _tunnelState.value =
            TunnelState.Connecting(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol,
                stage = "Checking root and binaries",
            )

        if (!rootShell.isRootGranted()) {
            failConnection(
                profile,
                "Root access denied. Grant superuser in KernelSU/BakaSU or switch Engine Mode to Non-Root in Settings.",
            )
            return ConnectOutcome.FatalError
        }

        val customDir = settingsStore.settings.value.customBinaryDir
        val (resolvedBinaries, missingBinaries) = resolveProfileBinaries(binaryResolver, profile, customDir)
        if (missingBinaries.isNotEmpty()) {
            failConnection(
                profile,
                "Missing native binaries: ${missingBinaries.joinToString(
                    ", ",
                )}. Open Preflight for build instructions.",
            )
            return ConnectOutcome.FatalError
        }

        // Start Foreground Service only after root and native binaries are verified.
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

        _tunnelState.value =
            TunnelState.Connecting(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol,
                stage = "Establishing ${profile.protocol.shortLabel} handshake",
            )

        launchDaemons(profile, plan.launchSteps)

        val ifaceInfo =
            awaitPppInterface()
                ?: return ConnectOutcome.RetryableFailure("Timed out waiting for ppp0 interface")

        val resolvedDns = resolveEffectiveDns(rootShell, runtimeDir, profile)
        _tunnelState.value =
            TunnelState.Connecting(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol,
                stage = "Applying policy routing & DNS",
            )

        applyRoutingPlan(rootShell, logBuffer, profile, ifaceInfo.interfaceName, serverEndpointIp, resolvedDns)

        activeRecordId = profileRepository.startConnectionRecord(profile)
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
                connectedAtEpochMs = System.currentTimeMillis(),
                activeEngine = EngineMode.ROOT,
            )
        logBuffer.append(
            LogSource.SYSTEM,
            LogLevel.INFO,
            "Tunnel connected on ${ifaceInfo.interfaceName} (${ifaceInfo.localIp} -> ${ifaceInfo.peerIp})",
        )
        startTrafficLoop(
            pollCounters = {
                val res = rootShell.exec("cat /proc/net/dev")
                TrafficStatsParser.parseProcNetDev(res.stdout, ifaceInfo.interfaceName)?.let {
                    it.rxBytes to it.txBytes
                }
            },
            onInterfaceLost = {
                logBuffer.append(LogSource.PPPD, LogLevel.ERROR, "${ifaceInfo.interfaceName} disappeared.")
                triggerReconnect(profile, reason = "${ifaceInfo.interfaceName} dropped")
            },
        )
        return ConnectOutcome.Connected
    }

    private suspend fun connectNonRoot(profile: Profile): ConnectOutcome {
        if (!profile.protocol.supportsNonRoot) {
            failConnection(
                profile,
                "${profile.protocol.displayName} requires Root Engine because Android blocks raw GRE " +
                    "without root. Switch Engine Mode to Root in Settings.",
            )
            return ConnectOutcome.FatalError
        }
        val bridge = vpnServiceBridge
        if (bridge == null) {
            failConnection(profile, "Non-Root VpnService bridge is unavailable in this environment.")
            return ConnectOutcome.FatalError
        }

        _tunnelState.value =
            TunnelState.Connecting(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol,
                stage = "Starting Non-Root VpnService",
            )
        logBuffer.append(
            LogSource.SYSTEM,
            LogLevel.INFO,
            "Starting ${profile.protocol.displayName} tunnel to ${profile.serverHost} via Non-Root VpnService",
        )
        val host = bridge.acquireHost()
        if (host == null) {
            failConnection(profile, "Could not start Android VpnService. Approve VPN permission and retry.")
            return ConnectOutcome.FatalError
        }

        val runner =
            UserspaceTunnelRunner(
                host = host,
                logger =
                    object : UserspaceLogger {
                        override fun log(
                            source: LogSource,
                            level: LogLevel,
                            message: String,
                        ) {
                            logBuffer.append(source, level, message)
                        }
                    },
            )
        activeUserspaceRunner = runner

        val endReason =
            runner.runSession(
                profile = profile,
                onStage = { stage ->
                    if (!userInitiatedDisconnect) {
                        _tunnelState.value =
                            TunnelState.Connecting(
                                profileId = profile.id,
                                profileName = profile.name,
                                protocol = profile.protocol,
                                stage = stage,
                            )
                    }
                },
                onConnected = { config, effectiveDns ->
                    scope.launch {
                        activeRecordId = profileRepository.startConnectionRecord(profile)
                    }
                    _tunnelState.value =
                        TunnelState.Connected(
                            profileId = profile.id,
                            profileName = profile.name,
                            protocol = profile.protocol,
                            interfaceName = "tun0",
                            assignedIp = config.localIp,
                            gatewayIp = config.peerIp,
                            activeDns = effectiveDns,
                            routingMode = profile.routingMode,
                            killSwitchActive = false,
                            connectedAtEpochMs = System.currentTimeMillis(),
                            activeEngine = EngineMode.NON_ROOT,
                        )
                    logBuffer.append(
                        LogSource.SYSTEM,
                        LogLevel.INFO,
                        "Non-Root tunnel connected on tun0 (${config.localIp} -> ${config.peerIp})",
                    )
                    startTrafficLoop(
                        pollCounters = {
                            val c = runner.currentCounters()
                            c.rxBytes to c.txBytes
                        },
                        onInterfaceLost = {},
                    )
                },
            )

        monitorJob?.cancel()
        activeUserspaceRunner = null
        bridge.stopService()
        return if (userInitiatedDisconnect) {
            ConnectOutcome.FatalError
        } else {
            ConnectOutcome.RetryableFailure(endReason)
        }
    }

    private fun startTrafficLoop(
        pollCounters: suspend () -> Pair<Long, Long>?,
        onInterfaceLost: () -> Unit,
    ) {
        monitorJob?.cancel()
        monitorJob =
            scope.launch(Dispatchers.IO) {
                var previousRx = 0L
                var previousTx = 0L
                var initialized = false
                val rxHistory = ArrayDeque<Long>(SPARKLINE_CAPACITY)
                val txHistory = ArrayDeque<Long>(SPARKLINE_CAPACITY)

                while (isActive && !userInitiatedDisconnect) {
                    delay(TRAFFIC_POLL_MS)
                    val counters = pollCounters()
                    if (counters == null) {
                        if (!userInitiatedDisconnect) onInterfaceLost()
                        break
                    }
                    val (rxBytes, txBytes) = counters
                    val rxRate = if (initialized) (rxBytes - previousRx).coerceAtLeast(0L) else 0L
                    val txRate = if (initialized) (txBytes - previousTx).coerceAtLeast(0L) else 0L
                    previousRx = rxBytes
                    previousTx = txBytes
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
                                        rxBytes = rxBytes,
                                        txBytes = txBytes,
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

    private suspend fun launchDaemons(
        profile: Profile,
        steps: List<com.tunnelgum.app.engine.config.DaemonLaunchStep>,
    ) {
        for (step in steps) {
            if (userInitiatedDisconnect) return
            val source = mapLogSource(step.name)
            if (step.pidFile.isNotEmpty()) {
                val cmdWithPid = "${step.command} & echo \$! > ${shellQuote(step.pidFile)}; wait"
                val job =
                    scope.launch(Dispatchers.IO) {
                        val code =
                            rootShell.execStreaming(
                                command = cmdWithPid,
                                onStdout = { line -> logBuffer.append(source, LogLevel.INFO, line) },
                                onStderr = { line -> logBuffer.append(source, LogLevel.WARN, line) },
                            )
                        if (!userInitiatedDisconnect && _tunnelState.value is TunnelState.Connected) {
                            logBuffer.append(source, LogLevel.ERROR, "${step.name} exited unexpectedly (code $code)")
                            triggerReconnect(profile, reason = "${step.name} exited ($code)")
                        }
                    }
                daemonJobs += job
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

    private fun triggerReconnect(
        profile: Profile,
        reason: String,
    ) {
        if (userInitiatedDisconnect) return
        cancelAllJobs()
        lifecycleJob =
            scope.launch {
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
                    if (!holdKillSwitch) onForegroundServiceToggle(false)
                    return@launch
                }
                _tunnelState.value =
                    TunnelState.Reconnecting(
                        profileId = profile.id,
                        profileName = profile.name,
                        protocol = profile.protocol,
                        attempt = 1,
                        nextRetrySec = 3,
                        killSwitchHolding = holdKillSwitch,
                        reason = reason,
                    )
                delay(3_000L)
                if (!userInitiatedDisconnect) {
                    runConnectLifecycle(profile, initialAttempt = 1)
                }
            }
    }

    private suspend fun teardownTunnelResources(keepKillSwitch: Boolean) {
        activeUserspaceRunner?.stop()
        activeUserspaceRunner = null
        vpnServiceBridge?.stopService()
        if (settingsStore.settings.value.engineMode == EngineMode.NON_ROOT) return
        if (!rootShell.isRootGranted()) return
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

    private fun cancelAllJobs() {
        activeUserspaceRunner?.stop()
        lifecycleJob?.cancel()
        lifecycleJob = null
        monitorJob?.cancel()
        monitorJob = null
        daemonJobs.forEach { it.cancel() }
        daemonJobs.clear()
    }

    private sealed interface ConnectOutcome {
        data object Connected : ConnectOutcome

        data object FatalError : ConnectOutcome

        data class RetryableFailure(val reason: String) : ConnectOutcome
    }

    companion object {
        private const val PPP_POLL_ATTEMPTS = 24
        private const val PPP_POLL_INTERVAL_MS = 500L
        private const val TRAFFIC_POLL_MS = 1_000L
        private const val SPARKLINE_CAPACITY = 30
    }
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
        runCatching { android.util.Log.d("TunnelGum", "[${source.label}] $sanitized") }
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

private suspend fun applyRoutingPlan(
    rootShell: RootShell,
    logBuffer: TunnelLogBuffer,
    profile: Profile,
    interfaceName: String,
    serverEndpointIp: String,
    resolvedDns: List<String>,
) {
    val routingCommands =
        RoutingCommandBuilder.buildApplyRoutingCommands(
            profile = profile,
            interfaceName = interfaceName,
            serverEndpointIp = serverEndpointIp,
            resolvedDnsServers = resolvedDns,
        )
    routingCommands.forEach { cmd ->
        val res = rootShell.exec(cmd)
        if (!res.isSuccess && res.stderr.isNotEmpty()) {
            logBuffer.append(LogSource.ROUTING, LogLevel.WARN, res.stderr.joinToString(" "))
        }
    }
}

private suspend fun resolveProfileBinaries(
    binaryResolver: BinaryResolver,
    profile: Profile,
    customDir: String,
): Pair<Map<String, String>, List<String>> {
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
    return map to missing
}

private suspend fun determineEffectiveEngine(
    preferred: EngineMode,
    customBinaryDir: String,
    profile: Profile,
    rootShell: RootShell,
    binaryResolver: BinaryResolver,
): EngineMode =
    when (preferred) {
        EngineMode.ROOT -> EngineMode.ROOT
        EngineMode.NON_ROOT -> EngineMode.NON_ROOT
        EngineMode.AUTO -> {
            if (rootShell.isRootGranted()) {
                val allReady =
                    profile.protocol.requiredBinaries.all { bin ->
                        binaryResolver.resolve(bin, customBinaryDir).isExecutable
                    }
                if (allReady) EngineMode.ROOT else EngineMode.NON_ROOT
            } else {
                EngineMode.NON_ROOT
            }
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
        val mode = if (path.endsWith(".sh")) "700" else "600"
        rootShell.exec("echo '$encoded' | base64 -d > ${shellQuote(path)} && chmod $mode ${shellQuote(path)}")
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
