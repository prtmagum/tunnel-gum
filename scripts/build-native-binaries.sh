#!/usr/bin/env bash
set -euo pipefail

# Reproducible ARM64 (aarch64-linux-android) cross-compilation pipeline for Tunnel Gum's
# native VPN daemons: pppd, xl2tpd, strongSwan (charon + swanctl), sstpc, and pptp.
#
# Output artifacts are named lib<binary>.so inside app/src/main/jniLibs/arm64-v8a/
# so Android extracts them into executable nativeLibraryDir (useLegacyPackaging = true).

API_LEVEL="${API_LEVEL:-31}"
NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_DIR="${ROOT_DIR}/native-build"
STAGE_DIR="${BUILD_DIR}/stage"
OUT_DIR="${ROOT_DIR}/app/src/main/jniLibs/arm64-v8a"

if [[ -z "${NDK_HOME}" || ! -d "${NDK_HOME}/toolchains/llvm/prebuilt" ]]; then
  echo "ERROR: ANDROID_NDK_HOME is not set or invalid."
  echo "Install Android NDK (r26d+ recommended) via sdkmanager:"
  echo "  sdkmanager \"ndk;27.2.12479018\""
  echo "Then re-run:"
  echo "  ANDROID_NDK_HOME=\$HOME/Android/Sdk/ndk/27.2.12479018 ./scripts/build-native-binaries.sh"
  exit 1
fi

HOST_TAG="$(ls "${NDK_HOME}/toolchains/llvm/prebuilt" | head -n 1)"
TOOLCHAIN="${NDK_HOME}/toolchains/llvm/prebuilt/${HOST_TAG}"
TARGET="aarch64-linux-android"

export CC="${TOOLCHAIN}/bin/${TARGET}${API_LEVEL}-clang"
export CXX="${TOOLCHAIN}/bin/${TARGET}${API_LEVEL}-clang++"
export AR="${TOOLCHAIN}/bin/llvm-ar"
export RANLIB="${TOOLCHAIN}/bin/llvm-ranlib"
export STRIP="${TOOLCHAIN}/bin/llvm-strip"
export LD="${TOOLCHAIN}/bin/ld.lld"
export PKG_CONFIG_PATH="${STAGE_DIR}/lib/pkgconfig"
export CFLAGS="-O2 -fPIE -I${STAGE_DIR}/include"
export LDFLAGS="-pie -L${STAGE_DIR}/lib"

mkdir -p "${BUILD_DIR}/src" "${STAGE_DIR}" "${OUT_DIR}"

echo "==> Toolchain: ${CC}"
echo "==> Stage dir: ${STAGE_DIR}"
echo "==> Output dir: ${OUT_DIR}"

# Pinned upstream release versions
OPENSSL_VER="3.3.2"
LIBEVENT_VER="2.1.12-stable"
PPP_VER="2.5.1"
XL2TPD_VER="1.3.18"
STRONGSWAN_VER="5.9.14"
SSTP_CLIENT_VER="1.0.20"
PPTP_VER="1.10.0"

fetch_tarball() {
  local name="$1"
  local url="$2"
  local dest="${BUILD_DIR}/src/${name}"
  if [[ ! -d "${dest}" ]]; then
    echo "==> Fetching ${name}..."
    mkdir -p "${dest}"
    curl -fSL "${url}" | tar -xz --strip-components=1 -C "${dest}"
  fi
}

echo "==> Step 1/7: OpenSSL ${OPENSSL_VER} (static dependency for pppd/strongSwan/sstpc)"
fetch_tarball "openssl" "https://github.com/openssl/openssl/releases/download/openssl-${OPENSSL_VER}/openssl-${OPENSSL_VER}.tar.gz"
(
  cd "${BUILD_DIR}/src/openssl"
  PATH="${TOOLCHAIN}/bin:${PATH}" ./Configure android-arm64 -D__ANDROID_API__="${API_LEVEL}" \
    no-shared no-tests --prefix="${STAGE_DIR}"
  make -j"$(nproc)"
  make install_sw
)

