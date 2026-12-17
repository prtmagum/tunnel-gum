# ADR 0006: Dual Engine Mode — Root Kernel Fast-Path and Non-Root Android VpnService

- **Status**: Accepted
- **Date**: 2026-12-17
- **Extends**: [ADR 0001](0001-pure-root-policy-routing.md)

## Context
ADR 0001 established Tunnel Gum's primary Root Kernel engine (`libsu` + `strongSwan` + `xl2tpd`/`libpppol2tp` + `pppd` + `sstpc` + `pptp` + `table 210` policy routing). While Root Kernel mode provides kernel-accelerated PPPoL2TP/XFRM, full PPTP GRE support, hotspot routing, and coexistence with other `VpnService` apps, users also want the flexibility to run Tunnel Gum on **non-rooted devices** or toggle into **Non-Root (`VpnService`) mode** on demand.

## Decision
Add a first-class **`EngineMode`** setting (`AUTO`, `ROOT`, `NON_ROOT`) persisted in `SettingsStore` and switchable from both **Settings** and the **Dashboard** hero card:

1. **Root Engine (`EngineMode.ROOT`)**: Uses existing native ARM64 daemons + kernel PPPoL2TP / XFRM / `table 210` + `TUNNEL_GUM_*` iptables chains. Required for PPTP (raw IP protocol 47 GRE).
2. **Non-Root Engine (`EngineMode.NON_ROOT`)**: Uses Android's `VpnService` (`TunnelGumVpnService`) with a pure-Kotlin userspace protocol stack (`IkeV1EspClient`, `L2tpV2Client`, `SstpUserspaceClient`, `PppSession`, `MsChapV2Crypto`) supporting **L2TP/IPsec PSK**, **L2TP (Plain)**, and **SSTP** with zero root calls.
3. **Auto Mode (`EngineMode.AUTO`, default)**: Automatically prefers Root Kernel Fast-Path when superuser access and required native binaries are ready, and transparently falls back to Non-Root `VpnService` on unrooted devices or when binaries are absent.

## Consequences
- Tunnel Gum now works on **any Android 12+ phone** (rooted or unrooted) for L2TP/IPsec PSK, L2TP (Plain), and SSTP.
- Rooted devices retain all power-user advantages (kernel PPPoL2TP/XFRM, PPTP GRE, parallel `VpnService` coexistence, `iptables` Kill Switch, and `table 210` diagnostics).
- Non-Root mode prompts Android's standard `VpnService.prepare()` consent dialog once and displays the system VPN key icon in the status bar.
