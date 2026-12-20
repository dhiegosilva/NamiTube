#!/usr/bin/env bash
# Installs the YourTube APK that fits a device over adb: asks the device for its CPU types and takes the smallest matching APK
# (arm64-v8a, armeabi-v7a, x86_64, x86), else the universal one.
#
#   tools/install.sh                     newest GitHub release, the only connected device
#   tools/install.sh -s 192.168.0.5:5555 v0.2.0
#   tools/install.sh --local             the APKs of the last local build (./gradlew :app:assembleRelease -PsplitApks)
#
# Releases of a private repository need the GitHub CLI signed in (gh auth login).
set -euo pipefail
cd "$(dirname "$0")/.."
serial=""; tag=""; local=""
while [ $# -gt 0 ]; do
  case "$1" in
    -s) serial=$2; shift 2 ;;
    --local) local=yes; shift ;;
    -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
    *) tag=$1; shift ;;
  esac
done
[ -n "$serial" ] && export ANDROID_SERIAL=$serial
[ "$(adb devices | awk 'NR > 1 && $2 == "device"' | wc -l)" -gt 1 ] && [ -z "${ANDROID_SERIAL:-}" ] && { echo "Several devices: pick one with -s <serial>"; adb devices; exit 1; }

abis=$(adb shell getprop ro.product.cpu.abilist | tr -d '\r')
[ -z "$abis" ] && abis=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')
echo "Device: $(adb shell getprop ro.product.model | tr -d '\r'), CPU types: $abis"

if [ -n "$local" ]; then
  dir=app/build/outputs/apk/release
  pick() { [ -f "$dir/app-$1-release.apk" ] && echo "$dir/app-$1-release.apk"; }
else
  dir=$(mktemp -d); trap 'rm -rf "$dir"' EXIT
  repo=$(git remote get-url origin | sed -E 's#(git@github.com:|https://github.com/)##; s#\.git$##')
  gh release download ${tag:+"$tag"} -R "$repo" -D "$dir" -p "*.apk" -p "SHA256SUMS.txt"
  (cd "$dir" && sha256sum -c --quiet SHA256SUMS.txt) || { echo "Checksums don't match"; exit 1; }
  pick() { ls "$dir"/YourTube-*-"$1".apk 2>/dev/null | head -1; }
fi

apk=""
for abi in ${abis//,/ }; do
  case "$abi" in arm64-v8a|armeabi-v7a|x86_64|x86) apk=$(pick "$abi") && [ -n "$apk" ] && break ;; esac
done
[ -z "$apk" ] && apk=$(pick universal)
[ -z "$apk" ] && { echo "No APK found in $dir"; exit 1; }
echo "Installing $(basename "$apk") ($(du -h "$apk" | cut -f1))"
adb install -r "$apk"
