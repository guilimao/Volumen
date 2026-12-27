#!/usr/bin/env bash
set -euo pipefail

# Builds the two native programs used by the downloader. They are packaged as
# native libraries so Android extracts executable ET_DYN files into the trusted
# nativeLibraryDir. No downloaded native code is executed from app storage.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${VOLUMEN_NATIVE_WORK:-$ROOT/.build/native}"
NDK="${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/30.0.16248370}"
API=26
QUICKJS_VERSION=2026-06-04
FFMPEG_VERSION=8.1.2
LIBWEBP_VERSION=1.6.0
QUICKJS_SHA=b376e839b322978313d929fd20663b11ba58b75df5a46c126dd19ea2fa70ad2a
FFMPEG_SHA=464beb5e7bf0c311e68b45ae2f04e9cc2af88851abb4082231742a74d97b524c
LIBWEBP_SHA=e4ab7009bf0629fd11982d4c2aa83964cf244cffba7347ecd39019a9e38c4564
JOBS="${JOBS:-4}"

mkdir -p "$WORK/src" "$WORK/build"

fetch() {
    local url="$1" target="$2" expected="$3"
    if [[ ! -f "$target" ]]; then
        curl -fL --retry 3 --connect-timeout 20 "$url" -o "$target.part"
        mv "$target.part" "$target"
    fi
    printf '%s  %s\n' "$expected" "$target" | sha256sum --check --status
}

fetch "https://bellard.org/quickjs/quickjs-$QUICKJS_VERSION.tar.xz" \
    "$WORK/src/quickjs-$QUICKJS_VERSION.tar.xz" "$QUICKJS_SHA"
fetch "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.xz" \
    "$WORK/src/ffmpeg-$FFMPEG_VERSION.tar.xz" "$FFMPEG_SHA"
fetch "https://storage.googleapis.com/downloads.webmproject.org/releases/webp/libwebp-$LIBWEBP_VERSION.tar.gz" \
    "$WORK/src/libwebp-$LIBWEBP_VERSION.tar.gz" "$LIBWEBP_SHA"

if [[ ! -d "$WORK/src/quickjs-$QUICKJS_VERSION" ]]; then
    tar -xJf "$WORK/src/quickjs-$QUICKJS_VERSION.tar.xz" -C "$WORK/src"
fi
if [[ ! -d "$WORK/src/ffmpeg-$FFMPEG_VERSION" ]]; then
    tar -xJf "$WORK/src/ffmpeg-$FFMPEG_VERSION.tar.xz" -C "$WORK/src"
fi
if [[ ! -d "$WORK/src/libwebp-$LIBWEBP_VERSION" ]]; then
    tar -xzf "$WORK/src/libwebp-$LIBWEBP_VERSION.tar.gz" -C "$WORK/src"
fi

check_alignment() {
    local binary="$1"
    "$TOOLCHAIN/bin/llvm-readelf" -lW "$binary" | awk '
        /^  LOAD / { if ($NF != "0x4000") { print "Unaligned LOAD: " $0 > "/dev/stderr"; bad=1 } }
        END { exit bad }
    '
}

