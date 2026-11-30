#!/usr/bin/env python3
"""Opt-in live Android provider smoke checks on a fresh disposable emulator."""

import argparse
from dataclasses import dataclass
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys


@dataclass(frozen=True)
class Fixture:
    platform: str
    url: str
    audio: bool = False
    images: int = 0
    slideshow_only: bool = False


# Historically validated video samples (docs/v0.4-validation.md) and TikTok album (docs/v0.5-photo-posts.md).
FIXTURES = {
    "tiktok": Fixture("TikTok", "https://www.tiktok.com/@patroxofficial/video/6742501081818877190", audio=True),
    "x": Fixture("X", "https://x.com/TopHeroes_/status/2001950365332455490", audio=True),
    "instagram": Fixture("Instagram", "https://www.instagram.com/p/Chunk8-jurw/"),
    "youtube": Fixture("YouTube", "https://www.youtube.com/watch?v=jNQXAC9IVRw", audio=True),
    "youtube-long": Fixture("YouTube", "https://www.youtube.com/watch?v=aqz-KE-bpKQ", audio=True),
    "facebook": Fixture("Facebook", "https://www.facebook.com/reel/1195289147628387", audio=True),
    "reddit": Fixture("Reddit", "https://www.reddit.com/comments/90bu6w/"),
    "twitch": Fixture("Twitch", "https://clips.twitch.tv/ObeseAlertBobaDoggo", audio=True),
    "twitch-vod": Fixture("Twitch", "https://www.twitch.tv/videos/1832066494", audio=True),
    "tiktok-album": Fixture("TikTok", "https://vt.tiktok.com/ZSbQFueH8/", audio=True, images=10),
    "tiktok-slideshow": Fixture("TikTok", "https://www.tiktok.com/@techserks/photo/7676012424734051606", audio=True, images=10, slideshow_only=True),
    "instagram-gallery": Fixture("Instagram", "https://www.instagram.com/p/BoHk1haB5tM/", images=5, slideshow_only=True),
    "x-gallery": Fixture("X", "https://x.com/perrypumas/status/894001459754180609", images=4, slideshow_only=True),
    "facebook-gallery": Fixture("Facebook", "https://www.facebook.com/media/set/?set=a.10152716010956729&type=3", images=6, slideshow_only=True),
    "reddit-gallery": Fixture("Reddit", "https://www.reddit.com/gallery/hrrh23", images=3, slideshow_only=True),
    "youtube-gallery": Fixture("YouTube", "https://www.youtube.com/post/UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1", images=5, slideshow_only=True),
}
VIDEO_SOURCES = ("tiktok", "x", "instagram", "youtube", "facebook", "reddit", "twitch")
GALLERY_PROBES = ("instagram-gallery", "x-gallery", "facebook-gallery", "reddit-gallery", "youtube-gallery")
RUNNER = "app.snaptok.test/androidx.test.runner.AndroidJUnitRunner"
RESULT = re.compile(
    r"^INSTRUMENTATION_STATUS: snaptokLiveMedia="
    r"(video=1 audio=[01] duration_ms=[0-9]+ mode=(?:video|album|slideshow)"
    r" slides=[0-9]+ published_images=[0-9]+ attempts=[0-9]+)$", re.MULTILINE
)
FAILURE = re.compile(
    r"^INSTRUMENTATION_STATUS: snaptokLiveFailure=([a-z0-9_]+)$", re.MULTILINE
)
ASSERTION_FAILURE = re.compile(r"SNAPTOK_LIVE_FAILURE ([a-z0-9_]+)")
CLEANUP = re.compile(r"^INSTRUMENTATION_STATUS: snaptokLiveCleanup=(confirmed|unconfirmed)$", re.MULTILINE)
JOB = re.compile(
    r"^INSTRUMENTATION_STATUS: snaptokLiveJob="
    r"(state=(?:queued|downloading|saving|retrying|saved|failed|cancelled) attempts=[0-9]+)$", re.MULTILINE
)


@dataclass(frozen=True)
class ProbeResult:
    outcome: str
    detail: str
    abort_remaining: bool = False


def run(command, seconds):
    return subprocess.run(command, capture_output=True, text=True, errors="replace", timeout=seconds, check=False)


