package com.tunnelgum.app.domain.model

import java.util.UUID

data class Profile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val protocol: VpnProtocol,
    val serverHost: String,
    val port: Int? = null,
    val username: String,
    val password: String = "",
    val ipsecPsk: String = "",
    val ipsecIdentifier: String = "",
    val ipsecProposal: String = DEFAULT_IPSEC_PROPOSAL,
    val authMethod: AuthMethod = AuthMethod.AUTO,
    val mtu: Int = DEFAULT_MTU,
    val mru: Int = DEFAULT_MRU,
    val lcpEchoIntervalSec: Int = DEFAULT_LCP_INTERVAL_SEC,
    val lcpEchoFailureCount: Int = DEFAULT_LCP_FAILURE_COUNT,
    val sstpCertMode: SstpCertMode = SstpCertMode.SYSTEM_CA,
    val sstpCustomCaPem: String = "",
    val pptpRequireMppe128: Boolean = true,
    val pptpMppeStateless: Boolean = false,
    val routingMode: RoutingMode = RoutingMode.FULL_TUNNEL,
    val bypassLocalLan: Boolean = true,
    val splitRoutes: List<String> = emptyList(),
    val useServerDns: Boolean = true,
    val customDnsServers: List<String> = emptyList(),
    val killSwitchEnabled: Boolean = false,
    val autoReconnect: Boolean = true,
    val tags: List<String> = emptyList(),
    val isPinned: Boolean = false,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
) {
    val effectivePort: Int get() = port ?: protocol.defaultPort

    val endpointDisplay: String
        get() = port?.let { "$serverHost:$it" } ?: serverHost

    companion object {
        const val DEFAULT_MTU = 1400
        const val DEFAULT_MRU = 1400
        const val DEFAULT_LCP_INTERVAL_SEC = 15
        const val DEFAULT_LCP_FAILURE_COUNT = 4
        const val DEFAULT_IPSEC_PROPOSAL =
            "aes256-sha256-modp2048,aes256-sha1-modp2048," +
                "aes256-sha256-modp1024,aes256-sha1-modp1024," +
                "aes128-sha1-modp1024,3des-sha1-modp1024"
        const val DEFAULT_ESP_PROPOSAL =
            "aes256-sha256,aes256-sha1,aes128-sha1,3des-sha1," +
                "aes256-sha256-modp1024,aes256-sha1-modp1024"
    }
}

enum class VendorPreset(
    val displayName: String,
    val description: String,
    val protocol: VpnProtocol,
    val defaultTag: String,
) {
    MIKROTIK_L2TP_IPSEC(
        displayName = "MikroTik L2TP/IPsec",
        description = "RouterOS-compatible IKEv1 PSK proposals, MS-CHAPv2, MTU 1400",
        protocol = VpnProtocol.L2TP_IPSEC,
        defaultTag = "MikroTik",
    ),
    MIKROTIK_SSTP(
        displayName = "MikroTik SSTP (Self-Signed)",
        description = "Port 443 with self-signed TLS allowance for RouterOS lab/office boxes",
        protocol = VpnProtocol.SSTP,
        defaultTag = "MikroTik",
    ),
    WINDOWS_SERVER(
        displayName = "Windows Server L2TP/IPsec",
        description = "Standard Windows RRAS L2TP/IPsec PSK with MS-CHAPv2",
        protocol = VpnProtocol.L2TP_IPSEC,
        defaultTag = "Office",
    ),
    GENERIC_PPTP(
        displayName = "Generic PPTP (MPPE-128)",
        description = "Legacy PPTP over TCP 1723 with mandatory 128-bit MPPE encryption",
        protocol = VpnProtocol.PPTP,
        defaultTag = "Home",
    ),
    ;

    fun createDraftProfile(): Profile =
        when (this) {
            MIKROTIK_L2TP_IPSEC ->
                Profile(
                    name = "MikroTik Office",
                    protocol = VpnProtocol.L2TP_IPSEC,
                    serverHost = "",
                    username = "",
                    authMethod = AuthMethod.MSCHAPV2,
                    mtu = 1400,
                    mru = 1400,
                    ipsecProposal = Profile.DEFAULT_IPSEC_PROPOSAL,
                    routingMode = RoutingMode.SPLIT_TUNNEL,
                    splitRoutes = listOf("192.168.88.0/24"),
                    tags = listOf("MikroTik", "Office"),
                )
            MIKROTIK_SSTP ->
                Profile(
                    name = "MikroTik SSTP",
                    protocol = VpnProtocol.SSTP,
                    serverHost = "",
                    username = "",
                    authMethod = AuthMethod.MSCHAPV2,
                    sstpCertMode = SstpCertMode.ALLOW_SELF_SIGNED,
                    mtu = 1400,
                    mru = 1400,
                    tags = listOf("MikroTik"),
                )
            WINDOWS_SERVER ->
                Profile(
                    name = "Office Gateway",
                    protocol = VpnProtocol.L2TP_IPSEC,
                    serverHost = "",
                    username = "",
                    authMethod = AuthMethod.MSCHAPV2,
                    mtu = 1400,
                    mru = 1400,
                    tags = listOf("Office"),
                )
            GENERIC_PPTP ->
                Profile(
                    name = "Home PPTP",
                    protocol = VpnProtocol.PPTP,
                    serverHost = "",
                    username = "",
                    authMethod = AuthMethod.MSCHAPV2,
                    pptpRequireMppe128 = true,
                    pptpMppeStateless = true,
                    mtu = 1400,
                    mru = 1400,
                    tags = listOf("Home"),
                )
        }
}
