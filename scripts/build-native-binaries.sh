#!/usr/bin/env bash
set -euo pipefail

# Reproducible ARM64 (aarch64-linux-android) cross-compilation pipeline for Tunnel Gum's
# native VPN daemons: pppd, xl2tpd, strongSwan (charon + swanctl), sstpc, and pptp.
#
# Tested with Android NDK r27c (27.2.12479018) on Linux x86_64 -> Android API 31+ arm64-v8a.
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
  echo "Install Android NDK (r27c recommended) via sdkmanager:"
  echo "  sdkmanager \"ndk;27.2.12479018\""
  echo "Then re-run:"
  echo "  ANDROID_NDK_HOME=\$HOME/Android/Sdk/ndk/27.2.12479018 ./scripts/build-native-binaries.sh"
  exit 1
fi

export ANDROID_NDK_HOME="${NDK_HOME}"
export ANDROID_NDK_ROOT="${NDK_HOME}"

HOST_TAG="$(ls "${NDK_HOME}/toolchains/llvm/prebuilt" | head -n 1)"
TOOLCHAIN="${NDK_HOME}/toolchains/llvm/prebuilt/${HOST_TAG}"
export PATH="${TOOLCHAIN}/bin:${PATH}"
TARGET="aarch64-linux-android"

export CC="${TARGET}${API_LEVEL}-clang"
export CXX="${TARGET}${API_LEVEL}-clang++"
export AR="llvm-ar"
export RANLIB="llvm-ranlib"
export STRIP="llvm-strip"
export LD="ld.lld"
export PKG_CONFIG_PATH="${STAGE_DIR}/lib/pkgconfig"

mkdir -p "${BUILD_DIR}/src" "${STAGE_DIR}" "${OUT_DIR}"

# Android Bionic compatibility shim for legacy POSIX macros used by xl2tpd, pptp, pppd, sstpc
cat > "${BUILD_DIR}/android_compat.h" << 'EOF'
#ifndef TUNNELGUM_ANDROID_COMPAT_H
#define TUNNELGUM_ANDROID_COMPAT_H
#include <string.h>
#include <strings.h>
#include <sys/select.h>
#ifndef bzero
#define bzero(b, len) (memset((b), '\0', (len)), (void)0)
#endif
#ifndef bcopy
#define bcopy(s, d, n) (memmove((d), (s), (n)), (void)0)
#endif
#ifndef bcmp
#define bcmp(a, b, n) memcmp((a), (b), (n))
#endif
#ifndef index
#define index(s, c) strchr((s), (c))
#endif
#ifndef rindex
#define rindex(s, c) strrchr((s), (c))
#endif
#ifndef _PATH_LOG
#define _PATH_LOG "/dev/log"
#endif
#ifndef _PATH_TMP
#define _PATH_TMP "/data/local/tmp"
#endif
#endif
EOF

COMPAT_CFLAGS="-O2 -fPIE -I${STAGE_DIR}/include -include ${BUILD_DIR}/android_compat.h"
BASE_CFLAGS="-O2 -fPIE -I${STAGE_DIR}/include"
BASE_LDFLAGS="-pie -Wl,-z,max-page-size=16384 -L${STAGE_DIR}/lib"

echo "==> Toolchain: ${TOOLCHAIN}/bin/${CC}"
echo "==> Stage dir: ${STAGE_DIR}"
echo "==> Output dir: ${OUT_DIR}"

OPENSSL_VER="3.3.2"
LIBEVENT_VER="2.1.12-stable"
PPP_VER="2.5.1"
XL2TPD_VER="1.3.18"
STRONGSWAN_VER="5.9.14"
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

echo "==> Step 1/7: OpenSSL ${OPENSSL_VER} (static dependency for strongSwan & sstpc)"
fetch_tarball "openssl" "https://github.com/openssl/openssl/releases/download/openssl-${OPENSSL_VER}/openssl-${OPENSSL_VER}.tar.gz"
(
  cd "${BUILD_DIR}/src/openssl"
  ./Configure android-arm64 -D__ANDROID_API__="${API_LEVEL}" \
    no-shared no-tests --prefix="${STAGE_DIR}"
  make -j"$(nproc)" build_libs
  make install_dev
)

echo "==> Step 2/7: libevent ${LIBEVENT_VER} (static dependency for sstpc)"
fetch_tarball "libevent" "https://github.com/libevent/libevent/releases/download/release-${LIBEVENT_VER}/libevent-${LIBEVENT_VER}.tar.gz"
(
  cd "${BUILD_DIR}/src/libevent"
  CFLAGS="${BASE_CFLAGS}" LDFLAGS="-L${STAGE_DIR}/lib" \
    ./configure --host="${TARGET}" --prefix="${STAGE_DIR}" \
    --disable-shared --enable-static --disable-samples --disable-libevent-regress --disable-openssl
  make -j"$(nproc)"
  make install
)

