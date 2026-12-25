#!/usr/bin/env bash
# Builds projectM (the native MilkDrop engine, LGPL 2.1) for NamiTube's MilkDrop visualizer (app/src/main/cpp/milkdrop_jni.cc,
# ui/MilkdropView.kt): OpenGL ES 3, no WebView. A shared library (libprojectM-4.so), so it can be swapped as the LGPL asks.
# Output: app/src/main/cpp/projectm/{include/projectM-4,lib/<abi>/libprojectM-4.so}. Run once before the first build.
#   tools/build-projectm.sh
# Needs: the Android NDK (newest under ~/Android/Sdk/ndk, or ANDROID_NDK_HOME), cmake >= 3.21, ninja.
set -euo pipefail

PROJECTM=4.1.8
PROJECTM_SHA256=f72135e8b8e5fd807f908537255b41ac7ba4830309265e830cb756535487239e
API=26   # = minSdk

ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK=$ROOT/build/projectm
OUT=$ROOT/app/src/main/cpp/projectm
NDK=${ANDROID_NDK_HOME:-$(ls -d "$HOME"/Android/Sdk/ndk/* 2>/dev/null | sort -V | tail -1)}
[ -d "$NDK" ] || { echo "no Android NDK found (set ANDROID_NDK_HOME)"; exit 1; }
mkdir -p "$WORK/dl"

F=libprojectM-$PROJECTM.tar.gz
[ -f "$WORK/dl/$F" ] || curl -sfL -o "$WORK/dl/$F" "https://github.com/projectM-visualizer/projectm/releases/download/v$PROJECTM/$F"
echo "$PROJECTM_SHA256  $WORK/dl/$F" | sha256sum -c --quiet - || { rm -f "$WORK/dl/$F"; echo "checksum mismatch"; exit 1; }
rm -rf "$WORK/src" && mkdir -p "$WORK/src"
tar -xzf "$WORK/dl/$F" -C "$WORK/src" --strip-components=1

rm -rf "$OUT" && mkdir -p "$OUT"
for ABI in armeabi-v7a arm64-v8a x86 x86_64; do
    B=$WORK/build-$ABI; rm -rf "$B" "$WORK/install-$ABI"
    cmake -S "$WORK/src" -B "$B" -G Ninja -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI=$ABI -DANDROID_PLATFORM=android-$API -DANDROID_STL=c++_shared -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_INSTALL_PREFIX="$WORK/install-$ABI" -DBUILD_SHARED_LIBS=ON -DENABLE_GLES=ON -DENABLE_PLAYLIST=OFF \
        -DENABLE_SYSTEM_PROJECTM_EVAL=OFF -DENABLE_SYSTEM_GLM=OFF -DENABLE_SDL_UI=OFF -DBUILD_TESTING=OFF -DBUILD_DOCS=OFF \
        -DENABLE_DEBUG_POSTFIX=OFF -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-z,max-page-size=16384 -Wl,--gc-sections" \
        -DCMAKE_CXX_FLAGS="-ffunction-sections -fdata-sections" -DCMAKE_C_FLAGS="-ffunction-sections -fdata-sections" >/dev/null
    cmake --build "$B" >/dev/null
    cmake --install "$B" >/dev/null
    mkdir -p "$OUT/lib/$ABI"
    "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded -o "$OUT/lib/$ABI/libprojectM-4.so" \
        "$(find "$WORK/install-$ABI" -name 'libprojectM-4.so' | head -1)"
    echo "built $ABI: $(du -k "$OUT/lib/$ABI/libprojectM-4.so" | cut -f1) KB"
done
cp -r "$WORK/install-arm64-v8a/include" "$OUT/include"
cp "$WORK/src/COPYING" "$OUT/COPYING"
echo "projectM $PROJECTM ready in ${OUT#$ROOT/}"
