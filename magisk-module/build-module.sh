#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
APK="${1:-$HERE/../app/build/outputs/apk/release/app-release.apk}"
OUT="${2:-$HERE/MaterialLauncherKyy-root-anim.zip}"
case "$OUT" in /*) ;; *) OUT="$PWD/$OUT" ;; esac
mkdir -p "$(dirname "$OUT")"
[ -f "$APK" ] || { echo "APK not found: $APK" >&2; exit 1; }
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
cp -a "$HERE"/. "$TMP"/
rm -f "$TMP/MaterialLauncherKyy-root-anim.zip" "$TMP/build-module.sh"
mkdir -p "$TMP/system/priv-app/MaterialLauncherKyy"
cp "$APK" "$TMP/system/priv-app/MaterialLauncherKyy/MaterialLauncherKyy.apk"
( cd "$TMP" && zip -q -r -9 "$OUT" . )
echo "Built: $OUT"
