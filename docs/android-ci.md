# Android validation

Prepare the three-ABI native runtime before running Gradle. Use the staged tree at `work/native-runtime` or set `SNAPTOK_NATIVE_DIR` to its path. [Native build steps](android-native-source.md)

The owner requested **local-only CI on 13 October 2026**. The GitHub job is explicitly disabled for every event, including ready PRs, `master` pushes and manual dispatch. A skipped job is **not a passing validation**; local script results are the validation gate.

## Local checks

Run unit tests, lint and assembly serially:

```sh
sh scripts/build-local.sh :app:testDebugUnitTest :app:lintPreview :app:assemblePreview :app:assembleDebugAndroidTest \
  --no-daemon --no-parallel --max-workers=2
```

Then run the offline Android 15 instrumentation suite **on a fresh disposable emulator only**:

```sh
ANDROID_SERIAL=emulator-5554 sh scripts/test-android-offline.sh
```

The script rejects a physical device and requires explicit selection. Gradle instrumentation installs/replaces and then uninstalls the target/test apps; never point it at an existing personal installation.

The offline instrumentation suite verifies **46 tests with 0 failures, errors, or skips**. It covers Room upgrades from v1 through v5 (`MigrationTest`, `UpgradeTest`), MediaStore publication and receipts (`GalleryPublisherTest`), real SAF picker grants and recovery (`CustomFolderTest`), bundled Python and `yt-dlp` (`NativeEngineTest`), native FFmpeg 7.1.5 merging/remuxing and Media3 export (`MediaPipelineTest`), photo slideshows with music (`PhotoPipelineTest`), manual paste and one-off options (`ManualInputTest`), Library and media actions (`LibraryFeatureTest`, `SavedMediaTest`), Library selection, recovery and deletion safety (`LibraryTrustTest`), exact-job notifications (`DownloadNavigationTest`), Android Share Sheet (`ShareActivityTest`), stale completion recovery (`RecoveryFlowTest`), charging constraints (`ConstraintTest`), and floating Titanium controls (`FloatingSaveTest`).

LiveSource/PhotoPublication and live provider checks are opt-in and excluded from offline validation. `ios/` remains paused.
