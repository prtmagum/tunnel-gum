# Tunnel Gum

Local-first Android VPN client for rooted devices (KernelSU, BakaSU, SukiSU, Magisk) that restores legacy tunneling protocols — **L2TP (Plain)**, **L2TP/IPsec PSK**, **SSTP**, and **PPTP** — on Android 12+ (`minSdk 31`, `targetSdk 35`, `arm64-v8a`).

## Highlights

- **100% Local & Encrypted**: Zero cloud sync or third-party servers. Profiles live in Room with sensitive passwords and IPsec PSKs encrypted via **Android Keystore (AES-256-GCM)**.
- **Full Legacy Protocol Suite**:
  - **L2TP / L2TP+IPsec PSK** (`strongSwan charon/swanctl` + `xl2tpd` + `pppd`) with MikroTik-friendly IKEv1 proposals.
  - **SSTP** (`sstpc` + `pppd`) with System CA, Custom CA (`.pem`), or Self-Signed allowance.
  - **PPTP** (`pptp` + `pppd`) with configurable MPPE-128 and stateless MPPE.
- **Pure Root Policy-Based Routing**: Isolated Linux routing table (`table 210`), `ip rule` priority bands, and tagged `iptables` chains (`TUNNEL_GUM_DNS`, `TUNNEL_GUM_KILLSWITCH`) — compatible with both non-GKI 4.14 kernels (e.g. POCO X3 NFC) and GKI 2.0 kernels.
- **Network Engineer Toolkit**:
  - **Preflight Check** (root provider detection, `/dev/ppp`, `/dev/net/tun`, `/proc/config.gz`, `ip`/`iptables`, binary discovery).
  - **Live Dashboard** (uptime, assigned IP/interface, real-time RX/TX sparkline, filtered & secret-redacted daemon logs, connection history).
  - **Quick Diagnostics** (Ping over `ppp0`, TCP Port Probe for Winbox/SSH/RDP, active route table inspector, redacted Diagnostic Bundle export).
  - **Vendor Presets** (MikroTik L2TP/IPsec, MikroTik SSTP, Windows Server, Generic PPTP), Profile Tags, Pinning for Quick Settings Tile, and `.tgum` encrypted / redacted JSON import-export.
  - **Crash-Safe Orphan Cleanup & Emergency Network Reset**.
- **Material 3 + Satoshi**: Clean Blue Material 3 design system with Light/Dark/System themes and embedded Satoshi typography.

## Documentation

- [Domain Glossary](GLOSSARY.md)
- [Native ARM64 Binaries Build & Packaging Guide](docs/native-binaries.md)
- [Architecture Decision Records](docs/adr/)

## Build & Verification Commands

```bash
# Formatting check (ktlint)
./gradlew ktlintCheck

# Static analysis (detekt)
./gradlew detekt

# Unit tests + Compose UI tests (JVM / Robolectric)
./gradlew testDebugUnitTest

# Build debug APK (arm64-v8a)
./gradlew assembleDebug

# Install & run instrumented UI tests on a connected Android device via ADB
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew connectedDebugAndroidTest
```