echo "==> Step 2/7: libevent ${LIBEVENT_VER} (static dependency for sstpc)"
fetch_tarball "libevent" "https://github.com/libevent/libevent/releases/download/release-${LIBEVENT_VER}/libevent-${LIBEVENT_VER}.tar.gz"
(
  cd "${BUILD_DIR}/src/libevent"
  ./configure --host="${TARGET}" --prefix="${STAGE_DIR}" --disable-shared --enable-static --disable-samples
  make -j"$(nproc)"
  make install
)

echo "==> Step 3/7: pppd ${PPP_VER}"
fetch_tarball "ppp" "https://github.com/ppp-project/ppp/releases/download/ppp-${PPP_VER}/ppp-${PPP_VER}.tar.gz"
(
  cd "${BUILD_DIR}/src/ppp"
  ./configure --host="${TARGET}" --prefix="${STAGE_DIR}" --with-openssl="${STAGE_DIR}" --disable-systemd
  make -j"$(nproc)"
  cp pppd/pppd "${OUT_DIR}/libpppd.so"
)

echo "==> Step 4/7: xl2tpd ${XL2TPD_VER}"
fetch_tarball "xl2tpd" "https://github.com/xelerance/xl2tpd/archive/refs/tags/v${XL2TPD_VER}.tar.gz"
(
  cd "${BUILD_DIR}/src/xl2tpd"
  make CC="${CC}" CFLAGS="${CFLAGS} -DLINUX -DUSE_KERNEL" LDFLAGS="${LDFLAGS}" xl2tpd
  cp xl2tpd "${OUT_DIR}/libxl2tpd.so"
)

echo "==> Step 5/7: strongSwan ${STRONGSWAN_VER} (charon + swanctl with IKEv1/PSK)"
fetch_tarball "strongswan" "https://download.strongswan.org/strongswan-${STRONGSWAN_VER}.tar.gz"
(
  cd "${BUILD_DIR}/src/strongswan"
  ./configure --host="${TARGET}" --prefix="${STAGE_DIR}" \
    --enable-monolithic --disable-shared --enable-static \
    --enable-ikev1 --enable-openssl --enable-vici --enable-swanctl \
    --enable-kernel-netlink --enable-socket-default \
    --disable-gmp --disable-stroke --disable-scripts
  make -j"$(nproc)"
  cp src/charon/charon "${OUT_DIR}/libcharon.so"
  cp src/swanctl/swanctl "${OUT_DIR}/libswanctl.so"
)

echo "==> Step 6/7: sstp-client ${SSTP_CLIENT_VER}"
fetch_tarball "sstp-client" "https://downloads.sourceforge.net/project/sstp-client/sstp-client/sstp-client-${SSTP_CLIENT_VER}.tar.gz"
(
  cd "${BUILD_DIR}/src/sstp-client"
  ./configure --host="${TARGET}" --prefix="${STAGE_DIR}" \
    --disable-shared --enable-static --with-runtime-dir=/data/local/tmp
  make -j"$(nproc)"
  cp src/sstpc/sstpc "${OUT_DIR}/libsstpc.so"
)

echo "==> Step 7/7: pptpclient ${PPTP_VER}"
fetch_tarball "pptp" "https://downloads.sourceforge.net/project/pptpclient/pptp/pptp-${PPTP_VER}/pptp-${PPTP_VER}.tar.gz"
(
  cd "${BUILD_DIR}/src/pptp"
  make CC="${CC}" CFLAGS="${CFLAGS}" LDFLAGS="${LDFLAGS}" pptp
  cp pptp "${OUT_DIR}/libpptp.so"
)

echo "==> Stripping ARM64 binaries..."
for bin in libpppd.so libxl2tpd.so libcharon.so libswanctl.so libsstpc.so libpptp.so; do
  if [[ -f "${OUT_DIR}/${bin}" ]]; then
    "${STRIP}" "${OUT_DIR}/${bin}"
  fi
done

echo "==> Done! Bundled binaries in ${OUT_DIR}:"
ls -lh "${OUT_DIR}"
