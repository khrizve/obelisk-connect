#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DESKTOP_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
REPO_ROOT="$(cd "${DESKTOP_DIR}/../.." && pwd)"

BUILD_DIR="${DESKTOP_DIR}/build-deb"
PKG_ROOT="${BUILD_DIR}/pkg"
DIST_DIR="${REPO_ROOT}/dist"

if [[ -z "${VERSION:-}" ]]; then
    VERSION="$(sed -nE 's/^[[:space:]]*project\([[:space:]]*obelisk[[:space:]]+VERSION[[:space:]]+([^[:space:]]+).*/\1/p' "${DESKTOP_DIR}/CMakeLists.txt" | head -n1)"
fi
VERSION="${VERSION:-0.1.0}"

ARCH="$(dpkg --print-architecture)"
MAINTAINER="${MAINTAINER:-Obelisk Maintainers <noreply@example.com>}"
DEB_PATH="${DIST_DIR}/obelisk_${VERSION}_${ARCH}.deb"

echo "==> Building Obelisk ${VERSION} (${ARCH}) Release binary..."
cmake -S "${DESKTOP_DIR}" -B "${BUILD_DIR}" -DCMAKE_BUILD_TYPE=Release
cmake --build "${BUILD_DIR}" --target obelisk -j"$(nproc)"

BIN_PATH="${BUILD_DIR}/obelisk"
if [[ ! -x "${BIN_PATH}" ]]; then
    echo "Error: built binary not found at ${BIN_PATH}" >&2
    exit 1
fi

echo "==> Staging .deb filesystem tree..."
rm -rf "${PKG_ROOT}"
mkdir -p \
    "${PKG_ROOT}/DEBIAN" \
    "${PKG_ROOT}/usr/bin" \
    "${PKG_ROOT}/usr/share/applications" \
    "${PKG_ROOT}/usr/share/icons/hicolor/512x512/apps" \
    "${PKG_ROOT}/usr/share/doc/obelisk"

cp "${BIN_PATH}" "${PKG_ROOT}/usr/bin/obelisk"
chmod 0755 "${PKG_ROOT}/usr/bin/obelisk"
if command -v strip >/dev/null 2>&1; then
    strip --strip-unneeded "${PKG_ROOT}/usr/bin/obelisk" || true
fi

cp "${SCRIPT_DIR}/obelisk.desktop" "${PKG_ROOT}/usr/share/applications/obelisk.desktop"
chmod 0644 "${PKG_ROOT}/usr/share/applications/obelisk.desktop"

ICON_SRC="${REPO_ROOT}/android/obelisk/app/src/main/ic_launcher-playstore.png"
if [[ -f "${ICON_SRC}" ]]; then
    cp "${ICON_SRC}" "${PKG_ROOT}/usr/share/icons/hicolor/512x512/apps/obelisk.png"
    chmod 0644 "${PKG_ROOT}/usr/share/icons/hicolor/512x512/apps/obelisk.png"
fi

if [[ -f "${REPO_ROOT}/LICENSE" ]]; then
    cp "${REPO_ROOT}/LICENSE" "${PKG_ROOT}/usr/share/doc/obelisk/copyright"
    chmod 0644 "${PKG_ROOT}/usr/share/doc/obelisk/copyright"
fi

QML_DEPENDS="qml6-module-qtqml, qml6-module-qtqml-models, qml6-module-qtqml-workerscript, qml6-module-qtquick, qml6-module-qtquick-controls, qml6-module-qtquick-templates, qml6-module-qtquick-window, qml6-module-qtquick-layouts, qml6-module-qtcore"

echo "==> Resolving shared library dependencies..."
SHLIB_DEPENDS=""
if command -v dpkg-shlibdeps >/dev/null 2>&1; then
    TMP_DEBIAN="$(mktemp -d)"
    trap 'rm -rf "${TMP_DEBIAN}"' EXIT
    mkdir -p "${TMP_DEBIAN}/debian"
    cat > "${TMP_DEBIAN}/debian/control" <<EOF
Source: obelisk
Section: utils
Priority: optional
Maintainer: ${MAINTAINER}

Package: obelisk
Architecture: ${ARCH}
Description: Private, zero-cloud Android companion
EOF
    RAW_DEPS="$(cd "${TMP_DEBIAN}" && dpkg-shlibdeps -O "${PKG_ROOT}/usr/bin/obelisk" 2>/dev/null | sed -n 's/^shlibs:Depends=//p' || true)"
    SHLIB_DEPENDS="${RAW_DEPS}"
fi

if [[ -n "${SHLIB_DEPENDS}" ]]; then
    ALL_DEPENDS="${SHLIB_DEPENDS}, ${QML_DEPENDS}"
else
    echo "Warning: dpkg-shlibdeps unavailable or returned empty; falling back to QML runtime dependencies only." >&2
    ALL_DEPENDS="${QML_DEPENDS}"
fi

INSTALLED_SIZE="$(du -sk "${PKG_ROOT}" | awk '{print $1}')"

cat > "${PKG_ROOT}/DEBIAN/control" <<EOF
Package: obelisk
Version: ${VERSION}
Section: utils
Priority: optional
Architecture: ${ARCH}
Maintainer: ${MAINTAINER}
Installed-Size: ${INSTALLED_SIZE}
Depends: ${ALL_DEPENDS}
Recommends: notification-daemon | gnome-shell | plasma-workspace
Description: Private, zero-cloud Android phone companion
 Connects your Android phone directly to your desktop over your local network
 (home Wi-Fi, 5 GHz hotspot, or USB tethering) with zero cloud relays.
 Supports hardware H.264 60 fps screen mirroring, high-speed raw TCP file
 transfers, two-way clipboard sync, calling alerts, and notifications.
EOF

cat > "${PKG_ROOT}/DEBIAN/postinst" <<'EOF'
#!/bin/sh
set -e
if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database -q /usr/share/applications || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
    gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi
EOF
chmod 0755 "${PKG_ROOT}/DEBIAN/postinst"

cat > "${PKG_ROOT}/DEBIAN/postrm" <<'EOF'
#!/bin/sh
set -e
if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database -q /usr/share/applications || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
    gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi
EOF
chmod 0755 "${PKG_ROOT}/DEBIAN/postrm"

mkdir -p "${DIST_DIR}"
echo "==> Building package ${DEB_PATH}..."
dpkg-deb --build --root-owner-group "${PKG_ROOT}" "${DEB_PATH}"

echo ""
echo "==> Done: ${DEB_PATH} ($(du -h "${DEB_PATH}" | awk '{print $1}'))"
dpkg-deb --info "${DEB_PATH}"
