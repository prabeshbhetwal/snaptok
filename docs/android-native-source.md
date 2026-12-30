# Android native runtime source

Preview build 19 uses an in-app process runner, pinned CPython, FFmpeg, FFprobe and QuickJS, and the official yt-dlp zip. Earlier builds through build 18 used prebuilt native payloads from youtubedl-android 0.18.1. Their producing Termux revision and native dependency manifests remain unconfirmed. [Earlier wrapper provenance](https://github.com/yausername/youtubedl-android/issues/358)

## Native inputs

Build 19 launches the executables installed by Android and extracts Python libraries into a version-specific private directory. The native launcher creates a separate process group for cancellation. FFmpeg works on local inputs, while yt-dlp handles network transfers with Android’s system certificates. Formats that require a network-enabled FFmpeg may be unavailable. The app licence is [GPL‑3.0-only](../LICENSE).

| Component | Candidate source and integration evidence |
|---|---|
| CPython | The official 3.14.10 ARM64 embeddable archive matched the published SHA-256 `423c80b957330cf0ebb92b9b20f2294c292144a441bdb0ceb8c69d14928e569b`. It contains headers, `libpython3.14.so`, the standard library, OpenSSL and SQLite libraries, and the Android build scripts. The archive provides an embeddable library. SnapTok still needs a source-built launcher and a packaged Python filesystem layout tested with yt-dlp. The tagged `Android/android.py` supports `aarch64-linux-android`, `arm-linux-androideabi` and `x86_64-linux-android`, so the source build path covers SnapTok's three active ABIs despite the two downloadable Python packages. [Official archives](https://www.python.org/downloads/release/python-31410/) · [Android build guide](https://github.com/python/cpython/blob/v3.14.10/Android/README.md) · [Architecture list](https://github.com/python/cpython/blob/v3.14.10/Android/android.py) |
| CPython native dependencies | CPython's build script pins BeeWare release tags `bzip2-1.0.8-3`, `libffi-3.4.4-3`, `openssl-3.5.9-0`, `sqlite-3.53.4-0`, `xz-5.4.6-1` and `zstd-1.5.7-2`. Record the exact sources and patches at those tags for dependencies actually included in the APK. The inspected OpenSSL, SQLite and Zstandard releases have artefacts for all three SnapTok ABIs. [BeeWare releases](https://github.com/beeware/cpython-android-source-deps/releases) · [Example tagged build workflow](https://github.com/beeware/cpython-android-source-deps/blob/openssl-3.5.9-0/.github/workflows/release.yaml) |
| FFmpeg and FFprobe | FFmpeg 7.1.5 is a candidate from the existing 7.1 release line. Build both executables from verified sources for all three ABIs, retaining checksums, build commands, configuration and every linked dependency's source and notices. A smaller LGPL configuration without optional GPL libraries is worth testing because SnapTok uses FFmpeg chiefly for stream merging, remuxing and audio extraction. Verify formats, protocols and track preservation against the actual app before adopting that configuration. [FFmpeg source downloads](https://ffmpeg.org/download.html#release_7.1) · [FFmpeg licence guidance](https://ffmpeg.org/legal.html) |
| QuickJS | The official candidate source archive for the same 2025-04-26 version returned SHA-256 `2f20074c25166ef6f781f381c50d57b502cb85d470d639abccebbef7954c83bf`. It includes the MIT licence, build instructions and interpreter sources. Build and test `qjs` for each active ABI. [QuickJS project](https://bellard.org/quickjs/) · [Pinned source archive](https://bellard.org/quickjs/quickjs-2025-04-26.tar.xz) |
| yt-dlp and EJS | The current zip executable is yt-dlp 2026.12.12 with bundled EJS 0.9.0, verified by inspecting the archive and matching upstream's release SHA-256. Record both upstream source trees and their respective notices in the source package. [yt-dlp release](https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.12) · [EJS 0.9.0](https://github.com/yt-dlp/ejs/tree/0.9.0) |

The tagged CPython Android toolchain script uses NDK `27.3.13750724` and Android API 24 by default. SnapTok requires API 29. The prototype uses that NDK with API 29. [Pinned CPython toolchain settings](https://github.com/python/cpython/blob/v3.14.10/Android/android-env.sh)

## Build the Android runtime

The scripts use NDK `27.3.13750724` and API 29. Run them from the repository root with a compatible macOS or Linux host, the Android SDK and Python 3 available. Use a new output directory for each build.

```sh
sdk="$PWD/work/toolchain/android-sdk"
mkdir -p work/native-build/media work/native-build/python
for abi in arm64-v8a armeabi-v7a x86_64; do
  sh scripts/build-android-native-components.sh "$sdk/ndk/27.3.13750724" "work/native-build/media/$abi" "$abi"
  sh scripts/build-android-python.sh "$sdk" "work/native-build/python/$abi" "$abi"
done
sh scripts/assemble-android-runtime.sh work/native-build/media work/native-build/python work/native-runtime
sh scripts/build-local.sh :app:testDebugUnitTest :app:lintPreview :app:assemblePreview
```

The build scripts verify the pinned inputs and retain source archives, licences, configuration, toolchain details and output hashes. FFmpeg’s 7.1.5 archive was also verified against its release signing key. The assembler checks each staged manifest before copying assets into the APK input tree. Set `SNAPTOK_NATIVE_DIR` if you assemble the tree elsewhere. [Component build script](../scripts/build-android-native-components.sh) · [Python build script](../scripts/build-android-python.sh) · [FFmpeg release verification](https://ffmpeg.org/download.html#releases)

Build 26 strips unneeded Python symbols and stores each identical library once. On first use the app restores the loader’s alternative filenames in private storage. Each architecture-specific installer includes its own Python archive. The universal installer carries all three. FFprobe remains available for stream verification and original audio.

Build checks cover FFmpeg, FFprobe, QuickJS and Python for all three APK architectures. Runtime execution on a device must also be checked for supported formats and upgrade behaviour.

The standalone ARM64 proof ran the pinned Python and yt-dlp on Android 15, verified QuickJS, and used local FFmpeg to merge H.264 and AAC and extract an AAC track. The instrumented app checks use the same app runtime entry point for native startup and a synthetic merge.

## Build and release sequence

1. Assemble the APK and use `sh scripts/package-android-source.sh GIT_REVISION MEDIA_BUILD_ROOT PYTHON_BUILD_ROOT NEW_SOURCE_TARBALL` with the same input directories and exact Android source commit. Publish the corresponding-source tarball and notices beside the APK. [GPLv3 source distribution](https://www.gnu.org/licenses/gpl-3.0.en.html#section6)
2. Keep `app.snaptok` and the installed Preview signing certificate. Set a build code higher than the existing Preview installations targeted by the feed. Test a fresh install and an in-place upgrade from the existing Preview. Include a device that has already extracted the old Python and FFmpeg payloads into app storage. Verify that the engine runs the replacement payloads and that the Library's saved media remains playable.
3. Run unit tests, Preview lint and assembly, and the offline Android suite on a fresh disposable emulator. Verify extractor startup, cancellation, FFmpeg merge and audio extraction, and slideshow audio. Exercise the retained source routes using downloads authorised by the platform and the rights holder, or controlled fixtures. Inspect the final APKs for the intended ABIs, chosen payload hashes and notices.
4. Verify the signed APK and matching source assets from the public GitHub release before publishing the Preview feed. Repeat the in-app update with a seeded Library against the public feed. [Preview update process](android-updates.md)
