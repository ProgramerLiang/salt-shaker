#!/usr/bin/env bash
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Corripo
#
# Build a type-2 AppImage from the Compose/jpackage app-image without appimagetool.
#
# Why not appimagetool: Compose 1.12.2 maps TargetFormat.AppImage onto `jpackage --app-image`,
# so `./gradlew :app:packageAppImage` only writes app/build/compose/binaries/main/app and never
# emits a .AppImage. appimagetool is not installed on the build machines either, so this script
# reproduces the release recipe by hand:
#
#   1. assemble an AppDir (AppRun + .desktop + icon + the jpackage app-image under usr/share)
#   2. mksquashfs -comp gzip -b 131072 -all-root   (same flags as the 0.2.6 release artifact)
#   3. prepend the official AppImage type-2 runtime -> <name>.AppImage
#
# usage: build-appimage.sh [app-image-dir] [output.AppImage] [version]
#   defaults: app/build/compose/binaries/main/app/salt-shaker
#             app/build/compose/binaries/main/appimage/salt-shaker-<version>-x86_64.AppImage
#             <version> read from app/build.gradle.kts
# Requires only: mksquashfs (squashfs-tools), curl, sha256sum.
# The runtime is a pinned upstream release asset (not the moving `continuous` tag) so the same
# input yields the same runtime; override with APPIMAGE_RUNTIME_URL / APPIMAGE_RUNTIME_SHA256 and
# a pre-seeded APPIMAGE_RUNTIME (or the ~/.cache download) for offline builds.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
APP_IMAGE="${1:-$ROOT_DIR/app/build/compose/binaries/main/app/salt-shaker}"
VERSION="${3:-$(sed -n 's/^version = "\(.*\)"$/\1/p' "$ROOT_DIR/app/build.gradle.kts" | head -n 1)}"
[ -n "$VERSION" ] || { echo "cannot determine version; pass it as the 3rd argument" >&2; exit 1; }
OUTPUT="${2:-$ROOT_DIR/app/build/compose/binaries/main/appimage/salt-shaker-${VERSION}-x86_64.AppImage}"

[ -d "$APP_IMAGE" ] || { echo "missing app image: $APP_IMAGE" >&2; exit 1; }
for tool in mksquashfs curl sha256sum; do
  command -v "$tool" >/dev/null || { echo "missing tool: $tool (install squashfs-tools / curl)" >&2; exit 1; }
done

RUNTIME_URL="${APPIMAGE_RUNTIME_URL:-https://github.com/AppImage/type2-runtime/releases/download/20251108/runtime-x86_64}"
RUNTIME_SHA256="${APPIMAGE_RUNTIME_SHA256:-2fca8b443c92510f1483a883f60061ad09b46b978b2631c807cd873a47ec260d}"
CACHE_DIR="${XDG_CACHE_HOME:-$HOME/.cache}/salt-shaker"
RUNTIME="${APPIMAGE_RUNTIME:-$CACHE_DIR/appimage-runtime-x86_64}"

# --- runtime: reuse the cached copy when its checksum still matches, otherwise (re)download ---
if [ -f "$RUNTIME" ] && [ "$(sha256sum "$RUNTIME" | cut -d' ' -f1)" = "$RUNTIME_SHA256" ]; then
  echo "using cached runtime: $RUNTIME"
else
  mkdir -p "$(dirname "$RUNTIME")"
  tmp_runtime="$RUNTIME.download"
  echo "downloading runtime: $RUNTIME_URL"
  curl -fL --retry 3 --retry-delay 2 -o "$tmp_runtime" "$RUNTIME_URL"
  actual="$(sha256sum "$tmp_runtime" | cut -d' ' -f1)"
  if [ "$actual" != "$RUNTIME_SHA256" ]; then
    rm -f "$tmp_runtime"
    echo "runtime checksum mismatch: expected $RUNTIME_SHA256, got $actual" >&2
    exit 1
  fi
  mv "$tmp_runtime" "$RUNTIME"
fi
# `head` in a pipeline would trip pipefail on SIGPIPE, so compare in a command substitution.
[ "$(head -c 4 "$RUNTIME")" = "$(printf '\177ELF')" ] || { echo "runtime is not an ELF: $RUNTIME" >&2; exit 1; }

# --- AppDir: staged inside the build tree (disk), removed on exit ---
OUTPUT_DIR="$(dirname "$OUTPUT")"
mkdir -p "$OUTPUT_DIR"
WORK="$(mktemp -d "$OUTPUT_DIR/.appimage-build.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT
APPDIR="$WORK/AppDir"
INSTALL="$APPDIR/usr/share/salt-shaker"
mkdir -p "$INSTALL" "$APPDIR/usr/share/applications"
cp -a "$APP_IMAGE/." "$INSTALL/"

cat > "$APPDIR/AppRun" <<'APPRUN'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
export LD_LIBRARY_PATH="$HERE/usr/share/salt-shaker/lib/runtime/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
export SKIKO_LIBRARY_PATH="$HERE/usr/share/salt-shaker/lib"
exec "$HERE/usr/share/salt-shaker/bin/salt-shaker" "$@"
APPRUN
chmod 755 "$APPDIR/AppRun"

cat > "$APPDIR/salt-shaker.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=椒盐罐
Name[en]=Salt Shaker
GenericName=Music Player
Comment=椒盐音乐（Salt Player）的 Linux 社区衍生版
Exec=salt-shaker %F
Icon=salt-shaker
Terminal=false
Categories=AudioVideo;Audio;Player;
MimeType=audio/mpeg;audio/flac;audio/ogg;audio/opus;audio/x-wav;audio/mp4;
StartupNotify=true
StartupWMClass=com-saltplayer-MainKt
X-AppImage-Version=$VERSION
DESKTOP
chmod 644 "$APPDIR/salt-shaker.desktop"
cp -f "$APPDIR/salt-shaker.desktop" "$APPDIR/usr/share/applications/salt-shaker.desktop"

install -Dm644 "$ROOT_DIR/icons/icon.png" "$APPDIR/salt-shaker.png"
ln -sfn salt-shaker.png "$APPDIR/.DirIcon"
install -Dm644 "$ROOT_DIR/icons/hicolor/512x512/apps/salt-shaker.png" \
  "$APPDIR/usr/share/icons/hicolor/512x512/apps/salt-shaker.png"
install -Dm644 "$ROOT_DIR/icons/salt-shaker.svg" \
  "$APPDIR/usr/share/icons/hicolor/scalable/apps/salt-shaker.svg"

# --- squashfs payload: gzip + 128 KiB blocks + root-owned, as in the 0.2.6 artifact ---
SQUASHFS="$WORK/payload.squashfs"
mksquashfs "$APPDIR" "$SQUASHFS" -noappend -comp gzip -b 131072 -all-root -no-progress >/dev/null

# --- AppImage = runtime || squashfs ---
rm -f "$OUTPUT"
cat "$RUNTIME" "$SQUASHFS" > "$OUTPUT"
chmod 755 "$OUTPUT"

echo "wrote $OUTPUT ($(stat -c%s "$OUTPUT") bytes, version $VERSION)"
