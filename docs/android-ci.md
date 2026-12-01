# Android validation

Prepare the three-ABI native runtime before running Gradle. Use the staged tree at `work/native-runtime` or set `SNAPTOK_NATIVE_DIR` to its path. [Native build steps](android-native-source.md)

The Android workflow checks the PR's exact head SHA on Ubuntu 24.04 with JDK 17, Android SDK 35 and one Gradle worker. Actions are pinned to commits; repository permissions are read-only. Its API 35/default/x86_64 emulator uses the Pixel 2 profile, two cores and 2 GB RAM. Only build/test reports are uploaded, retained for seven days. CI's temporary signer is not the locally installed Preview signer; no installable APK or signing material is uploaded.

The owner requested **local-only CI on 13 October 2026**. The GitHub job is explicitly disabled for every event, including ready PRs, `master` pushes and manual dispatch. A skipped job is **not a passing validation**; local script results are the validation gate. No remote runner, token scope or billing-setting change is authorised. Remote execution requires a new explicit instruction.

## Local checks

Run unit tests, lint and assembly serially:

```sh
sh scripts/build-local.sh :app:testDebugUnitTest :app:lintPreview :app:assemblePreview :app:assembleDebugAndroidTest \
  --no-daemon --no-parallel --max-workers=1 \
  -Dorg.gradle.jvmargs='-Xmx1g -XX:+UseSerialGC' \
  -Pkotlin.compiler.execution.strategy=in-process
```

Then run the same offline native selection as CI, **on a fresh disposable emulator only**:

```sh
ANDROID_SERIAL=emulator-5560 sh scripts/test-android-offline.sh
```

The script rejects a physical device and requires explicit selection. Gradle instrumentation installs/replaces and then uninstalls the target/test apps; never point it at an existing personal installation. The local validation emulator was created separately from existing AVDs and imported no personal app data.

The selection requires 29 tests and zero failures, errors or skips. It covers all supported Room upgrade edges, MediaStore publication and receipts, real SAF picker grants and recovery, bundled Python and yt-dlp, native FFmpeg, Media3 trim and audio export, and the photo slideshow with music. UI tests cover manual paste and one-off photo options, Library and media actions, exact-job notifications with filters, the Android share sheet, stale completion recovery, charging constraints and floating controls. Fixtures are synthetic and isolated. The SAF test uses the Android system picker, checks byte equality and restores download preferences after publication. The full instrumentation run must complete.

LiveSource/PhotoPublication and supplied live-photo checks are opt-in and excluded. A default-returning or skipped live test is never counted as provider validation. Physical Samsung/TikTok accessibility semantics, live provider extraction and interrupted background/process lifecycle remain separate checks. iOS remains paused.

## Public Preview checks

Use a separate fresh disposable Android emulator for the public Debug test profile:

```sh
ANDROID_SERIAL=emulator-5562 sh scripts/build-local.sh :app:connectedDebugAndroidTest \
  -PsnaptokPublicPreview=true \
  -Pandroid.testInstrumentationRunnerArguments.class=app.snaptok.ui.PublicImportFlowTest,app.snaptok.download.LocalMediaImporterTest,app.snaptok.download.NativeEngineTest,app.snaptok.download.MediaPipelineTest \
  --no-parallel --max-workers=1
```

The profile tests the Files picker, local media sharing, safe handling of a shared post link, receipt preservation, photo slideshow sound and native execution. Test installation through the existing Preview updater on a separate disposable emulator using the exact signed APK planned for GitHub. [Preview update procedure](android-updates.md)

Emulator setup follows the upstream [Android Emulator Runner documentation](https://github.com/ReactiveCircus/android-emulator-runner/blob/main/README.md). Local fresh-AVD options follow [Android emulator command-line documentation](https://developer.android.com/studio/run/emulator-commandline).
