#!/usr/bin/env python3
"""Check the native payload and byte budget of an assembled SnapTok APK."""

import argparse
from pathlib import Path
import zipfile


ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64")
EXECUTABLES = ("libsnaptok_python.so", "libqjs.so", "libffmpeg.so", "libffprobe.so")
NOTICES = ("SnapTok-GPL-3.0.txt", "THIRD_PARTY_NOTICES.md", "FFmpeg-LGPL-2.1.txt",
           "QuickJS-LICENSE.txt", "python/CPython-LICENSE.txt", "yt-dlp.txt",
           "yt-dlp-ejs.txt", "bouncy-castle.txt")
# Build 26 retains FFprobe on every target with headroom for engine updates.
MAX_APK_BYTES = {
    "universal": 96_000_000,
    "arm64-v8a": 40_000_000,
    "armeabi-v7a": 43_000_000,
    "x86_64": 41_000_000,
}
TELEMETRY_MARKERS = (
    "io.sentry.", "com.google.firebase.analytics.", "com.google.firebase.crashlytics.",
    ".ingest.sentry.io/", ".ingest.us.sentry.io/", ".ingest.de.sentry.io/",
)


def check_apk(path, target):
    expected_abis = set(ABIS if target == "universal" else (target,))
    with zipfile.ZipFile(path) as apk:
        files = [entry for entry in apk.infolist() if not entry.is_dir()]
        names = {entry.filename for entry in files if entry.file_size}
        for notice in NOTICES:
            if f"assets/open-source/{notice}" not in names:
                raise ValueError(f"Missing notice: {notice}")
        for profile in ("baseline.prof", "baseline.profm"):
            if f"assets/dexopt/{profile}" not in names:
                raise ValueError(f"Missing baseline profile: {profile}")
        for entry in files:
            is_dex = entry.filename.startswith("classes") and entry.filename.endswith(".dex")
            if not is_dex and entry.filename not in ("AndroidManifest.xml", "resources.arsc"):
                continue
            data = apk.read(entry)
            for marker in TELEMETRY_MARKERS:
                if (marker.encode() in data or marker.encode("utf-16le") in data
                        or (is_dex and marker.replace(".", "/").encode() in data)):
                    raise ValueError("Public builds must exclude telemetry")
        payload = [
            entry for entry in files
            if entry.filename.startswith(("assets/native-runtime/", "lib/"))
        ]
        by_name = {entry.filename: entry for entry in payload}
        if len(by_name) != len(payload):
            raise ValueError("Duplicate native runtime entries")

        archives = {name for name in by_name if name.startswith("assets/native-runtime/")}
        expected_archives = {f"assets/native-runtime/{abi}/python.zip" for abi in expected_abis}
        if archives != expected_archives:
            raise ValueError(
                f"Python archives: missing {sorted(expected_archives - archives)}, "
                f"unexpected {sorted(archives - expected_archives)}"
            )

        lib_abis = {name.split("/")[1] for name in by_name if name.startswith("lib/")}
        if lib_abis != expected_abis:
            raise ValueError(f"Library ABIs: expected {sorted(expected_abis)}, found {sorted(lib_abis)}")
        required = expected_archives | {
            f"lib/{abi}/{library}" for abi in expected_abis for library in EXECUTABLES
        }
        for name in sorted(required):
            if name not in by_name or by_name[name].file_size == 0:
                raise ValueError(f"Missing or empty native runtime file: {name}")

    size = path.stat().st_size
    budget = MAX_APK_BYTES[target]
    if size > budget:
        raise ValueError(f"{target} APK measured {size:,} bytes, over its {budget:,}-byte budget")
    print(f"{target}: {size:,} bytes ({budget:,}-byte budget)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=MAX_APK_BYTES)
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    try:
        check_apk(args.apk, args.target)
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        parser.exit(1, f"{args.apk}: {error}\n")


if __name__ == "__main__":
    main()
