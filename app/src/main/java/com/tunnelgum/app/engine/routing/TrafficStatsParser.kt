package com.tunnelgum.app.engine.routing

data class InterfaceByteCounters(
    val interfaceName: String,
    val rxBytes: Long,
    val txBytes: Long,
)

data class InterfaceAddressInfo(
    val interfaceName: String,
    val localIp: String,
    val peerIp: String,
)

object TrafficStatsParser {
    private val inetPeerRegex = Regex("""inet\s+(\d+\.\d+\.\d+\.\d+)(?:\s+peer\s+(\d+\.\d+\.\d+\.\d+))?""")
    private val nameserverRegex = Regex("""^\s*nameserver\s+(\d+\.\d+\.\d+\.\d+)""")

    fun parseProcNetDev(
        lines: List<String>,
        interfaceName: String,
    ): InterfaceByteCounters? {
        val prefix = "$interfaceName:"
        val line = lines.firstOrNull { it.trim().startsWith(prefix) } ?: return null
        val payload = line.substringAfter(prefix).trim()
        val cols = payload.split(Regex("\\s+"))
        if (cols.size < 9) return null
        val rx = cols[0].toLongOrNull() ?: return null
        val tx = cols[8].toLongOrNull() ?: return null
        return InterfaceByteCounters(
            interfaceName = interfaceName,
            rxBytes = rx,
            txBytes = tx,
        )
    }

    fun parseIpAddrOutput(
        lines: List<String>,
        interfaceName: String,
    ): InterfaceAddressInfo? {
        val joined = lines.joinToString("\n")
        val match = inetPeerRegex.find(joined) ?: return null
        val localIp = match.groupValues[1]
        val peerIp = match.groupValues.getOrNull(2)?.ifBlank { localIp } ?: localIp
        return InterfaceAddressInfo(
            interfaceName = interfaceName,
            localIp = localIp,
            peerIp = peerIp,
        )
    }

    fun parseResolvConf(lines: List<String>): List<String> =
        lines.mapNotNull { line ->
            nameserverRegex.find(line)?.groupValues?.getOrNull(1)
        }.distinct()
}