def test_fixture(adb, name):
    fixture = FIXTURES[name]
    prefix = "SNAPTOK_" + name.upper().replace("-", "_")
    url = os.environ.get(prefix + "_URL", fixture.url)
    if not url.strip():
        return ProbeResult("FAIL", "empty_fixture_url")
    default_timeout = 600 if name == "youtube-long" else 240 if fixture.images else 180
    timeout = os.environ.get(prefix + "_TIMEOUT_SECONDS", str(default_timeout))
    if re.fullmatch(r"[0-9]{2,3}", timeout) is None or not 30 <= int(timeout) <= 900:
        return ProbeResult("FAIL", "invalid_fixture_deadline")
    method = "optionalLiveAlbum" if fixture.images else "optionalLiveDownload"
    arguments = [
        "am", "instrument", "-w", "-r",
        "-e", "class", "app.snaptok.download.LiveSourceTest#" + method,
        "-e", "expectedPlatform", fixture.platform, "-e", "timeoutSeconds", timeout,
    ]
    if fixture.images:
        count = os.environ.get(prefix + "_IMAGES", str(fixture.images))
        seconds = os.environ.get(prefix + "_SLIDE_SECONDS", "3")
        if count not in {str(i) for i in range(1, 51)} or seconds not in {str(i) for i in range(2, 11)}:
            return ProbeResult("FAIL", "invalid_album_expectations")
        arguments += [
            "-e", "photoUrl", url, "-e", "expectedImages", count,
            "-e", "slideSeconds", seconds, "-e", "slideshowOnly", str(fixture.slideshow_only).lower(),
            "-e", "requireAudio", str(fixture.audio).lower(),
        ]
    else:
        audio = os.environ.get(prefix + "_REQUIRE_AUDIO", str(fixture.audio).lower())
        if audio not in {"true", "false"}:
            return ProbeResult("FAIL", "invalid_audio_expectation")
        arguments += ["-e", "mediaUrl", url, "-e", "requireAudio", audio]
    try:
        result = run(adb + ["shell", shlex.join(arguments + [RUNNER])], int(timeout) + 45)
    except subprocess.TimeoutExpired as error:
        partial = error.stdout or ""
        if isinstance(partial, bytes):
            partial = partial.decode("utf-8", errors="replace")
        output = partial.replace("\r", "")
        return ProbeResult("TIMEOUT", detail_with_state(output, "instrumentation_deadline"), abort_remaining=True)
    output = result.stdout.replace("\r", "")
    if (
        result.returncode != 0
        or "INSTRUMENTATION_FAILED" in output
        or re.search(r"^INSTRUMENTATION_CODE: -1$", output, re.MULTILINE) is None
    ):
        return ProbeResult("INCOMPLETE", detail_with_state(output, "missing_instrumentation_result"), abort_remaining=True)
    cleanup = CLEANUP.findall(output)
    started_work = JOB.search(output) is not None or FAILURE.search(output) is not None
    recovery_uncertain = "unconfirmed" in cleanup or (started_work and cleanup != ["confirmed"])
    if re.search(r"^INSTRUMENTATION_STATUS_CODE: -[34]$", output, re.MULTILINE):
        return ProbeResult("SKIP", "instrumentation_skipped", recovery_uncertain)
    failure = FAILURE.search(output) or ASSERTION_FAILURE.search(output)
    if failure:
        outcome = "TIMEOUT" if failure.group(1) == "download_timeout" else "FAIL"
        return ProbeResult(outcome, detail_with_state(output, "instrumentation_test_failed"), recovery_uncertain)
    if "FAILURES!!!" in output or re.search(r"^INSTRUMENTATION_STATUS_CODE: -[12]$", output, re.MULTILINE):
        return ProbeResult("FAIL", detail_with_state(output, "instrumentation_test_failed"), recovery_uncertain)
    matches = RESULT.findall(output)
    if re.search(r"^OK \(1 test\)$", output, re.MULTILINE) is None or len(matches) != 1 or cleanup != ["confirmed"]:
        return ProbeResult("INCOMPLETE", detail_with_state(output, "missing_completed_test_or_media_receipt"), cleanup != ["confirmed"])
    return ProbeResult("PASS", matches[0])


