package com.tunnelgum.app.engine.routing

import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.RoutingMode

object RoutingCommandBuilder {
    const val ROUTING_TABLE_ID = 210
    const val PRIORITY_SERVER_BYPASS = 10500
    const val PRIORITY_LAN_BYPASS = 10510
    const val PRIORITY_TUNNEL_MATCH = 10520
    const val PRIORITY_NETD_HANDOFF = 11000

    const val CHAIN_DNS = "TUNNEL_GUM_DNS"
    const val CHAIN_SNAT = "TUNNEL_GUM_SNAT"
    const val CHAIN_KILLSWITCH = "TUNNEL_GUM_KILLSWITCH"

    private val LOCAL_LAN_CIDRS =
        listOf(
            "10.0.0.0/8",
            "172.16.0.0/12",
            "192.168.0.0/16",
            "169.254.0.0/16",
        )

    fun buildApplyRoutingCommands(
        profile: Profile,
        interfaceName: String,
        serverEndpointIp: String,
        resolvedDnsServers: List<String>,
    ): List<String> {
        val cmds = mutableListOf<String>()

        // Always flush Tunnel Gum's isolated table & rules first for idempotency.
        cmds += buildRuleTeardownCommands()

        // Ensure outer VPN packets to the remote server bypass table 210 and fall through to Android netd rules.
        if (serverEndpointIp.isNotBlank()) {
            cmds += "ip rule add to $serverEndpointIp/32 goto $PRIORITY_NETD_HANDOFF priority $PRIORITY_SERVER_BYPASS"
        }

        when (profile.routingMode) {
            RoutingMode.FULL_TUNNEL -> {
                cmds += "ip route replace default dev $interfaceName table $ROUTING_TABLE_ID"
                if (profile.bypassLocalLan) {
                    LOCAL_LAN_CIDRS.forEach { cidr ->
                        cmds += "ip rule add to $cidr lookup main priority $PRIORITY_LAN_BYPASS"
                    }
                }
                cmds += "ip rule add from all lookup $ROUTING_TABLE_ID priority $PRIORITY_TUNNEL_MATCH"
            }

            RoutingMode.SPLIT_TUNNEL -> {
                profile.splitRoutes.forEach { cidr ->
                    cmds += "ip route replace $cidr dev $interfaceName table $ROUTING_TABLE_ID"
                    cmds += "ip rule add to $cidr lookup $ROUTING_TABLE_ID priority $PRIORITY_TUNNEL_MATCH"
                }
            }
        }

        // Ensure rerouted packets (e.g. OUTPUT DNS DNAT or sockets bound to wlan/rmnet IP)
        // leave the tunnel with the ppp interface's assigned source address.
        cmds += "iptables -t nat -N $CHAIN_SNAT 2>/dev/null || iptables -t nat -F $CHAIN_SNAT"
        cmds += "iptables -t nat -C POSTROUTING -j $CHAIN_SNAT 2>/dev/null || " +
            "iptables -t nat -I POSTROUTING 1 -j $CHAIN_SNAT"
        cmds += "iptables -t nat -A $CHAIN_SNAT -o $interfaceName -j MASQUERADE"

        // DNS DNAT override in isolated nat chain (compatible with kernel 4.14 iptables).
        val primaryDns = resolvedDnsServers.firstOrNull()
        if (!primaryDns.isNullOrBlank()) {
            cmds += "iptables -t nat -N $CHAIN_DNS 2>/dev/null || iptables -t nat -F $CHAIN_DNS"
            cmds += "iptables -t nat -C OUTPUT -j $CHAIN_DNS 2>/dev/null || " +
                "iptables -t nat -I OUTPUT 1 -j $CHAIN_DNS"
            cmds += "iptables -t nat -A $CHAIN_DNS -p udp --dport 53 -j DNAT --to-destination $primaryDns:53"
            cmds += "iptables -t nat -A $CHAIN_DNS -p tcp --dport 53 -j DNAT --to-destination $primaryDns:53"
        }

        if (profile.routingMode == RoutingMode.FULL_TUNNEL && profile.killSwitchEnabled) {
            cmds += buildEnableKillSwitchCommands(interfaceName, serverEndpointIp)
        }

        return cmds
    }

    fun buildEnableKillSwitchCommands(
        interfaceName: String,
        serverEndpointIp: String,
    ): List<String> =
        buildList {
            add("iptables -N $CHAIN_KILLSWITCH 2>/dev/null || iptables -F $CHAIN_KILLSWITCH")
            add("iptables -C OUTPUT -j $CHAIN_KILLSWITCH 2>/dev/null || iptables -I OUTPUT 1 -j $CHAIN_KILLSWITCH")
            add("iptables -A $CHAIN_KILLSWITCH -o lo -j ACCEPT")
            add("iptables -A $CHAIN_KILLSWITCH -o $interfaceName -j ACCEPT")
            add("iptables -A $CHAIN_KILLSWITCH -o ppp+ -j ACCEPT")
            if (serverEndpointIp.isNotBlank()) {
                add("iptables -A $CHAIN_KILLSWITCH -d $serverEndpointIp/32 -j ACCEPT")
            }
            add("iptables -A $CHAIN_KILLSWITCH -j DROP")
        }

    fun buildDisableKillSwitchCommands(): List<String> =
        listOf(
            "iptables -D OUTPUT -j $CHAIN_KILLSWITCH 2>/dev/null || true",
            "iptables -F $CHAIN_KILLSWITCH 2>/dev/null || true",
            "iptables -X $CHAIN_KILLSWITCH 2>/dev/null || true",
        )

    fun buildRuleTeardownCommands(): List<String> =
        listOf(
            "while ip rule del priority $PRIORITY_TUNNEL_MATCH 2>/dev/null; do :; done",
            "while ip rule del priority $PRIORITY_LAN_BYPASS 2>/dev/null; do :; done",
            "while ip rule del priority $PRIORITY_SERVER_BYPASS 2>/dev/null; do :; done",
            "ip route flush table $ROUTING_TABLE_ID 2>/dev/null || true",
            "iptables -t nat -D OUTPUT -j $CHAIN_DNS 2>/dev/null || true",
            "iptables -t nat -F $CHAIN_DNS 2>/dev/null || true",
            "iptables -t nat -X $CHAIN_DNS 2>/dev/null || true",
            "iptables -t nat -D POSTROUTING -j $CHAIN_SNAT 2>/dev/null || true",
            "iptables -t nat -F $CHAIN_SNAT 2>/dev/null || true",
            "iptables -t nat -X $CHAIN_SNAT 2>/dev/null || true",
        )

    fun buildFullCleanupCommands(
        runtimeDir: String,
        includeKillSwitchTeardown: Boolean = true,
    ): List<String> =
        buildList {
            val dir = runtimeDir.trimEnd('/')
            add(
                "for pf in $dir/*.pid; do " +
                    "[ -f \"\$pf\" ] && kill -TERM \$(cat \"\$pf\") 2>/dev/null || true; " +
                    "rm -f \"\$pf\" 2>/dev/null || true; done",
            )
            add("pkill -f '$dir/' 2>/dev/null || true")
            addAll(buildRuleTeardownCommands())
            if (includeKillSwitchTeardown) {
                addAll(buildDisableKillSwitchCommands())
            }
        }
}
