package com.tunnelgum.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class VpnProtocol(
    val displayName: String,
    val shortLabel: String,
    val defaultPort: Int,
    val requiredBinaries: List<String>,
    val supportsNonRoot: Boolean = true,
) {
    L2TP(
        displayName = "L2TP (Plain)",
        shortLabel = "L2TP",
        defaultPort = 1701,
        requiredBinaries = listOf("pppd", "xl2tpd"),
        supportsNonRoot = true,
    ),
    L2TP_IPSEC(
        displayName = "L2TP/IPsec PSK",
        shortLabel = "L2TP/IPsec",
        defaultPort = 1701,
        requiredBinaries = listOf("pppd", "xl2tpd", "charon", "swanctl"),
        supportsNonRoot = true,
    ),
    SSTP(
        displayName = "SSTP",
        shortLabel = "SSTP",
        defaultPort = 443,
        requiredBinaries = listOf("pppd", "sstpc"),
        supportsNonRoot = true,
    ),
    PPTP(
        displayName = "PPTP",
        shortLabel = "PPTP",
        defaultPort = 1723,
        requiredBinaries = listOf("pppd", "pptp"),
        supportsNonRoot = false,
    ),
}

@Serializable
enum class EngineMode(
    val displayName: String,
    val shortLabel: String,
) {
    AUTO("Auto", "Auto"),
    ROOT("Root", "Root Kernel"),
    NON_ROOT("Non-Root", "VpnService"),
}

@Serializable
enum class AuthMethod(val displayName: String) {
    AUTO("Auto"),
    MSCHAPV2("MS-CHAPv2"),
    CHAP("CHAP"),
    PAP("PAP"),
}

@Serializable
enum class RoutingMode(val displayName: String) {
    FULL_TUNNEL("Full Tunnel"),
    SPLIT_TUNNEL("Split Tunnel"),
}

@Serializable
enum class SstpCertMode(val displayName: String) {
    SYSTEM_CA("System CA"),
    CUSTOM_CA("Custom CA (.pem)"),
    ALLOW_SELF_SIGNED("Allow Self-Signed"),
}

@Serializable
enum class ThemeMode(val displayName: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}