def detail_with_state(output, runner_detail):
    pieces = []
    failed = FAILURE.search(output) or ASSERTION_FAILURE.search(output)
    if failed:
        pieces.append(failed.group(1))
        if runner_detail != "instrumentation_test_failed":
            pieces.append(runner_detail)
    else:
        pieces.append(runner_detail)
    job = JOB.findall(output)
    if job:
        pieces.append(job[-1])
    cleanup = CLEANUP.findall(output)
    if cleanup:
        pieces.append("cleanup=" + cleanup[-1])
    return " ".join(pieces)


def main():
    parser = argparse.ArgumentParser(
        description=__doc__,
        epilog=(
            "Build first with scripts/build-local.sh :app:assembleDebug :app:assembleDebugAndroidTest. "
            "Set ANDROID_SERIAL explicitly. Override a fixture with SNAPTOK_<SOURCE>_URL "
            "(hyphens become underscores). Video overrides can set _REQUIRE_AUDIO=true or false. "
            "Photo overrides can set _IMAGES and _SLIDE_SECONDS. "
            "Set _TIMEOUT_SECONDS to 30–900 for a named case. 'youtube-long' is a separate opt-in case."
        )
    )
    parser.add_argument("--source", action="append", choices=FIXTURES, help="run an individual case (repeatable)")
    parser.add_argument("--include-album", action="store_true", help="also test the TikTok album with images and soundtrack")
    parser.add_argument("--probe-galleries", action="store_true", help="also probe IG, X, FB, Reddit and YouTube slideshows without music")
    arguments = parser.parse_args()

    root = Path(__file__).resolve().parent.parent
    sdk = Path(os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME") or root / "work/toolchain/android-sdk")
    serial = os.environ.get("ANDROID_SERIAL", "").strip()
    if not serial:
        parser.error("set ANDROID_SERIAL to a fresh disposable emulator")
    adb = [str(sdk / "platform-tools/adb"), "-s", serial]
    try:
        qemu = run(adb + ["shell", "getprop", "ro.kernel.qemu"], 15)
        if qemu.returncode != 0 or qemu.stdout.strip() != "1":
            parser.error("live smoke checks require a reachable disposable Android emulator")
        abi = run(adb + ["shell", "getprop", "ro.product.cpu.abi"], 15).stdout.strip()
        if abi not in {"arm64-v8a", "armeabi-v7a", "x86_64"}:
            parser.error("the selected emulator has no supported Debug APK ABI")
        build_dir = Path((root / "work/build-directory.txt").read_text().strip())
    except (OSError, subprocess.TimeoutExpired):
        parser.error("could not read the Android build or connect to the emulator")

    apks = (
        build_dir / "outputs/apk/debug" / f"app-{abi}-debug.apk",
        build_dir / "outputs/apk/androidTest/debug/app-debug-androidTest.apk",
    )
    if not all(apk.is_file() for apk in apks):
        parser.error("build the Debug and AndroidTest APKs before running live smoke checks")
    try:
        for apk in apks:
            installed = run(adb + ["install", "--no-streaming", "-r", "-t", str(apk)], 120)
            if installed.returncode != 0 or "Success" not in installed.stdout.splitlines():
                parser.error("could not install the current Debug and AndroidTest APKs on the emulator")
    except (OSError, subprocess.TimeoutExpired):
        parser.error("APK installation did not complete on the emulator")

    cases = list(arguments.source or VIDEO_SOURCES)
    if arguments.include_album:
        cases.append("tiktok-album")
    if arguments.probe_galleries:
        cases.extend(GALLERY_PROBES)

    failed = False
    aborted = False
    for name in dict.fromkeys(cases):
        if aborted:
            result = ProbeResult("NOT RUN", "previous_case_left_unconfirmed_state")
        else:
            try:
                result = test_fixture(adb, name)
            except OSError:
                result = ProbeResult("INCOMPLETE", "emulator_connection_error", abort_remaining=True)
        print(f"{name:20} {result.outcome:10} {result.detail}", flush=True)
        failed |= result.outcome != "PASS"
        aborted |= result.abort_remaining
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
