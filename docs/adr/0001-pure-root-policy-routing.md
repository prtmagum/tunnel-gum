# Pure Root Policy-Based Routing Without Android VpnService

Tunnel Gum routes **Tunnel** traffic by managing Linux policy routing (`ip rule` and dedicated routing tables) and `iptables` rules directly through root shell rather than binding Android's `VpnService`.

## Considered Options

- **Hybrid dummy `VpnService` + root `ppp0`**: Rejected because bridging userspace `tun0` to kernel `ppp0` adds unnecessary overhead, behaves inconsistently across OEM ROMs, and consumes Android's single `VpnService` slot.
- **Default `pppd` route in the `main` table**: Rejected because Android's `netd` policy rules override the `main` table on modern Android, causing app traffic to bypass `ppp0`.

## Consequences

- Requires root privileges for all routing, DNS override, and cleanup operations, with a Foreground Service keeping the lifecycle alive.
- Uses `iptables` rather than `nftables`-only commands to remain compatible with non-GKI 4.14 kernels (such as POCO X3 NFC) as well as newer GKI kernels.
- Android's native status-bar VPN key icon is not shown; Tunnel Gum surfaces connection state through its persistent Foreground Service notification and Quick Settings Tile.
