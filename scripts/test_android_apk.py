from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile


CHECK = Path(__file__).with_name("check-android-apk.py")
ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64")


class ApkPayloadTest(unittest.TestCase):
    def check(self, target, included, *, foreign_archive=None, foreign_lib=None, missing_lib=None,
              oversize=False, no_notices=False, telemetry=False, no_profile=False, report_url=False):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory, "fixture.apk")
            with zipfile.ZipFile(apk, "w") as package:
                if not no_notices:
                    for name in ("SnapTok-GPL-3.0.txt", "THIRD_PARTY_NOTICES.md", "FFmpeg-LGPL-2.1.txt",
                                 "QuickJS-LICENSE.txt", "python/CPython-LICENSE.txt", "yt-dlp.txt",
                                 "yt-dlp-ejs.txt", "bouncy-castle.txt"):
                        package.writestr("assets/open-source/" + name, b"notice")
                if not no_profile:
                    for name in ("baseline.prof", "baseline.profm"):
                        package.writestr("assets/dexopt/" + name, b"profile")
                if report_url:
                    package.writestr("resources.arsc", "https://fixture.ingest.sentry.io/1".encode("utf-16le"))
                if telemetry:
                    package.writestr("classes2.dex", b"Lio/sentry/Test;")
                for abi in included:
                    package.writestr(f"assets/native-runtime/{abi}/python.zip", b"archive")
                    for library in ("libsnaptok_python.so", "libqjs.so", "libffmpeg.so", "libffprobe.so"):
                        if library != missing_lib:
                            package.writestr(f"lib/{abi}/{library}", b"executable")
                if foreign_archive:
                    package.writestr(f"assets/native-runtime/{foreign_archive}/python.zip", b"archive")
                if foreign_lib:
                    package.writestr(f"lib/{foreign_lib}/libffprobe.so", b"executable")
            if oversize:
                # A sparse prefix increases measured size while preserving the ZIP entries.
                data = apk.read_bytes()
                with apk.open("wb") as padded:
                    padded.seek(40_000_000)
                    padded.write(data)
            return subprocess.run(
                [sys.executable, CHECK, target, apk], capture_output=True, text=True, check=False
            )

    def test_universal_and_single_abi_payloads(self):
        for target in ("universal",) + ABIS:
            with self.subTest(target=target):
                included = ABIS if target == "universal" else (target,)
                result = self.check(target, included)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn("bytes", result.stdout)

    def test_arm64_rejects_build_25_foreign_archives(self):
        for foreign in ABIS[1:]:
            with self.subTest(foreign=foreign):
                result = self.check(ABIS[0], ABIS[:1], foreign_archive=foreign)
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"assets/native-runtime/{foreign}/python.zip", result.stderr)

    def test_arm64_rejects_foreign_libraries(self):
        result = self.check(ABIS[0], ABIS[:1], foreign_lib=ABIS[2])
        self.assertEqual(result.returncode, 1)
        self.assertIn("Library ABIs:", result.stderr)

    def test_universal_requires_all_archives(self):
        result = self.check("universal", ABIS[:2])
        self.assertEqual(result.returncode, 1)
        self.assertIn("missing ['assets/native-runtime/x86_64/python.zip']", result.stderr)

    def test_ffprobe_is_required(self):
        result = self.check(ABIS[0], ABIS[:1], missing_lib="libffprobe.so")
        self.assertEqual(result.returncode, 1)
        self.assertIn("libffprobe.so", result.stderr)

    def test_notices_and_public_telemetry_exclusion(self):
        self.assertIn("Missing notice", self.check(ABIS[0], ABIS[:1], no_notices=True).stderr)
        self.assertIn("exclude telemetry", self.check(ABIS[0], ABIS[:1], telemetry=True).stderr)

    def test_missing_startup_profile_and_embedded_diagnostics_endpoint_are_rejected(self):
        self.assertIn("Missing baseline profile", self.check(ABIS[0], ABIS[:1], no_profile=True).stderr)
        self.assertIn("exclude telemetry", self.check(ABIS[0], ABIS[:1], report_url=True).stderr)

    def test_correct_payload_still_has_a_size_budget(self):
        result = self.check(ABIS[0], ABIS[:1], oversize=True)
        self.assertEqual(result.returncode, 1)
        self.assertIn("over its 40,000,000-byte budget", result.stderr)


if __name__ == "__main__":
    unittest.main()
