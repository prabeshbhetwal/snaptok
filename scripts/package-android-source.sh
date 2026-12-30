#!/bin/sh
set -eu
# Keep Finder metadata and extended attributes out of the public source archive.
export COPYFILE_DISABLE=1

if [ "$#" -ne 4 ]; then
    echo 'Usage: sh scripts/package-android-source.sh GIT_REVISION MEDIA_BUILD_ROOT PYTHON_BUILD_ROOT NEW_SOURCE_TARBALL' >&2
    exit 2
fi
project=$(cd "$(dirname "$0")/.." && pwd)
revision=$(git -C "$project" rev-parse --verify "$1^{commit}")
media_root=$(cd "$2" && pwd)
python_root=$(cd "$3" && pwd)
output_parent=$(cd "$(dirname "$4")" && pwd)
output="$output_parent/$(basename "$4")"
test ! -e "$output"
scratch=$(mktemp -d /tmp/snaptok-source.XXXXXXXX)
trap 'rm -rf "$scratch"' 0
trap 'exit 130' INT
trap 'exit 143' TERM

bundle="$scratch/snaptok-android-source"
mkdir -p "$bundle/upstream" "$bundle/build-records"
git -C "$project" archive --format=tar --prefix=snaptok/ "$revision" -o "$scratch/app.tar"
tar -xf "$scratch/app.tar" -C "$bundle"
cp "$media_root/arm64-v8a/ffmpeg-7.1.5.tar.xz" "$media_root/arm64-v8a/quickjs-2025-04-26.tar.xz" "$bundle/upstream/"
cp -R "$python_root/arm64-v8a/corresponding-source/." "$bundle/upstream/"
cp -R "$python_root/arm64-v8a/notices" "$bundle/python-notices"

curl -fsSL --retry 2 --connect-timeout 15 --max-time 90 \
    -o "$bundle/upstream/yt-dlp-0a046790.tar.gz" \
    https://codeload.github.com/yt-dlp/yt-dlp/tar.gz/0a046790f7f0bbf3b8e8e5d518ed3e1d4f7beb2e
curl -fsSL --retry 2 --connect-timeout 15 --max-time 90 \
    -o "$bundle/upstream/yt-dlp-ejs-5af8de3b.tar.gz" \
    https://codeload.github.com/yt-dlp/ejs/tar.gz/5af8de3bb853104ef77f0718d3f08cd75e7735f6

for abi in arm64-v8a armeabi-v7a x86_64; do
    media_records="$bundle/build-records/$abi/media"
    python_records="$bundle/build-records/$abi/python"
    mkdir -p "$media_records" "$python_records"
    for record in SHA256SUMS build-target.txt compiler.txt elf-report.txt; do
        cp "$media_root/$abi/$record" "$media_records/"
        cp "$python_root/$abi/$record" "$python_records/"
    done
    cp "$media_root/$abi/config.mak" "$media_root/$abi/config.h" "$media_root/$abi/config_components.h" "$media_records/"
    cp "$python_root/$abi/SOURCE-INPUTS.tsv" "$python_records/"
done

printf '%s\n' "$revision" > "$bundle/SNAPTOK-COMMIT"
cat > "$bundle/README.txt" <<'EOF'
SnapTok Android source and native component inputs

See snaptok/LICENSE and snaptok/THIRD_PARTY_NOTICES.md for terms.
See snaptok/docs/android-native-source.md for the build commands and order.
The build-records directory identifies inputs and output checksums for each ABI.
The release APK needs a signing key managed by its publisher. You can use your
own certificate to build and install a separate copy on a clean device.
EOF
if command -v shasum >/dev/null 2>&1; then
    (cd "$bundle" && shasum -a 256 upstream/* > UPSTREAM-SHA256SUMS)
else
    (cd "$bundle" && sha256sum upstream/* > UPSTREAM-SHA256SUMS)
fi
tar -czf "$output" -C "$scratch" snaptok-android-source
tar -tzf "$output" > "$scratch/entries"
if grep -Eq '(^|/)(\._[^/]*|\.DS_Store|local\.properties|[^/]*\.(keystore|jks|p12|p8))$' "$scratch/entries"; then
    echo 'Unexpected local files in the source archive. Do not publish it.' >&2
    exit 1
fi
