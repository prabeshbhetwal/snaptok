# SnapTok

The original SnapTok Android app and its build tooling are licensed under [GPL‑3.0-only](LICENSE). Third-party components retain their own licences. This grant covers the Android project. [Third-party notices](THIRD_PARTY_NOTICES.md)

## About

SnapTok organises videos, photos and audio in an Android Library. The public Preview imports files you choose in Android or share directly to SnapTok. For social posts, use the platform’s own download or export feature, then import the resulting media. SnapTok has no account, backend, analytics or advertising.

Built for Android 10+. The first target phone is a Samsung Galaxy S24 Ultra.

## Features

- Import supported media from Android Files or the Android share sheet.
- Keep selected images as originals or make a slideshow from them.
- Library with search, favourites, collections, list/grid views and an integrated player.
- Media tools that export trimmed or audio-only copies without changing originals.
- Gallery or custom folder storage, with size preferences and temporary-file cleanup.

## How to use

Only download, edit or share content you are legally allowed to use. Follow applicable law and the source platform’s terms. [Authorised use and Android privacy](docs/android-terms.md)

1. From an existing Preview, open **Settings → App updates → Check for app update**. Confirm **Update** in Android to keep your Library. [Preview release setup](docs/android-updates.md)
2. Save or export media through the platform’s own app or website, when available for your post. [Platform download and export options](docs/android-platform-permissions.md)
3. Open SnapTok, tap **Import files**, select the media in Android, then confirm **Import selected files**. You can also share actual media files to SnapTok from another app.
4. Open the result from **Library**. Use the available player, sharing and export actions. You can remove an entry from history and choose separately whether to delete the saved file.

The default Gallery destinations are **Movies/SnapTok**, **Pictures/SnapTok** and **Music/SnapTok**. You can choose a different folder in Settings. The public Save screen opens supported post links so you can use the platform’s own controls. Recent saves open from the Save screen.

