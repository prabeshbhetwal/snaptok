# Android validation

Prepare the three-ABI native runtime before running Gradle. Use the staged tree at `work/native-runtime` or set `SNAPTOK_NATIVE_DIR` to its path. [Native build steps](android-native-source.md)

GitHub Actions runs Android validation on pull requests targeting `master`, pushes to `master` and manual dispatches. Documentation-only and iOS-only changes skip the automatic runs. The build job checks release notes, offline fixtures, unit tests, lint, APK contents and size. The emulator job starts after that job passes. Check the actual runs for the revision before merging.

## Local checks

Run the release checks, unit tests, lint and assembly serially. The CI validation job explicitly sets `-PsnaptokValidationBuild=true`. This permits a disposable Preview certificate and records Compose compiler metrics under `compose-metrics`. Never publish that APK. A CI packaging job must supply complete signing settings. The Preview packaging script also checks the previous certificate before distributing anything.

```sh
sh scripts/check-release-hygiene.sh --pending-release
node --test scripts/feed-signature.test.mjs
python3 -B -m unittest discover -s scripts -p 'test_*.py'
sh scripts/build-local.sh :app:testDebugUnitTest :app:lintPreview :app:assemblePreview :app:assembleDebugAndroidTest -PsnaptokValidationBuild=true \
  --no-daemon --no-parallel --max-workers=2
python3 -B scripts/check-android-apk.py universal "$(cat work/build-directory.txt)/outputs/apk/preview/app-preview.apk"
```

Then run the offline Android 15 instrumentation suite **on a fresh disposable emulator only**:

```sh
ANDROID_SERIAL=emulator-5554 sh scripts/test-android-offline.sh
```

The script rejects a physical device and requires explicit selection. Gradle instrumentation installs/replaces and then uninstalls the target/test apps; never point it at an existing personal installation.

The offline instrumentation suite verifies **68 tests with 0 failures, errors, or skips**. It covers Room upgrades from v1 through v6 (`MigrationTest`, `UpgradeTest`), MediaStore publication and receipts (`GalleryPublisherTest`), real SAF picker grants and recovery (`CustomFolderTest`), bundled Python and `yt-dlp` (`NativeEngineTest`, `EngineCleanupTest`), native FFmpeg 7.1.5 merging/remuxing and Media3 export (`MediaPipelineTest`, `MediaExportWorkerTest`), photo slideshows with music (`PhotoPipelineTest`), manual paste and one-off options (`ManualInputTest`), Library and media actions (`LibraryFeatureTest`, `SavedMediaTest`), Library selection, recovery and deletion safety (`LibraryTrustTest`), exact-job notifications (`DownloadNavigationTest`), Android Share Sheet (`ShareActivityTest`), stale completion recovery (`RecoveryFlowTest`), charging constraints (`ConstraintTest`), and floating Titanium controls (`FloatingSaveTest`).

LiveSource/PhotoPublication and live provider checks are opt-in and excluded from offline validation. `ios/` remains paused.
