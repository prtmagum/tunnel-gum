# Bundle strongSwan for L2TP/IPsec PSK

Tunnel Gum uses strongSwan (`charon` and `swanctl`) as its native IKEv1/IPsec daemon alongside `xl2tpd` and `pppd` to support L2TP/IPsec with pre-shared keys in v1, driving Linux kernel XFRM/ESP directly via root.

## Considered Options

- **Libreswan (`pluto`) or `racoon`**: Rejected because cross-compiling and maintaining them for Android ARM64/bionic is significantly harder than strongSwan.
- **Defer L2TP/IPsec PSK to a later release**: Rejected because L2TP/IPsec PSK is the primary real-world deployment mode on MikroTik, Windows, and office gateways.

## Consequences

- The **Preflight Check** must verify kernel XFRM/ESP availability in addition to PPP and TUN support.
- The native binary build pipeline must compile and package strongSwan alongside `pppd`, `xl2tpd`, `sstpc`, and `pptp`.
