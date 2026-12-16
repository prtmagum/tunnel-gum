# Native ARM64 VPN Binaries Guide

Tunnel Gum drives real Linux networking daemons over root (`libsu` / KernelSU / BakaSU / Magisk) instead of emulating legacy protocols in userspace.

## Required Binaries

| Binary | Packaged APK Name (`jniLibs/arm64-v8a/`) | Protocols |
| --- | --- | --- |
| `pppd` | `libpppd.so` | L2TP, L2TP/IPsec, SSTP, PPTP |
| `pppol2tp` | `libpppol2tp.so` | Kernel-mode L2TP plugin for `pppd` (`CONFIG_PPPOL2TP`) |
| `xl2tpd` | `libxl2tpd.so` | L2TP, L2TP/IPsec |
| `charon` | `libcharon.so` | L2TP/IPsec PSK (strongSwan IKEv1) |
| `swanctl` | `libswanctl.so` | L2TP/IPsec PSK (strongSwan config loader) |
| `sstpc` | `libsstpc.so` | SSTP |
| `pptp` | `libpptp.so` | PPTP |

## Why `lib*.so` in `jniLibs/arm64-v8a`?

Android 10+ enforces W^X and `noexec` on `/data/data/<pkg>`. By packaging PIE-compiled ARM64 executables under `app/src/main/jniLibs/arm64-v8a/lib<name>.so` with `packaging.jniLibs.useLegacyPackaging = true` in `app/build.gradle.kts`, Android extracts them automatically into `applicationInfo.nativeLibraryDir`, where SELinux permits execution.

## Option A: Cross-Compile and Bundle into the APK

1. Install the Android NDK (r26d+ / r27+):
   ```bash
   sdkmanager "ndk;27.2.12479018"
   ```
2. Run the reproducible build script:
   ```bash
   chmod +x scripts/build-native-binaries.sh
   ANDROID_NDK_HOME="$HOME/Android/Sdk/ndk/27.2.12479018" ./scripts/build-native-binaries.sh
   ```
3. Rebuild the APK:
   ```bash
   ./gradlew assembleDebug
   ```
4. Verify in the **Preflight** tab inside Tunnel Gum that every binary reports `Bundled (jniLibs)`.

## Option B: Supply Binaries via KernelSU / BakaSU Module (No APK Rebuild)

Tunnel Gum's `BinaryResolver` checks `nativeLibraryDir` first and then automatically falls back to:

1. **Custom Binary Directory** configured in **Settings → Native Binary Resolution**
2. `/data/adb/modules/tunnel-gum-binaries/bin/<name>`
3. `/data/adb/ksu/bin/<name>`
4. `/system/bin/<name>`, `/system/xbin/<name>`, `/vendor/bin/<name>`

Ensure every binary placed in a custom or module directory has `chmod 0755`.

## Kernel Requirements (Including Non-GKI 4.14 Devices such as POCO X3 NFC)

Open the **Preflight** tab on your device to inspect `/dev/ppp`, `/dev/net/tun`, `ip`/`iptables`, and `/proc/config.gz`:
- `CONFIG_PPP=y` (and `CONFIG_PPP_MPPE=y` for PPTP MPPE-128)
- `CONFIG_PPPOL2TP=y` (recommended for L2TP)
- `CONFIG_XFRM_USER=y` and `CONFIG_INET_ESP=y` (required for L2TP/IPsec PSK)
