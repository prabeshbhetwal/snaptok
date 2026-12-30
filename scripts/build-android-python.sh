#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-only
set -eu

if [ "$#" -ne 3 ]; then
    echo 'Usage: sh scripts/build-android-python.sh ANDROID_SDK NEW_OUTPUT_DIRECTORY ABI' >&2
    exit 2
fi

script_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
sdk=$(CDPATH='' cd -- "$1" && pwd -P)
output_parent=$(CDPATH='' cd -- "$(dirname -- "$2")" && pwd -P)
output="$output_parent/$(basename -- "$2")"
abi=$3
version=3.14.10
ndk_version=27.3.13750724
api=29

case "$abi" in
    arm64-v8a) triplet=aarch64-linux-android; machine=AArch64 ;;
    x86_64) triplet=x86_64-linux-android; machine='Advanced Micro Devices X86-64' ;;
    armeabi-v7a) triplet=armv7a-linux-androideabi; machine=ARM ;;
    *) echo "Unsupported Android ABI: $abi" >&2; exit 2 ;;
esac
case "$(uname -s):$(uname -m)" in
    Darwin:arm64|Darwin:x86_64) build_host=darwin-x86_64 ;;
    Linux:x86_64) build_host=linux-x86_64 ;;
    *) echo 'Use macOS or x86-64 Linux with its matching Android NDK host package.' >&2; exit 2 ;;
esac

if command -v shasum >/dev/null 2>&1; then
    checksum() { shasum -a 256 "$@"; }
else
    checksum() { sha256sum "$@"; }
fi

host_python=$(command -v "${SNAPTOK_BUILD_PYTHON:-python3.14}")
test "$("$host_python" -c 'import platform; print(platform.python_version())')" = "$version" || {
    echo "The host CPython must be $version." >&2; exit 2;
}
ndk="$sdk/ndk/$ndk_version"
test -r "$ndk/package.xml" || { echo "Install Android NDK $ndk_version in $sdk." >&2; exit 2; }
test ! -e "$output" || { echo "The output directory already exists: $output" >&2; exit 2; }
scratch=$(mktemp -d /tmp/snaptok-python.XXXXXXXX)
trap 'rm -rf "$scratch"' 0
trap 'exit 130' INT
trap 'exit 143' TERM
ln -s "$sdk" "$scratch/sdk"
tools="$scratch/sdk/ndk/$ndk_version/toolchains/llvm/prebuilt/$build_host/bin"
compiler="$tools/$triplet$api-clang"
test -x "$compiler"
archives="$scratch/archives"
mkdir "$archives" "$scratch/result" "$scratch/result/notices"
manifest="$scratch/result/SOURCE-INPUTS.tsv"
printf 'SHA-256\tFile\tURL\n' > "$manifest"

fetch_verified() {
    input_url=$1
    expected_sha=$2
    input_name=${3:-${input_url##*/}}
    target="$archives/$input_name"
    if [ -n "${SNAPTOK_PYTHON_CACHE:-}" ] && [ -f "$SNAPTOK_PYTHON_CACHE/$input_name" ]; then
        cp "$SNAPTOK_PYTHON_CACHE/$input_name" "$target"
    else
        curl -fsSL --retry 2 --connect-timeout 15 --max-time 120 "$input_url" -o "$target"
    fi
    printf '%s  %s\n' "$expected_sha" "$target" | checksum -c -
    printf '%s\t%s\t%s\n' "$expected_sha" "$input_name" "$input_url" >> "$manifest"
}

python_base="https://www.python.org/ftp/python/$version"
fetch_verified "$python_base/Python-$version.tar.xz" de414a57119abef52784d8993e341d53aed635fc2b05c2607d9f98a2c5b72032
tar -xJf "$archives/Python-$version.tar.xz" -C "$scratch"
source="$scratch/Python-$version"

case "$abi" in
    arm64-v8a)
        fetch_verified "$python_base/python-$version-$triplet.tar.gz" 423c80b957330cf0ebb92b9b20f2294c292144a441bdb0ceb8c69d14928e569b
        tar -xzf "$archives/python-$version-$triplet.tar.gz" -C "$scratch"
        prefix="$scratch/prefix"
        ;;
    x86_64)
        fetch_verified "$python_base/python-$version-$triplet.tar.gz" 6ebda1fc3f28efc5861cad397254e8ce5d81ba4f83a3cb6a0c124c3826a0e14c
        tar -xzf "$archives/python-$version-$triplet.tar.gz" -C "$scratch"
        prefix="$scratch/prefix"
        ;;
    armeabi-v7a)
        target_host=arm-linux-androideabi
        arm_build="$scratch/arm"
        prefix="$arm_build/prefix"
        mkdir -p "$prefix"
        python_deps=https://github.com/beeware/cpython-android-source-deps/releases/download
        while read -r tag digest; do
            dependency="$tag-$target_host.tar.gz"
            fetch_verified "$python_deps/$tag/$dependency" "$digest"
            tar -xzf "$archives/$dependency" -C "$prefix"
        done <<'ASSETS'
