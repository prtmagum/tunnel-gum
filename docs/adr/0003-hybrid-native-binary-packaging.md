# Hybrid Native Binary Packaging and Runtime Resolution

Tunnel Gum keeps the Git repository free of compiled binary blobs by providing reproducible cross-compile build scripts targeting `app/src/main/jniLibs/arm64-v8a/` (named `lib<binary>.so` with legacy packaging enabled so Android extracts them to an executable directory), while resolving binaries at runtime with a fallback to user-configured or KernelSU/Magisk module paths.

## Considered Options

- **Commit prebuilt ARM64 binaries directly to Git**: Rejected to avoid repository bloat and opaque binary provenance.
- **Rely exclusively on an external KernelSU module**: Rejected because the app should remain self-contained once binaries are built into the APK.

## Consequences

- The Android project builds and passes unit/UI tests even before native C binaries are cross-compiled.
- Runtime binary discovery checks `nativeLibraryDir` first, then falls back to configured system/module paths, and surfaces missing binaries clearly in the **Preflight Check**.
