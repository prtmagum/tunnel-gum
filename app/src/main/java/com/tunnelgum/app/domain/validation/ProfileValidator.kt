package com.tunnelgum.app.domain.validation

import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.RoutingMode
import com.tunnelgum.app.domain.model.SstpCertMode
import com.tunnelgum.app.domain.model.VpnProtocol

data class ProfileValidationResult(
    val errors: List<String> = emptyList(),
) {
    val isValid: Boolean get() = errors.isEmpty()
}

object ProfileValidator {
    private const val MIN_PORT = 1
    private const val MAX_PORT = 65535
    private const val MIN_MTU = 576
    private const val MAX_MTU = 1500
    private const val MAX_IPV4_OCTET = 255
    private const val MAX_CIDR_PREFIX = 32

    private val hostRegex = Regex("^[a-zA-Z0-9._-]+$")
    private val ipv4Regex = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

    fun validate(profile: Profile): ProfileValidationResult {
        val errors =
            buildList {
                addAll(validateBasicFields(profile))
                addAll(validateProtocolFields(profile))
                addAll(validateRoutingAndDns(profile))
            }
        return ProfileValidationResult(errors)
    }

    private fun validateBasicFields(profile: Profile): List<String> =
        buildList {
            if (profile.name.isBlank()) {
                add("Profile name is required.")
            }
            val host = profile.serverHost.trim()
            if (host.isEmpty() || !hostRegex.matches(host)) {
                add("Server host must be a valid IPv4 address or hostname.")
            }
            val port = profile.port
            if (port != null && port !in MIN_PORT..MAX_PORT) {
                add("Port must be between $MIN_PORT and $MAX_PORT.")
            }
            if (profile.username.isBlank()) {
                add("Username is required.")
            }
            if (profile.mtu !in MIN_MTU..MAX_MTU || profile.mru !in MIN_MTU..MAX_MTU) {
                add("MTU and MRU must be between $MIN_MTU and $MAX_MTU.")
            }
        }

    private fun validateProtocolFields(profile: Profile): List<String> =
        buildList {
            if (profile.protocol == VpnProtocol.L2TP_IPSEC && profile.ipsecPsk.isBlank()) {
                add("IPsec Pre-Shared Key (PSK) is required for L2TP/IPsec.")
            }
            if (profile.protocol == VpnProtocol.SSTP &&
                profile.sstpCertMode == SstpCertMode.CUSTOM_CA &&
                !profile.sstpCustomCaPem.contains("BEGIN CERTIFICATE")
            ) {
                add("Custom CA mode requires a valid PEM certificate.")
            }
        }

    private fun validateRoutingAndDns(profile: Profile): List<String> =
        buildList {
            if (profile.routingMode == RoutingMode.SPLIT_TUNNEL) {
                if (profile.splitRoutes.isEmpty()) {
                    add("Split Tunnel mode requires at least one CIDR subnet.")
                }
                profile.splitRoutes
                    .filterNot(::isValidCidr)
                    .forEach { cidr -> add("Invalid split route CIDR: $cidr") }
            }
            if (!profile.useServerDns) {
                if (profile.customDnsServers.isEmpty()) {
                    add("Specify at least one Custom DNS server or enable Server-Pushed DNS.")
                }
                profile.customDnsServers
                    .filterNot(::isValidIpv4)
                    .forEach { dns -> add("Invalid DNS IPv4 address: $dns") }
            }
        }

    fun isValidIpv4(value: String): Boolean {
        val match = ipv4Regex.matchEntire(value.trim()) ?: return false
        return match.groupValues.drop(1).all { octet ->
            val parsed = octet.toIntOrNull()
            parsed != null && parsed in 0..MAX_IPV4_OCTET
        }
    }

    fun isValidCidr(value: String): Boolean {
        val parts = value.trim().split("/")
        if (parts.size != 2) return false
        val prefix = parts[1].toIntOrNull() ?: return false
        return isValidIpv4(parts[0]) && prefix in 0..MAX_CIDR_PREFIX
    }
}