echo "==> Step 3/7: pppd ${PPP_VER} (built-in MS-CHAPv2/MPPE crypto)"
fetch_tarball "ppp" "https://download.samba.org/pub/ppp/ppp-${PPP_VER}.tar.gz"
python3 - "${BUILD_DIR}/src/ppp/pppd/sys-linux.c" "${BUILD_DIR}/src/ppp/pppd/crypto.c" << 'PYEOF'
import sys
p1, p2 = sys.argv[1], sys.argv[2]
text = open(p1).read()
if "TUNNELGUM_ANDROID_IN6_IFREQ" not in text:
    old = "struct in6_ifreq {\n    struct in6_addr ifr6_addr;\n    __u32 ifr6_prefixlen;\n    unsigned int ifr6_ifindex;\n};"
    new = "#ifndef __ANDROID__ /* TUNNELGUM_ANDROID_IN6_IFREQ */\n" + old + "\n#endif"
    open(p1, "w").write(text.replace(old, new, 1))
c2 = open(p2).read()
old2 = "#if OPENSSL_VERSION_NUMBER < 0x10100000L"
new2 = "#if defined(OPENSSL_VERSION_NUMBER) && OPENSSL_VERSION_NUMBER < 0x10100000L"
if old2 in c2:
    open(p2, "w").write(c2.replace(old2, new2, 1))
PYEOF
(
  cd "${BUILD_DIR}/src/ppp"
  ./configure --host="${TARGET}" --prefix="${STAGE_DIR}" \
    --without-openssl \
    --disable-systemd --disable-multilink --disable-cbcp --disable-eaptls --disable-peap \
    --with-runtime-dir=/data/local/tmp --with-logfile-dir=/data/local/tmp \
    CFLAGS="${COMPAT_CFLAGS}" LDFLAGS="${BASE_LDFLAGS}"
  make -j"$(nproc)" -C pppd pppd
  cp pppd/pppd "${OUT_DIR}/libpppd.so"
  "${CC}" -O2 -fPIC -shared \
    -I"${BUILD_DIR}/src/ppp" -I"${BUILD_DIR}/src/ppp/pppd" \
    -DHAVE_CONFIG_H \
    pppd/plugins/pppol2tp/pppol2tp.c \
    -Wl,--allow-shlib-undefined -Wl,-z,max-page-size=16384 \
    -o "${OUT_DIR}/libpppol2tp.so"
)

echo "==> Step 4/7: xl2tpd ${XL2TPD_VER} (with PPPD_PATH + PPPOL2TP_PLUGIN_PATH override support)"
fetch_tarball "xl2tpd" "https://github.com/xelerance/xl2tpd/archive/refs/tags/v${XL2TPD_VER}.tar.gz"
python3 - "${BUILD_DIR}/src/xl2tpd/xl2tpd.c" "${BUILD_DIR}/src/xl2tpd/network.c" << 'PYEOF'
import sys
p, p2 = sys.argv[1], sys.argv[2]
s = open(p).read()
if "TUNNELGUM_PPPD_PATH" not in s:
    s = s.replace(
        "    stropt[0] = strdup (PPPD);",
        '    const char *pppd_bin = getenv("PPPD_PATH") ? getenv("PPPD_PATH") : PPPD; /* TUNNELGUM_PPPD_PATH */\n    stropt[0] = strdup (pppd_bin);',
        1,
    )
    s = s.replace("        execv (PPPD, stropt);", "        execv (pppd_bin, stropt);", 1)
if "TUNNELGUM_PPPOL2TP_PLUGIN" not in s:
    s = s.replace(
        '       stropt[pos++] = strdup ("pppol2tp.so");',
        '       const char *l2tp_plugin = getenv("PPPOL2TP_PLUGIN_PATH") ? getenv("PPPOL2TP_PLUGIN_PATH") : "pppol2tp.so"; /* TUNNELGUM_PPPOL2TP_PLUGIN */\n       stropt[pos++] = strdup (l2tp_plugin);',
        1,
    )
open(p, "w").write(s)
s2 = open(p2).read()
if "TUNNELGUM_ANDROID_NO_PKTINFO" not in s2:
    s2 = s2.replace(
        "#ifdef LINUX\n    if (t->my_addr.ipi_addr.s_addr){",
        "#if defined(LINUX) && !defined(__ANDROID__) /* TUNNELGUM_ANDROID_NO_PKTINFO */\n    if (t->my_addr.ipi_addr.s_addr){",
        1,
    )
    open(p2, "w").write(s2)