build_abi() {
    local abi="$1" android_arch="$2" triple="$3" cpu="$4"
    TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
    local out="$ROOT/core/native/src/main/jniLibs/$abi"
    local qbuild="$WORK/build/quickjs-$abi"
    mkdir -p "$out" "$qbuild"

    make -C "$WORK/src/quickjs-$QUICKJS_VERSION" clean >/dev/null
    make -C "$WORK/src/quickjs-$QUICKJS_VERSION" -j"$JOBS" qjs \
        CC="$TOOLCHAIN/bin/${triple}${API}-clang" \
        AR="$TOOLCHAIN/bin/llvm-ar" \
        CROSS_PREFIX="$triple" \
        HOST_CC="${HOST_CC:-gcc}" \
        LIBS="-lm -ldl" \
        CFLAGS="-O2 -fPIE -D_GNU_SOURCE -DCONFIG_VERSION=\\\"$QUICKJS_VERSION\\\"" \
        LDFLAGS="-pie -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
    cp "$WORK/src/quickjs-$QUICKJS_VERSION/qjs" "$out/libqjs.so"

    local fbuild="$WORK/build/ffmpeg-$abi"
    mkdir -p "$fbuild"
    local wbuild="$WORK/build/webp-$abi"
    local wprefix="$wbuild/install"
    mkdir -p "$wbuild"
    (
        cd "$wbuild"
        CC="$TOOLCHAIN/bin/${triple}${API}-clang" \
        CXX="$TOOLCHAIN/bin/${triple}${API}-clang++" \
        AR="$TOOLCHAIN/bin/llvm-ar" \
        RANLIB="$TOOLCHAIN/bin/llvm-ranlib" \
        CFLAGS="-Os -fPIC" \
        LDFLAGS="-Wl,-z,max-page-size=16384" \
        "$WORK/src/libwebp-$LIBWEBP_VERSION/configure" \
            --host="$triple" --prefix="$wprefix" \
            --enable-static --disable-shared --enable-pic \
            --disable-libwebpdecoder --disable-libwebpextras --disable-libwebpmux --disable-libwebpdemux \
            --disable-png --disable-jpeg --disable-tiff --disable-gif \
            --disable-sdl --disable-gl --disable-threading
        make -j"$JOBS"
        make install
    )
    (
        cd "$fbuild"
        PKG_CONFIG_PATH="$wprefix/lib/pkgconfig" \
        "$WORK/src/ffmpeg-$FFMPEG_VERSION/configure" \
            --prefix="$fbuild/install" \
            --target-os=android --arch="$android_arch" --cpu="$cpu" \
            --cc="$TOOLCHAIN/bin/${triple}${API}-clang" \
            --cxx="$TOOLCHAIN/bin/${triple}${API}-clang++" \
            --ar="$TOOLCHAIN/bin/llvm-ar" \
            --nm="$TOOLCHAIN/bin/llvm-nm" \
            --ranlib="$TOOLCHAIN/bin/llvm-ranlib" \
            --strip="$TOOLCHAIN/bin/llvm-strip" \
            --sysroot="$TOOLCHAIN/sysroot" \
            --enable-cross-compile --enable-static --disable-shared \
            --disable-debug --disable-doc --disable-ffplay --disable-ffprobe \
            --disable-autodetect --disable-network --disable-gpl --disable-nonfree \
            --disable-version3 --disable-everything --enable-small \
            --disable-x86asm \
            --enable-protocol=file,pipe \
            --enable-demuxer=mov,matroska,webm,flac,mp3,ogg,wav,aac,hls,image2,image2pipe,gif,apng,image_webp_pipe,avi \
            --enable-decoder=aac,ac3,eac3,mp3,flac,vorbis,opus,h264,hevc,vp8,vp9,av1,mpeg4,pcm_s16le,pcm_s24le,mjpeg,png,gif,apng,webp \
            --enable-encoder=aac,flac,pcm_s16le,pcm_s24le,mjpeg,png,mpeg4,gif,apng,libwebp \
            --enable-muxer=mp4,ipod,webm,matroska,mpegts,adts,ogg,flac,wav,mp3,gif,image2,image2pipe,apng,webp \
            --enable-parser=aac,ac3,mpegaudio,mpegvideo,h264,hevc,vp8,vp9,av1,flac,opus,vorbis,png,mjpeg \
            --enable-bsf=aac_adtstoasc,h264_mp4toannexb,hevc_mp4toannexb,extract_extradata,vp9_superframe,setts \
            --enable-filter=aresample,anull,null,volume,afade,scale,pad,setsar,format,fps,split,palettegen,paletteuse,concat,crop,setpts,trim \
            --enable-swscale \
            --enable-zlib \
            --enable-libwebp --pkg-config-flags=--static \
            --extra-cflags="-Os -fPIC -I$wprefix/include" \
            --extra-ldflags="-pie -static-libstdc++ -L$wprefix/lib -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384" \
            --extra-libs="-lwebp -lsharpyuv -lm"
        make -j"$JOBS"
    )
    cp "$fbuild/ffmpeg" "$out/libffmpeg.so"

    "$TOOLCHAIN/bin/llvm-strip" "$out/libqjs.so" "$out/libffmpeg.so"
    chmod 755 "$out/libqjs.so" "$out/libffmpeg.so"
    check_alignment "$out/libqjs.so"
    check_alignment "$out/libffmpeg.so"
    printf '%s: ' "$abi"
    ls -lh "$out/libqjs.so" "$out/libffmpeg.so" | awk '{print $5, $9}'
}

build_abi arm64-v8a aarch64 aarch64-linux-android cortex-a53
build_abi x86_64 x86_64 x86_64-linux-android x86-64

printf '\nNative runtimes built successfully.\n'
