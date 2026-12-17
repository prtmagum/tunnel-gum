package com.tunnelgum.app

import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.RoutingMode
import com.tunnelgum.app.domain.model.VpnProtocol
import com.tunnelgum.app.engine.routing.RoutingCommandBuilder
import com.tunnelgum.app.engine.routing.TrafficStatsParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingCommandBuilderAndParserTest {
    @Test
    fun fullTunnelWithLanBypassDnsAndKillSwitchEmitsIsolatedCommands() {
        val profile =
            Profile(
                name = "Office Full",
                protocol = VpnProtocol.L2TP_IPSEC,
                serverHost = "203.0.113.20",
                username = "eng",
                routingMode = RoutingMode.FULL_TUNNEL,
                bypassLocalLan = true,
                killSwitchEnabled = true,
            )
        val cmds =
            RoutingCommandBuilder.buildApplyRoutingCommands(
                profile = profile,
                interfaceName = "ppp0",
                serverEndpointIp = "203.0.113.20",
                resolvedDnsServers = listOf("1.1.1.1"),
            )
        assertTrue(cmds.any { it.contains("to 203.0.113.20/32 goto 11000 priority 10500") })
        assertTrue(cmds.any { it.contains("to 192.168.0.0/16 lookup main priority 10510") })
        assertTrue(cmds.any { it.contains("ip route replace default dev ppp0 table 210") })
        assertTrue(cmds.any { it.contains("TUNNEL_GUM_SNAT") && it.contains("-o ppp0 -j MASQUERADE") })
        assertTrue(cmds.any { it.contains("TUNNEL_GUM_DNS") && it.contains("1.1.1.1:53") })
        assertTrue(cmds.any { it.contains("TUNNEL_GUM_KILLSWITCH") && it.contains("-j DROP") })
    }

    @Test
    fun splitTunnelRoutesOnlyConfiguredCidrs() {
        val profile =
            Profile(
                name = "MikroTik Split",
                protocol = VpnProtocol.SSTP,
                serverHost = "198.51.100.1",
                username = "ops",
                routingMode = RoutingMode.SPLIT_TUNNEL,
                splitRoutes = listOf("192.168.88.0/24", "10.50.0.0/16"),
            )
        val cmds =
            RoutingCommandBuilder.buildApplyRoutingCommands(
                profile = profile,
                interfaceName = "ppp0",
                serverEndpointIp = "198.51.100.1",
                resolvedDnsServers = emptyList(),
            )
        assertTrue(cmds.any { it.contains("ip route replace 192.168.88.0/24 dev ppp0 table 210") })
        assertTrue(cmds.any { it.contains("ip rule add to 10.50.0.0/16 lookup 210 priority 10520") })
        assertTrue(cmds.none { it.contains("ip route replace default") })
    }

    @Test
    fun parsesProcNetDevIpAddrAndResolvConf() {
        val procNetDev =
            listOf(
                "Inter-|   Receive                                                |  Transmit",
                " face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets",
                "  ppp0:  1048576     910    0    0    0     0          0         0   524288     640    0    0",
            )
        val counters = TrafficStatsParser.parseProcNetDev(procNetDev, "ppp0")
        assertNotNull(counters)
        assertEquals(1_048_576L, counters?.rxBytes)
        assertEquals(524_288L, counters?.txBytes)

        val ipAddr =
            listOf(
                "18: ppp0: <POINTOPOINT,MULTICAST,NOARP,UP,LOWER_UP> mtu 1400",
                "    inet 10.10.0.25 peer 10.10.0.1/32 scope global ppp0",
            )
        val info = TrafficStatsParser.parseIpAddrOutput(ipAddr, "ppp0")
        assertNotNull(info)
        assertEquals("10.10.0.25", info?.localIp)
        assertEquals("10.10.0.1", info?.peerIp)

        val dns =
            TrafficStatsParser.parseResolvConf(
                listOf("nameserver 10.10.0.1", "nameserver 1.1.1.1", "nameserver 10.10.0.1"),
            )
        assertEquals(listOf("10.10.0.1", "1.1.1.1"), dns)
    }
}
