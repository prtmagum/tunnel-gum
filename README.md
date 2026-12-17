# Tunnel Gum

Local-first Android VPN client with **Dual Engine Mode (Root Kernel Fast-Path + Non-Root Android `VpnService`)** that restores legacy tunneling protocols — **L2TP (Plain)**, **L2TP/IPsec PSK**, **SSTP**, and **PPTP** — on Android 12+ (`minSdk 31`, `targetSdk 35`, `arm64-v8a`).

## Highlights

- **100% Local & Encrypted**: Zero cloud sync or third-party servers. Profiles live in Room with sensitive passwords and IPsec PSKs encrypted via **Android Keystore (AES-256-GCM)**.
- **Dual Engine Mode (`Auto` / `Root` / `Non-Root`)**:
  - **Root Engine (Kernel Fast-Path)**: drives native Linux daemons (`strongSwan charon/swanctl`, `xl2tpd` + kernel `libpppol2tp`, `pppd`, `sstpc`, `pptp`) via `libsu` (KernelSU / BakaSU / SukiSU / Magisk) with isolated `table 210` policy routing & `iptables` chains. Supports all 4 protocols including PPTP (GRE), hotspot routing, and coexistence with other `VpnService` apps.
  - **Non-Root Engine (`VpnService`)**: pure-Kotlin userspace IKEv1/ESP (NAT-T), L2TPv2, SSTP (TLS), and PPP/MS-CHAPv2 engine over Android `VpnService` (`tun0`) — works on any Android 12+ device without root for L2TP/IPsec PSK, L2TP (Plain), and SSTP.
- **Full Legacy Protocol Suite**:
  - **L2TP / L2TP+IPsec PSK** with MikroTik-friendly IKEv1/ESP proposals.
  - **SSTP** with System CA, Custom CA (`.pem`), or Self-Signed allowance.
  - **PPTP** (Root Engine) with configurable MPPE-128 and stateless MPPE.
- **Network Engineer Toolkit**:
  - **Preflight Check** (root provider detection, `/dev/ppp`, `/dev/net/tun`, `/proc/config.gz`, `ip`/`iptables`, binary discovery).
  - **Live Dashboard** (uptime, assigned IP/interface, real-time RX/TX sparkline, filtered & secret-redacted daemon logs, connection history).
  - **Quick Diagnostics** (Ping over `ppp0`, TCP Port Probe for Winbox/SSH/RDP, active route table inspector, redacted Diagnostic Bundle export).
  - **Vendor Presets** (MikroTik L2TP/IPsec, MikroTik SSTP, Windows Server, Generic PPTP), Profile Tags, Pinning for Quick Settings Tile, and `.tgum` encrypted / redacted JSON import-export.
  - **Crash-Safe Orphan Cleanup & Emergency Network Reset**.
- **Material 3 + Satoshi**: Clean Blue Material 3 design system with Light/Dark/System themes and embedded Satoshi typography.

## Documentation

- [Domain Glossary](GLOSSARY.md)
- [Engineering Progress Log](docs/PROGRESS.md)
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
