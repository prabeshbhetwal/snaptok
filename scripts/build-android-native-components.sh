#!/bin/sh
set -eu

if [ "$#" -ne 3 ]; then
    echo 'Usage: sh scripts/build-android-native-components.sh NDK NEW_OUTPUT_DIRECTORY ABI' >&2
    exit 2
fi

ndk=$(cd "$1" && pwd)
output_parent=$(cd "$(dirname "$2")" && pwd)
output="$output_parent/$(basename "$2")"
abi=$3
case "$abi" in
    arm64-v8a) target=aarch64-linux-android; arch=aarch64 ;;
    armeabi-v7a) target=armv7a-linux-androideabi; arch=arm ;;
    x86_64) target=x86_64-linux-android; arch=x86_64 ;;
    *) echo "Unsupported Android ABI: $abi" >&2; exit 2 ;;
esac

case "$(uname -s):$(uname -m)" in
    Darwin:arm64|Darwin:x86_64) host=darwin-x86_64 ;;
    Linux:x86_64) host=linux-x86_64 ;;
    *) echo 'Use macOS or x86-64 Linux with the matching Android NDK host package.' >&2; exit 2 ;;
esac
if command -v shasum >/dev/null 2>&1; then
    checksum() { shasum -a 256 "$@"; }
else
    checksum() { sha256sum "$@"; }
fi
version=$(awk -F ' = ' '/^Pkg.Revision = / { print $2 }' "$ndk/source.properties")
test "$version" = 27.3.13750724 || {
    echo 'Use Android NDK 27.3.13750724 to reproduce this configuration.' >&2
    exit 2
}

# FFmpeg configure expands compiler commands as shell words. Keep the NDK path free of spaces.
scratch=$(mktemp -d /tmp/snaptok-native.XXXXXXXX)
trap 'rm -rf "$scratch"' 0
trap 'exit 130' INT
trap 'exit 143' TERM
ln -s "$ndk" "$scratch/ndk"
tools="$scratch/ndk/toolchains/llvm/prebuilt/$host/bin"
compiler="$tools/${target}29-clang"
test -x "$compiler"
mkdir "$output"
cd "$output"

curl -fsSL --retry 2 --connect-timeout 15 --max-time 90 -o ffmpeg-7.1.5.tar.xz https://ffmpeg.org/releases/ffmpeg-7.1.5.tar.xz
curl -fsSL --retry 2 --connect-timeout 15 --max-time 90 -o quickjs-2025-04-26.tar.xz https://bellard.org/quickjs/quickjs-2025-04-26.tar.xz
checksum -c <<'EOF'
de668509caf9e35e3cd162473441fdb29538c6d96ed080292b3cf9e6fc5d558f  ffmpeg-7.1.5.tar.xz
2f20074c25166ef6f781f381c50d57b502cb85d470d639abccebbef7954c83bf  quickjs-2025-04-26.tar.xz
EOF

mkdir "$scratch/ffmpeg" "$scratch/quickjs"
tar -xJf ffmpeg-7.1.5.tar.xz -C "$scratch/ffmpeg" --strip-components 1
tar -xJf quickjs-2025-04-26.tar.xz -C "$scratch/quickjs" --strip-components 1

# yt-dlp transfers media. FFmpeg processes the local files and can convert audio to AAC.
(
    cd "$scratch/ffmpeg"
    case "$abi" in
        armeabi-v7a) set -- --cpu=armv7-a ;;
        x86_64) set -- --disable-x86asm ;;
        *) set -- ;;
    esac
    ./configure "$@" --enable-cross-compile --arch="$arch" --target-os=android \
        --cc="$compiler" --ar="$tools/llvm-ar" --nm="$tools/llvm-nm" \
        --strip="$tools/llvm-strip" --ranlib="$tools/llvm-ranlib" \
        --disable-autodetect --disable-gpl --disable-version3 --disable-nonfree \
        --disable-doc --disable-debug --disable-ffplay --disable-avdevice --disable-hwaccels \
        --disable-network --disable-protocols --enable-protocol=file,pipe,fd,crypto,data,concat,concatf,subfile,cache \
        --disable-encoders --enable-encoder=aac \
        --disable-filters --enable-filter=aresample,aformat,anull,atrim,format,null,trim \
        --extra-ldflags=-Wl,-z,max-page-size=16384
    make -j2 ffmpeg ffprobe
    cp ffmpeg ffprobe ffbuild/config.mak config.h config_components.h "$output/"
    cp COPYING.LGPLv2.1 "$output/FFmpeg-LGPL-2.1.txt"
    cp LICENSE.md "$output/FFmpeg-LICENSE.md"
)

(
    cd "$scratch/quickjs"
    make -j1 qjsc
    ./qjsc -s -c -o repl.c -m repl.js
    "$compiler" -O2 -fPIE -pie -fstack-protector-strong -D_FORTIFY_SOURCE=2 -D_GNU_SOURCE \
        '-DCONFIG_VERSION="2025-04-26"' -Wl,-z,relro,-z,now -Wl,-z,max-page-size=16384 \
        qjs.c repl.c quickjs.c dtoa.c libregexp.c libunicode.c cutils.c quickjs-libc.c -lm -ldl -o "$output/qjs"
    cp LICENSE "$output/QuickJS-LICENSE.txt"
)

printf 'ABI=%s\nAPI=29\nNDK=%s\nHOST=%s\n' "$abi" "$version" "$host" > build-target.txt
"$compiler" --version > compiler.txt
"$tools/llvm-readelf" -h -l -d ffmpeg ffprobe qjs > elf-report.txt
checksum ffmpeg ffprobe qjs ffmpeg-7.1.5.tar.xz quickjs-2025-04-26.tar.xz \
    FFmpeg-LGPL-2.1.txt FFmpeg-LICENSE.md QuickJS-LICENSE.txt config.mak config.h config_components.h \
    build-target.txt compiler.txt elf-report.txt > SHA256SUMS
checksum -c SHA256SUMS
