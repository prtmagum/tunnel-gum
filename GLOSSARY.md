# Tunnel Gum

Local-first Android VPN client (supporting both Root Kernel Fast-Path and Non-Root Android `VpnService` engines) that restores legacy point-to-point tunneling protocols (L2TP, L2TP/IPsec, SSTP, and PPTP) with full control over routing, diagnostics, and credentials.

## Language

### Core Concepts

**Engine Mode**:
The execution backend chosen by the user in Settings or on the Dashboard—**Auto** (uses Root Kernel Fast-Path when available, otherwise Non-Root `VpnService`), **Root** (native Linux daemons + kernel `ppp0` + `table 210`), or **Non-Root** (userspace protocol stack over Android `VpnService` `tun0` for L2TP/IPsec, L2TP, and SSTP).
_Avoid_: Backend mode, driver mode, privilege toggle

**Profile**:
A saved VPN configuration containing a protocol, remote endpoint, authentication credentials, **Profile Tags**, and a **Routing Mode**.
_Avoid_: Config, preset, account, connection

**Profile Tag**:
A short label (such as `Office`, `MikroTik`, or `Home`) attached to a **Profile** for grouping and filtering.
_Avoid_: Category, folder, group

**Vendor Preset**:
A reusable starting template (such as MikroTik L2TP/IPsec or MikroTik SSTP) that pre-populates protocol defaults when creating a new **Profile**.
_Avoid_: Boilerplate, blueprint, default profile

**Tunnel**:
A live VPN connection established from a single **Profile**, carrying network traffic until disconnected. Only one **Tunnel** may be active at a time.
_Avoid_: Session, instance, link, active profile

### Routing & Protection

**Routing Mode**:
The traffic-steering strategy configured on a **Profile**—either **Full Tunnel** (all outbound traffic traverses the **Tunnel**, optionally bypassing local LAN subnets) or **Split Tunnel** (only configured **Split Routes** traverse the **Tunnel**).
_Avoid_: Route profile, traffic mode

**Split Route**:
A CIDR subnet entry configured on a **Profile** that directs matching destination traffic through the **Tunnel** while leaving other traffic on the device's default network.
_Avoid_: Static route, subnet rule, include rule

**Kill Switch**:
A fail-closed safeguard on a Full Tunnel **Profile** that blocks non-tunnel outbound traffic if the **Tunnel** drops unexpectedly, remaining active until reconnection or manual disconnect.
_Avoid_: Traffic lock, firewall block

### Diagnostics & Recovery

**Preflight Check**:
An on-device readiness audit that verifies whether the device has the required root privileges, kernel capabilities, device nodes, and protocol binaries needed to establish a **Tunnel**.
_Avoid_: Health check, environment scan, system check

**Diagnostic Probe**:
An on-demand connectivity test (Ping, TCP Port Probe, or active route table inspection) executed against the active **Tunnel**.
_Avoid_: Network tool, ping test

**Diagnostic Bundle**:
A shareable troubleshooting archive containing redacted daemon logs, **Preflight Check** results, and a routing snapshot, stripped of all credentials.
_Avoid_: Bug report, log dump, support zip

**Emergency Network Reset**:
A recovery action that terminates orphaned VPN daemons and removes all Tunnel Gum routing, DNS, and **Kill Switch** rules so normal device connectivity is restored.
_Avoid_: Panic reset, flush network, force cleanup