PYEOF
(
  cd "${BUILD_DIR}/src/xl2tpd"
  make clean >/dev/null 2>&1 || true
  make CC="${CC}" CFLAGS="${COMPAT_CFLAGS} -DLINUX -DSANITY -DUSE_KERNEL -DTRUST_PPPD_TO_DIE" LDFLAGS="${BASE_LDFLAGS}" xl2tpd
  cp xl2tpd "${OUT_DIR}/libxl2tpd.so"
)

echo "==> Step 5/7: strongSwan ${STRONGSWAN_VER} (charon + swanctl with IKEv1/PSK)"
fetch_tarball "strongswan" "https://download.strongswan.org/strongswan-${STRONGSWAN_VER}.tar.gz"
printf '#include_next <linux/udp.h>\n' > "${BUILD_DIR}/src/strongswan/src/include/linux/udp.h"
(
  cd "${BUILD_DIR}/src/strongswan"
  ./configure --host="${TARGET}" --prefix="${STAGE_DIR}" \
    --with-piddir=/data/local/tmp \
    --enable-monolithic --disable-shared --enable-static \
    --enable-ikev1 --enable-ikev2 --enable-openssl --enable-vici --enable-swanctl \
    --enable-kernel-netlink --enable-socket-default \
    --enable-nonce --enable-random --enable-pem --enable-pkcs1 --enable-x509 --enable-pubkey --enable-constraints --enable-revocation \
    --disable-gmp --disable-stroke --disable-scripts --disable-pki --disable-updown --disable-resolve \
    CFLAGS="${BASE_CFLAGS}" LDFLAGS="${BASE_LDFLAGS}" LIBS="-lcrypto"
  make -j"$(nproc)"
  cp src/charon/charon "${OUT_DIR}/libcharon.so"
  cp src/swanctl/swanctl "${OUT_DIR}/libswanctl.so"
)

echo "==> Step 6/7: sstp-client (Android system CA path + PPPD_PATH override)"
fetch_tarball "sstp-client" "https://gitlab.com/sstp-project/sstp-client/-/archive/master/sstp-client-master.tar.gz"
python3 - "${BUILD_DIR}/src/sstp-client/src/sstp-pppd.c" << 'PYEOF'
import sys
p = sys.argv[1]
s = open(p).read()
if "TUNNELGUM_PPPD_PATH" not in s:
    s = s.replace(
        'sstp_pppd_add_arg(&args, &argc, "/usr/sbin/pppd")',
        'sstp_pppd_add_arg(&args, &argc, getenv("PPPD_PATH") ? getenv("PPPD_PATH") : "/usr/sbin/pppd") /* TUNNELGUM_PPPD_PATH */',
        1,
    )
    open(p, "w").write(s)
PYEOF
(
  cd "${BUILD_DIR}/src/sstp-client"
  if [[ ! -f configure ]]; then
    autoreconf -fi
  fi
  ./configure --host="${TARGET}" --prefix="${STAGE_DIR}" \
    --disable-shared --enable-static --disable-ppp-plugin \
    --with-runtime-dir=/data/local/tmp \
    --with-system-ca-path=/system/etc/security/cacerts \
    CFLAGS="${COMPAT_CFLAGS}" LDFLAGS="${BASE_LDFLAGS}" LIBS="-levent -lssl -lcrypto"
  make -j"$(nproc)" -C src/libsstp-log
  make -j"$(nproc)" -C src/libsstp-compat
  make -j"$(nproc)" -C src/libsstp-api
  make -j"$(nproc)" -C src sstpc
  cp src/sstpc "${OUT_DIR}/libsstpc.so"
)

echo "==> Step 7/7: pptpclient ${PPTP_VER}"
fetch_tarball "pptp" "https://downloads.sourceforge.net/project/pptpclient/pptp/pptp-${PPTP_VER}/pptp-${PPTP_VER}.tar.gz"
(
  cd "${BUILD_DIR}/src/pptp"
  make clean >/dev/null 2>&1 || true
  make CC="${CC}" CFLAGS="${COMPAT_CFLAGS} -Wall" LDFLAGS="${BASE_LDFLAGS}" LIBS="" pptp
  cp pptp "${OUT_DIR}/libpptp.so"
)

echo "==> Stripping ARM64 binaries..."
for bin in libpppd.so libpppol2tp.so libxl2tpd.so libcharon.so libswanctl.so libsstpc.so libpptp.so; do
  "${STRIP}" "${OUT_DIR}/${bin}"
done

echo "==> Done! Bundled binaries in ${OUT_DIR}:"
ls -lh "${OUT_DIR}"/*.so
