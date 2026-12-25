#!/usr/bin/env bash
# Builds dav1d (VideoLAN's AV1 decoder) as static libraries for NamiTube's native AV1 renderer (app/src/main/cpp).
# Output: app/src/main/cpp/dav1d/{include,lib/<abi>/libdav1d.a}. Run once before the first build, and again to update dav1d.
#   tools/build-dav1d.sh
# Needs: the Android NDK (newest under ~/Android/Sdk/ndk, or ANDROID_NDK_HOME), python3, ninja. meson is taken from the system
# (as on F-Droid's build server) or, where there is none, downloaded.
# ARM builds use dav1d's hand-written NEON code (selected at run time); x86 builds are plain C (no nasm needed): emulator only.
set -euo pipefail

DAV1D=1.5.5
DAV1D_SHA256=ca96b1d0ba3f01f55de7231d775892b64994ba061aaeeaaa4f662a390b3abf9e
MESON=1.12.1
MESON_SHA256=ab0a6ca09f8ef70c564c8241fb5a23957886a0b53fb58412b5e07eaf07dba743
API=26   # = minSdk

ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK=$ROOT/build/dav1d
OUT=$ROOT/app/src/main/cpp/dav1d
NDK=${ANDROID_NDK_HOME:-$(ls -d "$HOME"/Android/Sdk/ndk/* 2>/dev/null | sort -V | tail -1)}
[ -d "$NDK" ] || { echo "no Android NDK found (set ANDROID_NDK_HOME)"; exit 1; }
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
mkdir -p "$WORK/dl"

fetch() {   # url file sha256
    [ -f "$WORK/dl/$2" ] || curl -sfL -o "$WORK/dl/$2" "$1"
    echo "$3  $WORK/dl/$2" | sha256sum -c --quiet - || { rm -f "$WORK/dl/$2"; echo "checksum mismatch: $2"; exit 1; }
}
fetch "https://downloads.videolan.org/pub/videolan/dav1d/$DAV1D/dav1d-$DAV1D.tar.xz" "dav1d-$DAV1D.tar.xz" "$DAV1D_SHA256"
rm -rf "$WORK/src" "$WORK/meson" && mkdir -p "$WORK/src" "$WORK/meson"
tar -xJf "$WORK/dl/dav1d-$DAV1D.tar.xz" -C "$WORK/src" --strip-components=1
if command -v meson >/dev/null; then
    MESONCMD=(meson)
else
    fetch "https://github.com/mesonbuild/meson/releases/download/$MESON/meson-$MESON.tar.gz" "meson-$MESON.tar.gz" "$MESON_SHA256"
    tar -xzf "$WORK/dl/meson-$MESON.tar.gz" -C "$WORK/meson" --strip-components=1
    MESONCMD=(python3 -I "$WORK/meson/meson.py")
fi

rm -rf "$OUT" && mkdir -p "$OUT/include"
for ABI in armeabi-v7a arm64-v8a x86 x86_64; do
    case $ABI in
        armeabi-v7a) TRIPLE=armv7a-linux-androideabi; FAMILY=arm;     CPU=armv7;   ASM=true ;;
        arm64-v8a)   TRIPLE=aarch64-linux-android;    FAMILY=aarch64; CPU=armv8;   ASM=true ;;
        x86)         TRIPLE=i686-linux-android;       FAMILY=x86;     CPU=i686;    ASM=false ;;
        x86_64)      TRIPLE=x86_64-linux-android;     FAMILY=x86_64;  CPU=x86_64;  ASM=false ;;
    esac
    cat > "$WORK/cross-$ABI.txt" <<EOF
[binaries]
c = '$TC/$TRIPLE$API-clang'
ar = '$TC/llvm-ar'
strip = '$TC/llvm-strip'
[host_machine]
system = 'android'
cpu_family = '$FAMILY'
cpu = '$CPU'
endian = 'little'
EOF
    B=$WORK/build-$ABI; rm -rf "$B"
    # 8-bit only: YouTube's AV1 is 8-bit except HDR videos, which the planner leaves to hardware decoders
    "${MESONCMD[@]}" setup "$B" "$WORK/src" --cross-file "$WORK/cross-$ABI.txt" --buildtype=release -Db_ndebug=true \
        -Ddefault_library=static -Dbitdepths=8 -Denable_asm=$ASM -Denable_tools=false -Denable_tests=false \
        -Denable_examples=false -Dlogging=false -Dc_args="-fPIC -ffunction-sections -fdata-sections" >/dev/null
    ninja -C "$B" >/dev/null
    mkdir -p "$OUT/lib/$ABI"; cp "$B/src/libdav1d.a" "$OUT/lib/$ABI/"
    echo "built $ABI: $(du -k "$OUT/lib/$ABI/libdav1d.a" | cut -f1) KB (static, before linking)"
done
cp "$WORK/src/include/dav1d/"*.h "$OUT/include/" && mkdir -p "$OUT/include/dav1d" && mv "$OUT/include/"*.h "$OUT/include/dav1d/"
cp "$WORK/src/COPYING" "$OUT/COPYING"
echo "dav1d $DAV1D ready in ${OUT#$ROOT/}"
