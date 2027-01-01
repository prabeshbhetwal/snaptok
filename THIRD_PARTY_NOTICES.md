# Third-party notices

This project depends on the following projects. Their licences remain applicable to their respective code and assets.

| Dependency | Licence | Source |
|---|---|---|
| yt-dlp 2026.12.12 and EJS 0.9.0 | Unlicense | [yt-dlp licence](licences/android/yt-dlp.txt) · [EJS licence](licences/android/yt-dlp-ejs.txt) |
| FFmpeg and FFprobe 7.1.5 | LGPL-2.1-or-later, standalone executables | [FFmpeg licensing](https://ffmpeg.org/legal.html) |
| QuickJS 2025-04-26 | MIT | [QuickJS source](https://bellard.org/quickjs/) |
| CPython 3.14.10 and its native dependencies | Python Software Foundation licence and component terms | [CPython source](https://www.python.org/downloads/release/python-31410/) · [Dependency build sources](https://github.com/beeware/cpython-android-source-deps/releases) |
| AndroidX Media3 1.6.1 | Apache-2.0 | https://github.com/androidx/media |
| OkHttp 4.12.0 and Okio | Apache-2.0 | [OkHttp](https://github.com/square/okhttp) · [Okio](https://github.com/square/okio) |
| AndroidX / Jetpack | Apache-2.0 | https://android.googlesource.com/platform/frameworks/support/ |
| Haze 1.6.10 | Apache-2.0 | [Licence shipped in the Android package](app/src/main/assets/open-source/haze.txt) · [Source](https://github.com/chrisbanes/haze/tree/1.6.10) |
| Kotlin / kotlinx.coroutines | Apache-2.0 | https://github.com/JetBrains/kotlin |
| Bouncy Castle OpenPGP 1.87 (bcpg, bcprov and bcutil) | MIT | [Licence shipped in the Android package](app/src/main/assets/open-source/bouncy-castle.txt) · [Source](https://github.com/bcgit/bc-java/tree/r1rv87) |
| ZIPFoundation 0.9.20 (iOS photo packages) | MIT | https://github.com/weichsel/ZIPFoundation/tree/0.9.20 |

The Android package includes native component notices under `assets/open-source/`. SnapTok is an independent project.

## Pinned extractor payload

`app/src/main/res/raw/ytdlp` contains the official yt-dlp 2026.12.12 Python zip executable. The zip records producing commit `0a046790f7f0bbf3b8e8e5d518ed3e1d4f7beb2e` and includes EJS 0.9.0. Its SHA-256 matches GitHub release metadata, `64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf`. [Producing source](https://github.com/yt-dlp/yt-dlp/tree/0a046790f7f0bbf3b8e8e5d518ed3e1d4f7beb2e) · [Release](https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.12) · [EJS 0.9.0](https://github.com/yt-dlp/ejs/tree/5af8de3bb853104ef77f0718d3f08cd75e7735f6)

## Native runtime in Android Preview

Android Preview builds 19 and later use pinned FFmpeg, FFprobe, CPython and QuickJS inputs for ARM64, ARMv7 and x86-64. FFmpeg is built without GPL or nonfree components. Python uses the Android system certificates. Earlier Preview builds through build 18 used youtubedl-android 0.18.1 and its prebuilt native executables. [Native source and build steps](docs/android-native-source.md)

The original SnapTok Android code is licensed under [GPL‑3.0-only](LICENSE). Public APK distribution requires access to the corresponding source and applicable notices for the exact payloads shipped. [GPLv3 sections 5 and 6](https://opensource.org/license/gpl-3.0)