bzip2-1.0.8-3 6a337ab443e2639bdcc24e1db867728bfcf15661ee7a5319fe41157249aa79c7
libffi-3.4.4-3 38ab0cab3ec6e94d26ca5fe9e7556130745cce8448c3b5ecf5c48e5238e92f37
openssl-3.5.9-0 fe79dbe5cfb10c1abb2730e2863fd7383ad092324e5d460fb54ee8baf0d91f7d
sqlite-3.53.4-0 958a0928aa334efde0d089b2fe0099aa26aa0a2cb55d63b3c75ad2c16c593602
xz-5.4.6-1 07a5b575dcef750f1decf6cdce1f18aa6e1b6a5080c4ce5ee283b1a40104ba2c
zstd-1.5.7-2 800243ca6ec7e4706b94a892800e9a27cf8894eda35e3088df993e89cd4229cb
ASSETS
        (
            export ANDROID_HOME="$scratch/sdk" ANDROID_API_LEVEL="$api" HOST="$target_host" PREFIX="$prefix"
            # The upstream environment calls realpath, which is absent on some macOS hosts.
            realpath() { (CDPATH='' cd -- "$1" && pwd -P); }
            . "$source/Android/android-env.sh"
            # Pin these configure tests to the verified target prefix instead of the host pkg-config.
            export PKG_CONFIG=false
            export LIBFFI_CFLAGS="-I$PREFIX/include" LIBFFI_LIBS="-lffi"
            export LIBSQLITE3_CFLAGS="-I$PREFIX/include" LIBSQLITE3_LIBS="-lsqlite3"
            export BZIP2_CFLAGS="-I$PREFIX/include" BZIP2_LIBS="-lbz2"
            export LIBLZMA_CFLAGS="-I$PREFIX/include" LIBLZMA_LIBS="-llzma"
            export LIBZSTD_CFLAGS="-I$PREFIX/include" LIBZSTD_LIBS="-lzstd"
            build_triplet=$("$host_python" -c 'import sysconfig; print(sysconfig.get_config_var("BUILD_GNU_TYPE"))')
            cd "$arm_build"
            "$source/configure" --host="$HOST" --build="$build_triplet" --with-build-python="$host_python" \
                --without-ensurepip --enable-shared --without-static-libpython --disable-test-modules \
                --with-openssl="$PREFIX"
            make -j2
            make -j2 install prefix="$prefix"
        )
        ;;
esac

result="$scratch/result"
"$compiler" -std=c11 -D_POSIX_C_SOURCE=200809L -O2 -fPIE -pie -Wl,-z,max-page-size=16384 \
    -I"$prefix/include/python3.14" -L"$prefix/lib" "$script_dir/native/python_launcher.c" \
    -lpython3.14 -o "$result/libsnaptok_python.so"
"$tools/llvm-strip" --strip-unneeded "$result/libsnaptok_python.so"
"$tools/llvm-strip" --strip-unneeded "$prefix/lib/libpython3.14.so"
"$compiler" --version > "$result/compiler.txt"
printf 'ABI=%s\nAPI=%s\nNDK=%s\nHOST=%s\nPYTHON=%s\n' \
    "$abi" "$api" "$ndk_version" "$build_host" "$version" > "$result/build-target.txt"
cp "$source/LICENSE" "$result/notices/CPython-LICENSE.txt"

