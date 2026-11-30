#!/bin/sh
set -eu

if [ "$#" -ne 3 ]; then
    echo 'Usage: sh scripts/assemble-android-runtime.sh MEDIA_BUILD_ROOT PYTHON_BUILD_ROOT NEW_RUNTIME_DIRECTORY' >&2
    exit 2
fi
media_root=$(cd "$1" && pwd)
python_root=$(cd "$2" && pwd)
output_parent=$(cd "$(dirname "$3")" && pwd)
output="$output_parent/$(basename "$3")"
project=$(cd "$(dirname "$0")/.." && pwd)
if command -v shasum >/dev/null 2>&1; then
    verify() { shasum -a 256 -c SHA256SUMS; }
else
    verify() { sha256sum -c SHA256SUMS; }
fi

for abi in arm64-v8a armeabi-v7a x86_64; do
    (cd "$media_root/$abi" && verify)
    (cd "$python_root/$abi" && verify)
done

mkdir "$output"
for abi in arm64-v8a armeabi-v7a x86_64; do
    jni="$output/jniLibs/$abi"
    assets="$output/assets/native-runtime/$abi"
    mkdir -p "$jni" "$assets"
    install -m 755 "$media_root/$abi/ffmpeg" "$jni/libffmpeg.so"
    install -m 755 "$media_root/$abi/ffprobe" "$jni/libffprobe.so"
    install -m 755 "$media_root/$abi/qjs" "$jni/libqjs.so"
    install -m 755 "$python_root/$abi/libsnaptok_python.so" "$jni/libsnaptok_python.so"
    install -m 644 "$python_root/$abi/python.zip" "$assets/python.zip"
done

notices="$output/assets/open-source"
mkdir "$notices"
cp "$project/LICENSE" "$notices/SnapTok-GPL-3.0.txt"
cp "$project/THIRD_PARTY_NOTICES.md" "$notices/THIRD_PARTY_NOTICES.md"
cp "$project"/licences/android/*.txt "$notices/"
cp "$media_root/arm64-v8a/FFmpeg-LGPL-2.1.txt" "$media_root/arm64-v8a/FFmpeg-LICENSE.md" \
    "$media_root/arm64-v8a/QuickJS-LICENSE.txt" "$notices/"
cp -R "$python_root/arm64-v8a/notices" "$notices/python"
