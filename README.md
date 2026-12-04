# SnapTok

The original SnapTok Android app and its build tooling are licensed under [GPL‑3.0-only](LICENSE). Third-party components retain their own licences. This grant covers the Android project. [Third-party notices](THIRD_PARTY_NOTICES.md)

## About

SnapTok **v2.0.0 Titanium Edition** is a private, commercial-grade Android media downloader and personal offline library built with Kotlin, Jetpack Compose, Room, WorkManager, Media3, and on-device `yt-dlp` + LGPL-2.1 FFmpeg 7.1.5 + CPython + QuickJS. It features a serene **Titanium Monochrome** design system (`Dark`, `AMOLED`, `Light`, plus optional Android 12+ dynamic colour) paired with **Apple + ColorOS 17 Living Flow** motion physics.

SnapTok has no accounts, no remote backend, no analytics, and no advertising. Built for Android 10–15+ (`arm64-v8a`, `armeabi-v7a`, `x86_64`, and universal APK) across phones, foldables, and tablets.

## Features

- **Broad public HTTPS & playlist downloads:** Save public videos, photo carousels, audio tracks, and playlists from TikTok, YouTube, Instagram, X, Facebook, Reddit, Twitch, Vimeo, SoundCloud, Bluesky, Pinterest, Threads, and 1,000+ `yt-dlp`-supported public HTTPS sites with strict SSRF and private-IP validation.
- **1-Tap Floating Capture & Instant Share:** Optional floating Titanium shutter with live size/visibility ColorOS pill sliders, damped spring edge-docking, instant browser URL-bar capture (Chrome, Brave, Firefox, Samsung Internet, Edge, Opera, Vivaldi, DuckDuckGo, Arc, Kiwi), and Share Sheet integration (`Instant background save` or compact `Quick options sheet`).
- **2-Tier Settings Architecture:**
  - **Everyday Settings:** Floating Save customisation, share behaviour, save folder & subfolder grouping, default quality, photo defaults, download notifications, Titanium theme (`System`/`Dark`/`AMOLED`/`Light`), independent `yt-dlp` engine updates, app updates, and storage cleanup.
  - **Advanced Settings (Power Users):** Per-platform presets, parallel downloads (`1–3`, auto-clamped to `1` on low-RAM devices), unmetered/charging/size limits, playlist mode & cap (`25/50/100`), `MP4`/`MKV` containers, `M4A (AAC)`/`Original` audio, lossless metadata embedding, sidecar `.srt`/`.vtt` subtitles, deterministic filename templates, AES-256-GCM **Cookies Vault**, guarded custom `yt-dlp` flags, and OEM battery reliability guide.
- **Personal Media Library:** Search, favourites, collections, list/grid views, integrated Media3 player, non-destructive trim/audio export, and targeted one-tap failure recovery.
- **Sub-45-Second 3-Step Setup:** Optional Titanium onboarding sheet with endowed progress bar for instant first-run configuration.

## Build & Validation

Open this directory in Android Studio, use JDK 17, and install SDK 35 / Build Tools 35.0.0. The checked-in Gradle wrapper pins Gradle 8.11.1 and its distribution SHA-256.

Prepare the pinned Android native inputs before building the APK ([Native build and assembly](docs/android-native-source.md)), or point `SNAPTOK_NATIVE_DIR` to a staged multi-ABI runtime tree.

```sh
sh scripts/build-local.sh :app:testDebugUnitTest :app:lintPreview :app:assemblePreview :app:assembleDebugAndroidTest \
  --no-daemon --no-parallel --max-workers=2
```

Offline Android 15 instrumentation suite on a disposable emulator ([Android validation](docs/android-ci.md)):

```sh
ANDROID_SERIAL=emulator-5554 sh scripts/test-android-offline.sh
```

Do not run two Gradle builds concurrently against the same checkout. Never commit signing keys, keystores, or `local.properties`.

## Architecture & Security

- **Room v5 (`downloads.db`)** with tested migrations from v1 through v5 (`MIGRATION_1_2` → `MIGRATION_4_5`).
- **Atomic publication:** MediaStore `IS_PENDING` publication (`Movies/SnapTok`, `Pictures/SnapTok`, `Music/SnapTok`, `Download/SnapTok`, plus optional platform/creator subfolders) and verified SAF partial-write-and-rename for custom user folders.
- **Encrypted Cookies Vault:** Netscape `cookies.txt` encrypted at rest with Android Keystore AES-256-GCM under `noBackupFilesDir/vault/`, materialised only as an owner-only (`0600`) temporary file for the duration of an extraction and zero-overwritten on exit.
- **Guarded Custom Flags:** `CustomArgsPolicy` tokenises and blocks command execution (`--exec`), plugins, external configs, arbitrary output paths, credential flags, external binaries, and positional URL smuggling.
- **Zero-paywall `Entitlements` hook:** Internal `Entitlements` boundary prepared for future trial/subscription plans with full access unlocked today.

## Release status

**Android 2.0.0 Titanium Edition, build 23** unifies SnapTok into one flagship Android downloader with Titanium Monochrome (`Dark`, `AMOLED`, `Light`, optional dynamic colour), Apple + ColorOS 17 Living Flow motion, multi-platform 1-tap floating capture, open public HTTPS + playlist support, Room v5 parallel download engine, AES-256-GCM Cookies Vault, guarded custom `yt-dlp` flags, 3-step onboarding, and 2-tier Everyday / Advanced Settings. Verified with **188 JVM/Robolectric unit tests**, **0 Preview lint errors**, and **32 offline Android 15 instrumentation tests** (`MigrationTest` v1→v5, `NativeEngineTest`, `MediaPipelineTest`, `ManualInputTest`, `LibraryFeatureTest`, `ShareActivityTest`, `FloatingSaveTest`, `RecoveryFlowTest`, `DownloadNavigationTest`, and more).

A separate local `ios/` implementation remains paused and is outside this Android update.

## Documentation and licence

See [MOBILE-DESIGN.md](MOBILE-DESIGN.md), [Android validation](docs/android-ci.md), [authorised use and privacy](docs/android-terms.md), and [third-party notices](THIRD_PARTY_NOTICES.md).