# Preserve the sources and exact BeeWare recipes for the dependency binaries CPython uses.
# The OpenSSL and SQLite recipes share a checkout, as do the libffi and XZ recipes.
source_bundle="$result/corresponding-source"
mkdir "$source_bundle"
cp "$archives/Python-$version.tar.xz" "$source_bundle/"
while read -r name digest url; do
    fetch_verified "$url" "$digest" "$name"
    cp "$archives/$name" "$source_bundle/"
done <<'SOURCES'
bzip2-1.0.8.tar.gz ab5a03176ee106d3f0fa90e381da478ddae405918153cca248e682cd0c4a2269 https://sourceware.org/pub/bzip2/bzip2-1.0.8.tar.gz
libffi-3.4.4.tar.gz d66c56ad259a82cf2a9dfc408b32bf5da52371500b84745f7fb8b645712df676 https://github.com/libffi/libffi/releases/download/v3.4.4/libffi-3.4.4.tar.gz
openssl-3.5.9.tar.gz 603f5602e2eef00d77fbd429d34dcd5822bb301757a1bc9cdb24c670f1eb859a https://github.com/openssl/openssl/releases/download/openssl-3.5.9/openssl-3.5.9.tar.gz
sqlite-autoconf-3530400.tar.gz 0e9483900e92cd5de8fd48d16bf9200145a61f7fd5be542a5ac81d8a9516eb9c https://www.sqlite.org/2026/sqlite-autoconf-3530400.tar.gz
xz-5.4.6.tar.gz aeba3e03bf8140ddedf62a0a367158340520f6b384f75ca6045ccc6c0d43fd5c https://github.com/tukaani-project/xz/releases/download/v5.4.6/xz-5.4.6.tar.gz
zstd-1.5.7.tar.gz eb33e51f49a15e023950cd7825ca74a4a2b43db8354825ac24fc1b7ee09e6fa3 https://github.com/facebook/zstd/releases/download/v1.5.7/zstd-1.5.7.tar.gz
cpython-android-source-deps-dcea166d40d573e963a35435e48b047afe243c2d.tar.gz 74afea43b8d85b11bbd19d832ec228588225b197b1b7f8f0ae932315a9e4dfee https://codeload.github.com/beeware/cpython-android-source-deps/tar.gz/dcea166d40d573e963a35435e48b047afe243c2d
cpython-android-source-deps-65d87e392d69198f3dd1ed2feb3b5fcea1b029a6.tar.gz b9968d6de23b874a48472396388fef3fbe1ea3d70387d04636d677b7b2700de2 https://codeload.github.com/beeware/cpython-android-source-deps/tar.gz/65d87e392d69198f3dd1ed2feb3b5fcea1b029a6
cpython-android-source-deps-5521f2c16ee87dd7f9d081421351f675fac2ee45.tar.gz 34139b32c0ea68cdde8ec2e01c68b08cf1b67630e504092ce66578173b9c4acb https://codeload.github.com/beeware/cpython-android-source-deps/tar.gz/5521f2c16ee87dd7f9d081421351f675fac2ee45
cpython-android-source-deps-f4c94a0fbc359d17993547b66f0627d436f8897b.tar.gz e59dbf52195881d9a8ead72446b23a2cfbb9b3301b08d1fdaa09be99501c5670 https://codeload.github.com/beeware/cpython-android-source-deps/tar.gz/f4c94a0fbc359d17993547b66f0627d436f8897b
SOURCES

tar -xOf "$source_bundle/bzip2-1.0.8.tar.gz" bzip2-1.0.8/LICENSE > "$result/notices/bzip2-LICENSE.txt"
tar -xOf "$source_bundle/libffi-3.4.4.tar.gz" libffi-3.4.4/LICENSE > "$result/notices/libffi-LICENSE.txt"
tar -xOf "$source_bundle/openssl-3.5.9.tar.gz" openssl-3.5.9/LICENSE.txt > "$result/notices/OpenSSL-LICENSE.txt"
tar -xOf "$source_bundle/sqlite-autoconf-3530400.tar.gz" sqlite-autoconf-3530400/sqlite3.c \
    | sed -n '1,18p' > "$result/notices/SQLite-PUBLIC-DOMAIN.txt"
for licence in COPYING COPYING.GPLv2 COPYING.GPLv3 COPYING.LGPLv2.1; do
    tar -xOf "$source_bundle/xz-5.4.6.tar.gz" "xz-5.4.6/$licence" > "$result/notices/XZ-$licence.txt"
