#!/usr/bin/env bash
# Builds FFmpeg's audio decoders as static libraries for Media3's FFmpeg audio renderer (app/src/main/cpp/ffmpeg_jni.cc,
# app/src/main/java/androidx/media3/decoder/ffmpeg). Only the formats Android 10 does not decode itself: Dolby (AC-3, E-AC-3,
# TrueHD/MLP), DTS, MPEG-1/2 Layer I/II and ALAC, i.e. the sound of many films and series in MKV/MP4 files from a USB stick.
# Output: app/src/main/cpp/ffmpeg/{include,lib/<abi>/lib{avcodec,avutil,swresample}.a}. Run once before the first build.
#   tools/build-ffmpeg.sh
# Needs: the Android NDK (newest under ~/Android/Sdk/ndk, or ANDROID_NDK_HOME), make. Media3 is written against FFmpeg 6.0
# (decoder_ffmpeg/README.md); 6.1 has the same interfaces and still gets fixes. x86 builds without assembly (no nasm needed): emulator only.
set -euo pipefail

FFMPEG=6.1.7
FFMPEG_SHA256=bda602e66efa78163a8c6d3280b984f75e680d6fe4d521761fa8d72c816e2e08
API=26   # = minSdk
DECODERS=(ac3 eac3 truehd mlp dca mp1 mp2 alac)

ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK=$ROOT/build/ffmpeg
OUT=$ROOT/app/src/main/cpp/ffmpeg
NDK=${ANDROID_NDK_HOME:-$(ls -d "$HOME"/Android/Sdk/ndk/* 2>/dev/null | sort -V | tail -1)}
[ -d "$NDK" ] || { echo "no Android NDK found (set ANDROID_NDK_HOME)"; exit 1; }
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
JOBS=$(nproc)
mkdir -p "$WORK/dl"

[ -f "$WORK/dl/ffmpeg-$FFMPEG.tar.xz" ] || curl -sfL -o "$WORK/dl/ffmpeg-$FFMPEG.tar.xz" "https://ffmpeg.org/releases/ffmpeg-$FFMPEG.tar.xz"
echo "$FFMPEG_SHA256  $WORK/dl/ffmpeg-$FFMPEG.tar.xz" | sha256sum -c --quiet - || { rm -f "$WORK/dl/ffmpeg-$FFMPEG.tar.xz"; echo "checksum mismatch"; exit 1; }
rm -rf "$WORK/src" && mkdir -p "$WORK/src"
tar -xJf "$WORK/dl/ffmpeg-$FFMPEG.tar.xz" -C "$WORK/src" --strip-components=1

COMMON=(--target-os=android --enable-static --disable-shared --disable-doc --disable-programs --disable-everything
        --disable-avdevice --disable-avformat --disable-swscale --disable-postproc --disable-avfilter --disable-symver
        --enable-swresample --disable-v4l2-m2m --disable-vulkan --disable-debug --enable-pic)
for d in "${DECODERS[@]}"; do COMMON+=(--enable-decoder="$d"); done

rm -rf "$OUT" && mkdir -p "$OUT"
for ABI in armeabi-v7a arm64-v8a x86 x86_64; do
    EXTRA=()
    case $ABI in
        armeabi-v7a) TRIPLE=armv7a-linux-androideabi; ARCH=arm;     CPU=armv7-a; EXTRA=(--extra-cflags="-march=armv7-a -mfloat-abi=softfp -mfpu=neon") ;;
        arm64-v8a)   TRIPLE=aarch64-linux-android;    ARCH=aarch64; CPU=armv8-a ;;
        x86)         TRIPLE=i686-linux-android;       ARCH=x86;     CPU=i686;    EXTRA=(--disable-asm) ;;
        x86_64)      TRIPLE=x86_64-linux-android;     ARCH=x86_64;  CPU=x86-64;  EXTRA=(--disable-asm) ;;
    esac
    B=$WORK/build-$ABI; rm -rf "$B" "$WORK/install-$ABI"; mkdir -p "$B"
    (cd "$B" && "$WORK/src/configure" --prefix="$WORK/install-$ABI" --arch=$ARCH --cpu=$CPU \
        --cross-prefix="$TC/$TRIPLE$API-" --cc="$TC/$TRIPLE$API-clang" --cxx="$TC/$TRIPLE$API-clang++" \
        --nm="$TC/llvm-nm" --ar="$TC/llvm-ar" --ranlib="$TC/llvm-ranlib" --strip="$TC/llvm-strip" \
        --extra-cflags="-ffunction-sections -fdata-sections" "${EXTRA[@]}" "${COMMON[@]}" >/dev/null \
        && make -j"$JOBS" >/dev/null && make install >/dev/null)
    mkdir -p "$OUT/lib/$ABI"; cp "$WORK/install-$ABI/lib/"lib{avcodec,avutil,swresample}.a "$OUT/lib/$ABI/"
    echo "built $ABI: $(du -ck "$OUT/lib/$ABI/"*.a | tail -1 | cut -f1) KB (static, before linking)"
done
cp -r "$WORK/install-arm64-v8a/include" "$OUT/include"
cp "$WORK/src/COPYING.LGPLv2.1" "$OUT/COPYING.LGPLv2.1"
echo "FFmpeg $FFMPEG (${DECODERS[*]}) ready in ${OUT#$ROOT/}"