The local **Personal Preview** build keeps the original link downloader and customization. It installs over an existing same-signed Preview using Android’s installer. [Personal Preview build and update instructions](docs/android-updates.md#personal-preview-apk)

## Build

Open this directory in Android Studio, use JDK 17, and install SDK 35 / Build Tools 35.0.0. The checked-in Gradle wrapper pins Gradle 8.11.1 and its distribution SHA-256.

Prepare the pinned Android native inputs before building the APK. [Native build and assembly](docs/android-native-source.md)

```sh
./gradlew :app:testDebugUnitTest :app:lintPreview :app:assemblePreview
```

On the development Mac, `scripts/build-local.sh` uses the Android SDK under ignored `work/toolchain/` and the local JDK when present, otherwise Homebrew OpenJDK 17. Explicit JAVA_HOME takes precedence. `local.properties` is machine-specific. Gradle uses the checked-in wrapper. Generated app outputs use a project-specific temporary directory recorded in `work/build-directory.txt`. Android Studio/direct Gradle builds use the standard app build directory unless `SNAPTOK_BUILD_DIR` is set. Do not run two builds concurrently against the same checkout; use `--no-parallel --max-workers=2` for bounded local checks.

S24 Ultra APK: `app/build/outputs/apk/preview/app-arm64-v8a-preview.apk`. A universal APK and other configured ABI packages are also built. This is a non-debuggable, test-signed preview, not a production release. Keep the same signing key to install future updates without losing app data. Never commit signing keys.

## Design

- Kotlin and Jetpack Compose present the file import, Library and settings.
- Room retains the existing Library schema and records saved file locations.
- The public build stops legacy link transfers before extraction. Developer Debug retains WorkManager and the earlier provider adapters for local regression testing.
- On-device yt-dlp, Python, FFmpeg and QuickJS. No paid API or backend.
- MediaStore: default gallery publication uses `IS_PENDING`. Custom folders use a persisted SAF grant, verified temporary file and final rename; neither needs broad storage access.

Both entry points use the same queue. Tracking parameters are removed from ordinary post URLs. Identical URL/quality/destination requests are deduplicated; choosing another quality or folder permits another copy. Different short-link aliases may still produce duplicate saves because canonical video identity is not known at enqueue time. Retry is manual for failed/cancelled jobs and automatic up to three attempts for temporary errors. Force-stop and manufacturer power restrictions can delay work; reopen SnapTok to reconcile incomplete jobs.

The share target acknowledges **queued**, not **saved**. Only a validated, published gallery file receives Saved status. Progress is quiet. Completion/failure alerts and brief messages are configurable and require notification permission. Android's required foreground-service indicator remains even when optional alerts are disabled; history remains available.

## Privacy

SnapTok processes downloads on-device and has no account, ads or analytics. See how links, files and permissions are handled. [Android privacy notice](docs/android-terms.md#android-privacy-notice)

Incomplete transfers use app-private cache so retries can reuse partial data. Android may reclaim cache; a retry then downloads the file again. Clearing Android app cache removes these temporary files without removing gallery videos.

## Release status

A separate local iOS implementation remains paused and is outside this Android source update. The [photo-post validation record](docs/v0.5-photo-posts.md) records historical Android and iOS checks; physical iPhone testing remains outstanding.

**Android 1.0.0 Preview, build 22** (`v1.0.0-preview`) puts the post link field, **Paste link**, **Open original post**, **Import files**, and recent Library saves up front on the **Save** tab. You can select files in Android or share media directly to SnapTok, save selected photos as **Images**, **Slideshow** (with optional M4A soundtrack), or **Both**, and bring copied links to Save using the optional floating button. In-app **Settings → App updates** displays the offered build, download size, and **What’s new** release notes before download, and verifies APK size, SHA-256, package/build identity, and signing certificates before opening Android’s installer. Post-release hardening adds stricter URL path and internal-URI authority checks, safer MediaStore/SAF partial-file recovery, non-blocking slideshow progress updates, and Material 3 / TalkBack contrast, state-announcement, and touch-target improvements across all screens. [Preview updates](docs/android-updates.md) · [Platform review](docs/android-platform-permissions.md)

**Android 0.6.6 Preview, build 19** uses official platform downloads and file import. It keeps the existing Library and replaces the prebuilt native runtime from build 18 with pinned, documented components. Earlier link download features remain in the developer Debug build for regression testing. [Runtime sources](docs/android-native-source.md) · [Platform review](docs/android-platform-permissions.md)

**Android 0.6.5 / build 17 Preview candidate** puts paste and download first, keeps one-off photo choices with their request, shows download recovery actions and makes platform defaults editable. See the [Android design notes](docs/android-design.md) for screen patterns and verification.

**Android 0.6.4 / build 16 Preview candidate** adds an explicit app update check and links progress and failure notifications to their download details. App updates use a published Preview feed and retain the existing Preview signer for in-place upgrades.

**Android 0.6.3 / build 15** retries temporary HTTP failures such as `503 Service Unavailable`, within the existing three-attempt limit. TikTok short links fall through to yt-dlp when the photo pre-check fails or times out. The retry policy recognises actual HTTP status text, so `403` or `429` inside a post ID no longer turns a temporary error into a block. The format selector ends with a generic fallback and results are remuxed to MP4. It accepts Instagram `/user/reel` and `/tv`, Reddit `redd.it` and `/r/sub/s/CODE`, Facebook `/page/videos/slug/id` and `web.facebook.com`, YouTube `/live` and `music.youtube.com`, and TikTok `m.tiktok.com/v/ID.html` links. Batch downloads count and skip unsupported links. Posts skipped for size or for being live show the reason. **Check post** can run during a download. Extractor failures flag engines over 60 days old. Live extraction of the new link shapes and a physical-device run are still unverified. Instagram `/share/...` links remain unsupported.

**Android 0.6.2 / build 14** protects new and legacy export receipts and failed-album cleanup, rolls back an export when its receipt cannot be saved, and serialises deletion with publication. Failed exports offer cleanup rather than retrying their original URL. Stale completion notifications return to Library when the saved row is no longer playable; retry with current defaults preserves the selected item and audio choice. [Build 12 evidence](docs/v0.6.2-build12-validation.md) preserves earlier packaging; final results are recorded in [PR #1](https://github.com/prabeshbhetwal/snaptok/pull/1). [Android validation](docs/android-ci.md) defines serial unit/lint/assembly and 22 isolated native checks. Physical-device checks remain outstanding; iOS remains paused with known recovery/export gaps. The [12 October readiness record](docs/readiness-2026-10-12.md) preserves the earlier audit and build blockage.

**Version 0.6.1** fixes recognition of TikTok's counted Share label (for example, **Share video 25K shares**). One-tap capture and completed downloading were verified on the S24 Ultra with TikTok 47.1.4. See [the on-device fix report](docs/v0.6.1-capture-fix.md).

**Version 0.6: optional current-post capture (Android).** Floating Save now offers **Save current post · TikTok**. After separate consent and Android Accessibility setup, a tap runs a fixed English Share → Copy link sequence, validates a fresh TikTok link and uses the existing download queue. The share panel may appear briefly. No guessed screen coordinates, continuous monitoring or stale-clipboard fallback. This experimental adapter needs validation against the user's installed TikTok version; synthetic tests cannot establish live compatibility. See [setup and verification](docs/v0.6-current-post.md). iOS work is paused.

**Version 0.5: photo posts.** Public TikTok photo posts can be saved as **Images**, **Slideshow** or **Both**. Settings remembers the default for Share and Floating Save; manual input can override it. Originals retain their source bytes and order. Slideshows fit each image without cropping, with 2–10 seconds per image and optional music repeated to match the duration. Missing requested music produces an actionable failure rather than a silently muted video.

Albums support browsing and sharing all images. Default destinations are Pictures/SnapTok for images and Movies/SnapTok for slideshows; custom folders support both. Saved status is committed only after every requested file is published. See [feature details and validation](docs/v0.5-photo-posts.md).

**Version 0.4 and earlier.** Save, Library and Settings have dedicated navigation, coordinated system/light/dark themes and reduced-motion support. The library adds favourites, collections, list/grid views, sorting, captions and an integrated player with speed/resume controls. Media tools export trimmed or audio-only copies without changing originals.

The downloader now bundles FFmpeg for separate video/audio merging. It supports audio-only output, multi-video selection, batches up to 50 links, per-platform quality/folder presets, unmetered/charging constraints and file-size limits. Metadata aliases reuse a saved file when possible; missing files can be downloaded again. New requests after failures can use updated constraints; ordinary Retry retains the job's original options.

Storage settings report accessible saved bytes, temporary files and free phone storage. Cleanup excludes active jobs. Confirmed file deletion is separate from removing history. The floating button adds progress/count/result feedback, optional fading/haptics, an action menu and a restore notification.

See [v0.4 changes](docs/v0.4-changes.md) and [validation](docs/v0.4-validation.md). New platform routes remain beta; accepting a URL is not proof every post can be extracted.

See [v0.4 changes](docs/v0.4-changes.md) for the folder and notification behaviour, and the versioned validation report for test coverage.

## Documentation and licence

See the [design](docs/design.md), [device test plan](docs/device-test-plan.md) and [third-party notices](THIRD_PARTY_NOTICES.md) for implementation, validation and distribution details.
