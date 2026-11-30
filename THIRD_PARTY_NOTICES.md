# Third-party notices

This project depends on the following projects. Their licences remain applicable to their respective code and assets.

| Dependency | Licence | Source |
|---|---|---|
| youtubedl-android 0.18.1 (library/common/ffmpeg) | GPL-3.0 | [Pinned wrapper source and licence](https://github.com/yausername/youtubedl-android/tree/d725d5c9a18c3a99a13ee0308bf78275dc310760) |
| yt-dlp | Unlicense for the project; bundled components have separate terms | https://github.com/yt-dlp/yt-dlp |
| FFmpeg 7.1.1 native package | GPL-enabled build and bundled-library terms | [FFmpeg licensing](https://ffmpeg.org/legal.html) |
| AndroidX Media3 1.6.1 | Apache-2.0 | https://github.com/androidx/media |
| AndroidX / Jetpack | Apache-2.0 | https://android.googlesource.com/platform/frameworks/support/ |
| Kotlin / kotlinx.coroutines | Apache-2.0 | https://github.com/JetBrains/kotlin |
| Jackson | Apache-2.0 | https://github.com/FasterXML/jackson |
| Commons IO | Apache-2.0 | https://commons.apache.org/proper/commons-io/ |
| ZIPFoundation 0.9.20 (iOS photo packages) | MIT | https://github.com/weichsel/ZIPFoundation/tree/0.9.20 |

The native wrapper contains a Python runtime and dependencies with their own licences. A complete transitive licence inventory and corresponding-source package must be prepared before distributing publicly. This notice is not a substitute for those obligations. No upstream app UI or branding was copied. SnapTok is not affiliated with TikTok, SnapTik or ByteDance.

## Pinned extractor payload

`app/src/main/res/raw/ytdlp` overrides the wrapper's older bundled payload with the official yt-dlp 2026.11.23 Python zip executable. Source and licence: https://github.com/yt-dlp/yt-dlp/tree/2026.11.23 . Binary: https://github.com/yt-dlp/yt-dlp/releases/download/2026.11.23/yt-dlp . Verified SHA-256 from GitHub release metadata: `e8665ed64d6b9172773e812f891fb707a0cb1ee8d9ef4fc1acb00cabee4c5256`.

## Native runtime in Android Preview 0.6.6

The bundled FFmpeg executable enables GPL and version 3 components and links to libraries including x264 and x265. The wrapper also supplies CPython 3.12.11 and QuickJS 2025-04-26. The files for ARM64, ARMv7 and x86-64 match the pinned wrapper's native payloads. The pinned wrapper tag contains those binaries and general build guides. The exact Termux revision, patches, per-ABI dependency versions and assembly commands for those binaries remain unconfirmed. Upstream is tracking the missing build provenance. [Upstream 0.18.1 build provenance](https://github.com/yausername/youtubedl-android/issues/358) · [Upstream clarification](https://github.com/yausername/youtubedl-android/issues/363#issuecomment-5498971934)

The original SnapTok Android code is licensed under [GPL‑3.0-only](LICENSE). Public APK distribution requires access to the corresponding source and applicable notices for the exact payloads shipped. [GPLv3 sections 5 and 6](https://opensource.org/license/gpl-3.0)

The [native runtime source record](docs/android-native-source.md) identifies verified upstream archives and candidate inputs for a replacement build.