done
tar -xOf "$source_bundle/zstd-1.5.7.tar.gz" zstd-1.5.7/LICENSE > "$result/notices/Zstandard-LICENSE.txt"
tar -xOf "$source_bundle/cpython-android-source-deps-5521f2c16ee87dd7f9d081421351f675fac2ee45.tar.gz" \
    cpython-android-source-deps-5521f2c16ee87dd7f9d081421351f675fac2ee45/LICENSE > "$result/notices/BeeWare-LICENSE.txt"

"$host_python" - "$prefix" "$result" "$tools/llvm-readelf" "$machine" <<'PY'
import re
import shutil
import subprocess
import sys
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

prefix = Path(sys.argv[1])
result = Path(sys.argv[2])
readelf, machine = sys.argv[3:]
library = prefix / "lib"
stdlib = library / "python3.14"
files = sorted(path for path in library.glob("*.so*") if path.is_file())
files += sorted((library / "ossl-modules").glob("*.so"))
files += sorted((library / "engines-3").glob("*.so"))
excluded_roots = {"test", "idlelib", "tkinter", "turtledemo", "ensurepip"}
files += sorted(
    path for path in stdlib.rglob("*")
    if path.is_file()
    and "__pycache__" not in path.parts
    and "tests" not in path.parts
    and path.relative_to(stdlib).parts[0] not in excluded_roots
    and path.suffix not in {".pyc", ".pyo", ".a", ".o"}
)
assert stdlib / "encodings/__init__.py" in files, "Missing Python standard library"
assert library / "libpython3.14.so" in files, "Missing shared CPython library"
assert any(path.name.startswith("_ssl.") for path in files), "Missing Python TLS module"
assert any(path.name.startswith("zlib.") for path in files), "Missing Python ZIP support"

with (result / "elf-report.txt").open("w", encoding="utf-8") as report:
    elf_files = [result / "libsnaptok_python.so"]
    elf_files += [path for path in files if ".so" in path.suffixes and not path.is_symlink()]
    for path in elf_files:
        inspection = subprocess.check_output([readelf, "-h", "-l", "-d", "-W", path], text=True)
        actual_machine = re.search(r"^\s*Machine:\s*(.+)$", inspection, re.MULTILINE)
        segments = [line.split() for line in inspection.splitlines() if line.lstrip().startswith("LOAD ")]
        if (actual_machine is None or actual_machine[1] != machine or not segments
                or any(int(line[-1], 16) < 16384 for line in segments)):
            raise SystemExit(f"Wrong architecture or page alignment: {path.name}")
        report.write(f"=== {path.name} ===\n{inspection}\n")

with ZipFile(result / "python.zip", "w", compression=ZIP_DEFLATED, compresslevel=9) as output:
    aliases = {
        "libcrypto.so": "libcrypto_python.so", "libssl.so": "libssl_python.so",
        "libsqlite3.so": "libsqlite3_python.so", "libsqlite3.so.0": "libsqlite3_python.so",
    }
    for path in files:
        if not path.resolve().is_relative_to(prefix.resolve()):
            raise SystemExit(f"Unexpected Python symlink: {path}")
        # NativeExtractor recreates byte-identical aliases in the app-private runtime.
        if path.parent == library and path.name in aliases:
            canonical = library / aliases[path.name]
            if canonical in files and path.read_bytes() == canonical.read_bytes():
                continue
        entry = ZipInfo(path.relative_to(prefix).as_posix())
        entry.compress_type = ZIP_DEFLATED
        entry.compress_level = 9
        entry.external_attr = 0o100644 << 16
        with path.open("rb") as source, output.open(entry, "w") as target:
            shutil.copyfileobj(source, target)

with ZipFile(result / "python.zip") as packaged:
    bad = packaged.testzip()
    if bad is not None:
        raise SystemExit(f"Damaged Python ZIP entry: {bad}")
PY

(
    cd "$result"
    checksum libsnaptok_python.so python.zip SOURCE-INPUTS.tsv compiler.txt build-target.txt \
        elf-report.txt notices/* corresponding-source/* > SHA256SUMS
    checksum -c SHA256SUMS
)
mkdir "$output"
cp -R "$result/." "$output/"
