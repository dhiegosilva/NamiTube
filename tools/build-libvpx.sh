#!/usr/bin/env bash
# Builds libvpx's VP9 decoder as a static library for Media3's libvpx renderer (app/src/main/cpp/vpx_jni.cc,
# app/src/main/java/androidx/media3/decoder/vp9). Android 10 decodes VP9 in software with libvpx 1.8 (2019); this one is newer
# and runs with row-based multithreading, which spreads one frame over all cores.
# Output: app/src/main/cpp/libvpx/{include/vpx,lib/<abi>/libvpx.a}. Run once before the first build.
#   tools/build-libvpx.sh
# Needs: the Android NDK (newest under ~/Android/Sdk/ndk, or ANDROID_NDK_HOME), make, perl. Newer than the version Media3's
# decoder_vp9/README.md names, for its decoder fixes. ARM: NEON intrinsics, plus the hand-written NEON assembly on 32-bit; x86: plain C (no nasm needed), emulator only.
set -euo pipefail

LIBVPX=1.17.0
LIBVPX_SHA256=1020f184046187baa2985dbde38e0691f49c44088bca7a1842b0236c6081dc0a
API=26   # = minSdk

ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK=$ROOT/build/libvpx
OUT=$ROOT/app/src/main/cpp/libvpx
NDK=${ANDROID_NDK_HOME:-$(ls -d "$HOME"/Android/Sdk/ndk/* 2>/dev/null | sort -V | tail -1)}
[ -d "$NDK" ] || { echo "no Android NDK found (set ANDROID_NDK_HOME)"; exit 1; }
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
JOBS=$(nproc)
mkdir -p "$WORK/dl"

[ -f "$WORK/dl/libvpx-$LIBVPX.tar.gz" ] || curl -sfL -o "$WORK/dl/libvpx-$LIBVPX.tar.gz" "https://github.com/webmproject/libvpx/archive/refs/tags/v$LIBVPX.tar.gz"
echo "$LIBVPX_SHA256  $WORK/dl/libvpx-$LIBVPX.tar.gz" | sha256sum -c --quiet - || { rm -f "$WORK/dl/libvpx-$LIBVPX.tar.gz"; echo "checksum mismatch"; exit 1; }
rm -rf "$WORK/src" && mkdir -p "$WORK/src"
tar -xzf "$WORK/dl/libvpx-$LIBVPX.tar.gz" -C "$WORK/src" --strip-components=1

COMMON=(--disable-examples --disable-docs --disable-tools --disable-unit-tests --enable-realtime-only --disable-vp8
        --disable-vp9-encoder --disable-webm-io --disable-libyuv --enable-pic --disable-debug)

rm -rf "$OUT" && mkdir -p "$OUT"
for ABI in armeabi-v7a arm64-v8a x86 x86_64; do
    ASM=   # only 32-bit ARM has hand-written assembly here; the NDK's clang assembles it (default would be the host's "as")
    case $ABI in
        armeabi-v7a) TRIPLE=armv7a-linux-androideabi; TARGET=(--target=armv7-android-gcc --enable-neon); ASM="$TC/armv7a-linux-androideabi$API-clang -c" ;;
        arm64-v8a)   TRIPLE=aarch64-linux-android;    TARGET=(--target=arm64-android-gcc --enable-neon) ;;
        x86)         TRIPLE=i686-linux-android;       TARGET=(--target=generic-gnu) ;;
        x86_64)      TRIPLE=x86_64-linux-android;     TARGET=(--target=generic-gnu) ;;
    esac
    B=$WORK/build-$ABI; rm -rf "$B" "$WORK/install-$ABI"; mkdir -p "$B"
    (cd "$B" && CC="$TC/$TRIPLE$API-clang" CXX="$TC/$TRIPLE$API-clang++" LD="$TC/$TRIPLE$API-clang" AR="$TC/llvm-ar" \
        NM="$TC/llvm-nm" AS="${ASM:-$TC/$TRIPLE$API-clang}" STRIP="$TC/llvm-strip" RANLIB="$TC/llvm-ranlib" CROSS="" \
        CFLAGS="-ffunction-sections -fdata-sections" CXXFLAGS="-ffunction-sections -fdata-sections" \
        "$WORK/src/configure" --prefix="$WORK/install-$ABI" "${TARGET[@]}" "${COMMON[@]}" >/dev/null \
        && make -j"$JOBS" >/dev/null && make install >/dev/null)
    mkdir -p "$OUT/lib/$ABI"; cp "$WORK/install-$ABI/lib/libvpx.a" "$OUT/lib/$ABI/"
    echo "built $ABI: $(du -k "$OUT/lib/$ABI/libvpx.a" | cut -f1) KB (static, before linking)"
done
cp -r "$WORK/install-arm64-v8a/include" "$OUT/include"
cp "$WORK/src/LICENSE" "$OUT/LICENSE"
echo "libvpx $LIBVPX ready in ${OUT#$ROOT/}"
