# Tunnel Gum — Engineering Progress Log

## 2026-12-17 — Live Root L2TP/IPsec & Dual Engine (Root + Non-Root Android VpnService)

### Completed Milestones
1. **Root Engine (Kernel Fast-Path) Verified Live on POCO X3 NFC (`surya`, Android 16 / kernel 4.14.357, BakaSU/KernelSU)**
   - Removed TTY-only `nolock` option from `options.ppp` so `pppd` cleanly loads kernel `libpppol2tp.so` (`CONFIG_PPPOL2TP=y`) without TTY line-discipline errors (`0144d43`).
   - Added isolated `TUNNEL_GUM_SNAT` (`iptables -t nat POSTROUTING -o ppp0 -j MASQUERADE`) alongside `TUNNEL_GUM_DNS` and `goto 11000` Android `netd` server-bypass routing (`0144d43`).
   - Verified live against MikroTik L2TP/IPsec server:
     - `ppp0` UP (assigned tunnel IP/gateway, MTU `1400`, server-pushed DNS)
     - Gateway ping: **0% loss (13.9 ms)**
     - Internet ping (`1.1.1.1`): **0% loss (13.0 ms)**
     - Sustained traffic transfer verified (`2.84 MB` RX / `972 KB` TX) and clean teardown on Disconnect.

2. **Dual Engine Mode (`Auto` / `Root` / `Non-Root`) Built & Verified Live**
   - Added `EngineMode` (`AUTO`, `ROOT`, `NON_ROOT`) persisted in `SettingsStore`, switchable from both **Settings → VPN Engine** and the **Dashboard** quick chip (`05fa512`).
   - Built a pure-Kotlin userspace VPN stack over Android `VpnService` (`TunnelGumVpnService`, `tun0`) with zero root calls:
     - `IkeV1Crypto`, `IkeV1Payloads`, `IkeV1EspClient` — RFC 2409 IKEv1 Main Mode + Quick Mode + RFC 3947 NAT-T (UDP 4500) + RFC 4303 ESP Transport Mode (AES-128/256, 3DES, HMAC-SHA1/SHA256, MODP-1024/1536/2048, PFS, DPD responder, NAT-T keepalive).
     - `L2tpV2Client` — RFC 2661 L2TPv2 tunnel/session handshake, ZLB/HELLO handling, stale tunnel ID filtering.
     - `SstpUserspaceClient` — MS-SSTP over protected TLS `SSLSocket` (System CA / Custom CA / Allow Self-Signed + Crypto Binding CMK).
     - `MsChapV2Crypto` & `PppSession` — RFC 2759 MS-CHAPv2, RFC 3079 MPPE key derivation, PAP, CHAP-MD5, LCP (retransmit + Nak/Rej handling + Echo keepalive), IPCP + DNS, and IPv4 packet pump.
   - Added automatic `VpnService.prepare()` consent flow in `TunnelGumApp` and Non-Root-aware `PreflightChecker` (clearly indicating PPTP requires Root Engine).
   - Documented architecture in [ADR 0006](adr/0006-dual-engine-root-and-vpnservice.md) and updated [GLOSSARY.md](../GLOSSARY.md).
   - Fixed three live interoperability issues against MikroTik RouterOS (`4a3761a`, `c77b2e6`, `c31ab93`):
     - Direct SA transform attribute parsing (handles RouterOS re-numbering chosen AES-128 transform to `#1`).
     - Quick Mode receive loop ignoring intervening `INFORMATIONAL_V1 [INITIAL_CONTACT]` packets.
     - PPP LCP/IPCP retransmit + Nak/Rej + standard 6-byte L2TP data header.
     - `VpnService.Builder.setBlocking(true)` + IPv4 TX filter + synchronized ESP sequence numbers + stale L2TP tunnel ID guard.
   - Verified **Non-Root (`VpnService`)** live on POCO X3 NFC against MikroTik L2TP/IPsec server:
     - Full handshake (`IKEv1 AES128/SHA1` → `ESP AES256/SHA1` → `L2TPv2` → `MS-CHAPv2` → `IPCP`) → **`tun0` UP** (assigned tunnel IP/gateway, server-pushed DNS)
     - Gateway ping: **3/3 received, 0% loss (34.2 ms)**
     - Internet ping (`1.1.1.1`): **3/3 received, 0% loss (45.0 ms)**
     - DNS + Internet ping (`one.one.one.one`): **3/3 received, 0% loss (41.1 ms)**

### Verification & Quality Gates
- `./gradlew ktlintCheck`: **PASS** (0 issues)
- `./gradlew detekt`: **PASS** (0 issues)
- `./gradlew testDebugUnitTest`: **PASS** (23/23 JVM & Robolectric tests, including RFC 2759 MS-CHAPv2 test vectors, ESP round-trip & tamper rejection, IKEv1 SA attribute parsing, PPP negotiation, Non-Root Preflight, and PPTP Non-Root rejection)
- `./gradlew installDebug`: **PASS** on POCO X3 NFC (`M2007J20CG`, Android 16)

### Commits Pushed Today (`main`)
- `0144d43` — `fix(vpn): drop tty-only nolock for kernel PPPoL2TP and add POSTROUTING MASQUERADE for VPN DNS`
- `05fa512` — `feat(engine): add dual Root and Non-Root Android VpnService engine mode`
- `4a3761a` — `fix(non-root): parse IKEv1 SA transform attributes directly and fix Quick Mode receive loop`
- `c77b2e6` — `fix(non-root): add PPP LCP/IPCP retransmit, Nak/Rej handling, and standard L2TP data header`
- `c31ab93` — `fix(non-root): set blocking tun0 fd, filter IPv4 TX, synchronize ESP sequence, and ignore stale L2TP tunnel IDs`

### Potential Next Steps
- Live end-to-end tests for **SSTP** (Root + Non-Root) and **PPTP** (Root) against test servers.
- Optional **Per-App VPN routing** selector ("Choose apps") for Non-Root `VpnService` (`addAllowedApplication`/`addDisallowedApplication`) and Root `uidrange` rules.
- Rebuild remaining native ARM64 binaries with `-Wl,-z,max-page-size=16384` to clear Android 16 debug 16 KB page-size notice, and configure signed Release APK build.
