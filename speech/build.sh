#!/bin/bash
# Builds the native part of subtitles from audio (D58): FFmpeg to read and decode a video's sound,
# and whisper.cpp to listen to it.
#
#   speech/build.sh android <NDK> <FFmpeg 6.0 source> <whisper.cpp source>   → src/main/jniLibs (committed)
#   speech/build.sh host <FFmpeg 6.0 source> <whisper.cpp source>            → build-native/host/speech_cli
#
# FFmpeg:  git clone --depth 1 --branch release/6.0 https://github.com/FFmpeg/FFmpeg
# Whisper: git clone --depth 1 --branch v1.9.6 https://github.com/ggml-org/whisper.cpp
# NDK:     sdkmanager "ndk;27.0.12077973"
set -eu

MODULE="$(cd "$(dirname "$0")" && pwd)"
TARGET="$1"; shift
API=29

DEMUXERS=(matroska mov avi mpegts flv ogg mp3 aac ac3 eac3 dts flac wav asf)
PARSERS=(aac aac_latm ac3 mpegaudio flac opus vorbis dca mlp)
DECODERS=(aac aac_latm mp3 mp2 mp1 ac3 eac3 truehd mlp dca vorbis opus amrnb amrwb flac alac pcm_s16le pcm_s16be pcm_s24le pcm_s32le pcm_f32le pcm_u8 pcm_mulaw pcm_alaw wmav1 wmav2)

OPTIONS=(
  --enable-static --disable-shared --disable-doc --disable-programs --disable-everything
  --disable-avdevice --disable-swscale --disable-postproc --disable-avfilter --disable-network
  --enable-avformat --enable-swresample --disable-zlib --disable-bzlib --disable-lzma --disable-iconv
  --disable-v4l2-m2m --disable-vulkan --disable-debug --disable-symver --enable-pic
)
for x in "${DEMUXERS[@]}"; do OPTIONS+=(--enable-demuxer="$x"); done
for x in "${PARSERS[@]}"; do OPTIONS+=(--enable-parser="$x"); done
for x in "${DECODERS[@]}"; do OPTIONS+=(--enable-decoder="$x"); done

build_ffmpeg() { # <source> <prefix> [extra configure options]
  local src="$1" prefix="$2"; shift 2
  rm -rf "$prefix"
  (cd "$src" && ./configure --prefix="$prefix" "${OPTIONS[@]}" "$@" && make -j"$(nproc)" && make install-libs install-headers && make distclean)
}

case "$TARGET" in
  android)
    NDK="$1"; FFMPEG="$2"; WHISPER="$3"
    ABI=arm64-v8a
    OUT="$MODULE/build-native/$ABI"
    TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
    build_ffmpeg "$FFMPEG" "$OUT/ffmpeg" --target-os=android --arch=aarch64 --cpu=armv8-a \
      --cross-prefix="$TOOLCHAIN/aarch64-linux-android$API-" --cc="$TOOLCHAIN/aarch64-linux-android$API-clang" \
      --nm="$TOOLCHAIN/llvm-nm" --ar="$TOOLCHAIN/llvm-ar" --ranlib="$TOOLCHAIN/llvm-ranlib" --strip="$TOOLCHAIN/llvm-strip"
    # The Thor's Snapdragon 8 Gen 2: every core has dot product and half floats.
    cmake -S "$MODULE/jni" -B "$OUT/cmake" -G Ninja \
      -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
      -DANDROID_ABI="$ABI" -DANDROID_PLATFORM="android-$API" -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release \
      -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16 \
      -DFFMPEG_PREFIX="$OUT/ffmpeg" -DWHISPER_SOURCE="$WHISPER"
    cmake --build "$OUT/cmake" --target speechJNI
    mkdir -p "$MODULE/src/main/jniLibs/$ABI"
    "$TOOLCHAIN/llvm-strip" --strip-unneeded -o "$MODULE/src/main/jniLibs/$ABI/libspeechJNI.so" "$OUT/cmake/libspeechJNI.so"
    ls -l "$MODULE/src/main/jniLibs/$ABI/libspeechJNI.so"
    ;;
  host)
    FFMPEG="$1"; WHISPER="$2"
    OUT="$MODULE/build-native/host"
    build_ffmpeg "$FFMPEG" "$OUT/ffmpeg"
    cmake -S "$MODULE/jni" -B "$OUT/cmake" -G Ninja -DCMAKE_BUILD_TYPE=Release -DGGML_NATIVE=ON \
      -DFFMPEG_PREFIX="$OUT/ffmpeg" -DWHISPER_SOURCE="$WHISPER"
    cmake --build "$OUT/cmake" --target speech_cli
    cp "$OUT/cmake/speech_cli" "$OUT/speech_cli"
    ls -l "$OUT/speech_cli"
    ;;
esac
