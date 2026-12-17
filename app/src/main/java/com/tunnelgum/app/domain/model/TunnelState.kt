package com.tunnelgum.app.domain.model

data class TrafficStats(
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val rxBytesPerSec: Long = 0L,
    val txBytesPerSec: Long = 0L,
    val rxHistory: List<Long> = emptyList(),
    val txHistory: List<Long> = emptyList(),
)

sealed interface TunnelState {
    data object Disconnected : TunnelState

    data class Connecting(
        val profileId: String,
        val profileName: String,
        val protocol: VpnProtocol,
        val stage: String,
    ) : TunnelState

    data class Connected(
        val profileId: String,
        val profileName: String,
        val protocol: VpnProtocol,
        val interfaceName: String,
        val assignedIp: String,
        val gatewayIp: String,
        val activeDns: List<String>,
        val routingMode: RoutingMode,
        val killSwitchActive: Boolean,
        val connectedAtEpochMs: Long,
        val trafficStats: TrafficStats = TrafficStats(),
        val activeEngine: EngineMode = EngineMode.ROOT,
    ) : TunnelState

    data class Reconnecting(
        val profileId: String,
        val profileName: String,
        val protocol: VpnProtocol,
        val attempt: Int,
        val nextRetrySec: Int,
        val killSwitchHolding: Boolean,
        val reason: String,
    ) : TunnelState

    data class Disconnecting(
        val profileName: String,
    ) : TunnelState

    data class Error(
        val profileId: String?,
        val profileName: String?,
        val message: String,
        val killSwitchHolding: Boolean = false,
    ) : TunnelState
}

enum class LogSource(val label: String) {
    SYSTEM("system"),
    PPPD("pppd"),
    XL2TPD("xl2tpd"),
    CHARON("charon"),
    SSTPC("sstpc"),
    PPTP("pptp"),
    ROUTING("routing"),
}

enum class LogLevel(val label: String) {
    DEBUG("DBG"),
    INFO("INF"),
    WARN("WRN"),
    ERROR("ERR"),
}

data class LogEntry(
    val id: Long,
    val timestampEpochMs: Long,
    val source: LogSource,
    val level: LogLevel,
    val message: String,
)

data class ConnectionRecord(
    val id: Long = 0L,
    val profileId: String,
    val profileName: String,
    val protocol: VpnProtocol,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long?,
    val rxBytes: Long,
    val txBytes: Long,
    val exitReason: String,
)
