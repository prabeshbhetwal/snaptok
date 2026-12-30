#!/bin/sh
set -eu

usage() {
    echo 'Usage: sh scripts/package-android-apks.sh preview NEW_OUTPUT_DIRECTORY PREVIOUS_PREVIEW_APK' >&2
    echo '       sh scripts/package-android-apks.sh release NEW_OUTPUT_DIRECTORY' >&2
    exit 2
}

case "${1:-}" in
    preview)
        [ "$#" -eq 3 ] || usage
        variant=Preview
        require_release_signing=false
        ;;
    release)
        [ "$#" -eq 2 ] || usage
        variant=Release
        require_release_signing=true
        ;;
    *) usage ;;
esac
channel=$1
output=${2%/}
if [ -z "$output" ] || [ -e "$output" ] || [ -L "$output" ] || [ ! -d "$(dirname "$output")" ]; then
    echo 'Choose an unused output directory inside an existing directory.' >&2
    exit 2
fi

project=$(cd "$(dirname "$0")/.." && pwd)
. "$project/scripts/android-jdk.sh"
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-"$project/work/toolchain/android-sdk"}}
apksigner=${APKSIGNER:-"$sdk/build-tools/35.0.0/apksigner"}
aapt=${AAPT:-"$sdk/build-tools/35.0.0/aapt"}
for tool in "$apksigner" "$aapt"; do
    if [ ! -x "$tool" ] || ! "$tool" version >/dev/null; then
        echo "Cannot run $tool. Check the Android SDK and JDK 17." >&2
        exit 1
    fi
done
gradle="$project/app/build.gradle.kts"
code=$(awk '$1 == "versionCode" && $2 == "=" {print $3}' "$gradle")
version=$(awk -F'"' '/^ *versionName *=/ {print $2}' "$gradle")
case "$code" in ''|*[!0-9]*) echo 'Invalid versionCode.' >&2; exit 1 ;; esac
case "$version" in ''|*[!0-9A-Za-z._-]*) echo 'Invalid versionName.' >&2; exit 1 ;; esac

apk_version() {
    [ -f "$1" ] && [ -r "$1" ] || { echo "APK is missing or unreadable: $1" >&2; return 1; }
    badging=$("$aapt" dump badging "$1") || return 1
    if ! printf '%s\n' "$badging" | grep -q "^package: name='app.snaptok' " ||
            printf '%s\n' "$badging" | grep -q '^application-debuggable'; then
        echo 'Expected a non-debuggable app.snaptok APK.' >&2
        return 1
    fi
    printf '%s\n' "$badging" | awk -F"'" '/^package:/ && $4 ~ /^[0-9]+$/ {print $4; found=1} END {exit !found}'
}

signer_digests() {
    verified=$("$apksigner" verify --print-certs "$1") || return 1
    digests=$(printf '%s\n' "$verified" | awk '/^Signer #[0-9]+ certificate SHA-256 digest: / { print $NF }' | sort)
    [ -n "$digests" ] || { echo 'No signer certificate found.' >&2; return 1; }
    printf '%s\n' "$digests"
}

expected_signers=
if [ "$channel" = preview ]; then
    previous_code=$(apk_version "$3")
    if [ "$previous_code" -ge "$code" ]; then
        echo "The Preview must upgrade build $previous_code. Check versionCode." >&2
        exit 1
    fi
    expected_signers=$(signer_digests "$3")
fi

staging=$(mktemp -d "$(dirname "$output")/.snaptok-apks.XXXXXX")
trap 'if [ -d "$staging" ]; then rm -f "$staging"/*.apk; rmdir "$staging"; fi' 0
trap 'exit 1' HUP INT TERM
for abi in universal arm64-v8a armeabi-v7a x86_64; do
    sh "$project/scripts/build-local.sh" ":app:assemble$variant" "-PsnaptokAbi=$abi" \
        "-PsnaptokRequireReleaseSigning=$require_release_signing" \
        --no-daemon --no-parallel --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process
    build_dir=$(cat "$project/work/build-directory.txt")
    apk="$build_dir/outputs/apk/$channel/app-$channel.apk"
    python3 "$project/scripts/check-android-apk.py" "$abi" "$apk"
    [ "$(apk_version "$apk")" = "$code" ] || { echo "$abi APK build number mismatch." >&2; exit 1; }
    signers=$(signer_digests "$apk")
    if [ -n "$expected_signers" ] && [ "$signers" != "$expected_signers" ]; then
        echo "$abi $channel APK signer differs from the expected signing identity." >&2
        exit 1
    fi
    expected_signers=$signers
    cp "$apk" "$staging/SnapTok-$version-build$code-$abi-$channel.apk"
done

python3 - "$staging" "$output" <<'PY'
import os, sys
stage, output = sys.argv[1:]
if os.path.lexists(output):
    raise FileExistsError(output)
os.rename(stage, output)
PY
