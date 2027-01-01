#!/usr/bin/env bash
# Builds libffmpegJNI.so into app/src/main/jniLibs: one small FFmpeg holding only what Marquee uses.
#   - decoders: dca (DTS, DTS-HD) and truehd (TrueHD, Atmos), read by Media3's FFmpeg extension (ffmpeg_jni.cc)
#   - video decoders: h264 and hevc, one keyframe at a time for the scrub pictures (vdec_jni.c), used only when the
#     TV's own video decoders cannot make them
#   - encoder: ac3 (the live Dolby Digital 5.1 encoder, ac3enc_jni.c)
#   - swresample (the extension converts the decoded sound to 16-bit with it)
# Every other format plays on the TV's own decoders, so nothing else is built in.
# Needs the Android NDK: ANDROID_NDK_LATEST_HOME (GitHub runners) or ANDROID_NDK_HOME.
# ABIS picks the processors (default: the two ARM ones the release ships; add x86 x86_64 for the emulator).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
APP="$HERE/../../app"
NDK="${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}"
[ -d "$NDK" ] || { echo "no NDK"; exit 1; }
VER=6.1.2
API=24
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
WORK="${FFMPEG_WORK:-$HERE/.work}"
ABIS="${ABIS:-armeabi-v7a arm64-v8a}"
mkdir -p "$WORK"
cd "$WORK"
[ -d "ffmpeg-$VER" ] || { curl -fsSL "https://ffmpeg.org/releases/ffmpeg-$VER.tar.xz" -o ff.tar.xz; tar xf ff.tar.xz; }
SIZE_FLAGS="-ffunction-sections -fdata-sections -fvisibility=hidden"
for ABI in $ABIS; do
  ASM=""
  case $ABI in
    armeabi-v7a) ARCH=arm; CPU=armv7-a; TRIPLE=armv7a-linux-androideabi; ASM="--enable-neon" ;;
    arm64-v8a) ARCH=aarch64; CPU=armv8-a; TRIPLE=aarch64-linux-android ;;
    # x86 assembly needs nasm and only serves the emulator
    x86) ARCH=x86; CPU=i686; TRIPLE=i686-linux-android; ASM="--disable-asm" ;;
    x86_64) ARCH=x86_64; CPU=x86-64; TRIPLE=x86_64-linux-android; ASM="--disable-asm" ;;
  esac
  CC="$TC/bin/${TRIPLE}${API}-clang"
  OUT="$WORK/out-$ABI"
  if [ ! -f "$OUT/lib/libavcodec.a" ]; then
    rm -rf "build-$ABI"; cp -r "ffmpeg-$VER" "build-$ABI"
    (cd "build-$ABI" && ./configure --prefix="$OUT" --target-os=android --arch=$ARCH --cpu=$CPU \
      --enable-cross-compile --cc="$CC" --cxx="$CC++" --ar="$TC/bin/llvm-ar" --nm="$TC/bin/llvm-nm" \
      --ranlib="$TC/bin/llvm-ranlib" --strip="$TC/bin/llvm-strip" --sysroot="$TC/sysroot" \
      --enable-pic --enable-static --disable-shared --disable-autodetect --disable-debug --enable-small $ASM \
      --extra-cflags="$SIZE_FLAGS" \
      --disable-everything --disable-programs --disable-doc --disable-network \
      --disable-avdevice --disable-avformat --disable-swscale --disable-postproc --disable-avfilter \
      --enable-swresample --enable-decoder=dca,truehd,h264,hevc --enable-encoder=ac3 \
      && make -j"$(nproc)" && make install) > "build-$ABI.log" 2>&1 || { tail -40 "build-$ABI.log"; exit 1; }
  fi
  mkdir -p "$APP/src/main/jniLibs/$ABI"
  "$CC" -c -O2 -fPIC $SIZE_FLAGS -I"$OUT/include" "$HERE/vdec_jni.c" -o "$WORK/vdec_jni-$ABI.o"
  SO="$APP/src/main/jniLibs/$ABI/libffmpegJNI.so"
  "$CC++" -c -Os -fPIC $SIZE_FLAGS -fno-exceptions -fno-rtti -I"$OUT/include" "$HERE/ffmpeg_jni.cc" -o "$WORK/ffmpeg_jni-$ABI.o"
  "$CC" -c -Os -fPIC $SIZE_FLAGS -I"$OUT/include" "$HERE/ac3enc_jni.c" -o "$WORK/ac3enc_jni-$ABI.o"
  # only the JNI entry points stay visible; everything FFmpeg brings that they don't reach is dropped
  "$CC" -shared -fPIC -o "$SO" "$WORK/ffmpeg_jni-$ABI.o" "$WORK/ac3enc_jni-$ABI.o" "$WORK/vdec_jni-$ABI.o" \
    "$OUT/lib/libswresample.a" "$OUT/lib/libavcodec.a" "$OUT/lib/libavutil.a" -llog -lm -landroid \
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--version-script="$HERE/exports.map" \
    -Wl,-Bsymbolic -Wl,-z,max-page-size=16384
  "$TC/bin/llvm-strip" --strip-unneeded "$SO"
  ls -l "$SO"
done
