# Isolated Routing Table, Tagged iptables Chains, and Orphan Cleanup

Tunnel Gum isolates every network change it makes into a dedicated Linux routing table (fixed table ID `210`), a dedicated `ip rule` priority band, custom tagged `iptables` chains (`TUNNEL_GUM_DNS`, `TUNNEL_GUM_KILLSWITCH`, `TUNNEL_GUM_FORWARD`), and tracked daemon PID files under an app-private runtime directory. On startup and during **Emergency Network Reset**, Tunnel Gum tears down only its own tagged artifacts and tracked PIDs.

## Considered Options

- **Rely on `pppd` graceful teardown (`ip-down`)**: Rejected because force-stops, OOM kills, or daemon crashes skip `ip-down` and leave stale routing or **Kill Switch** rules that break all device internet access.
- **Flush global `iptables` or `ip rule` entries**: Rejected because flushing global tables destroys Android `netd` rules, tethering, or other root modules on the device.

## Consequences

- Recovery is idempotent: running cleanup twice or after a crash is safe and leaves non-Tunnel Gum rules untouched.
- Every routing, DNS, and **Kill Switch** rule builder must emit commands exclusively into Tunnel Gum's reserved table ID and tagged chains.
