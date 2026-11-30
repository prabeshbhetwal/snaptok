# Android live smoke checks

Use a fresh disposable emulator. This opt-in script installs the current Debug and AndroidTest APKs. It queues public-post fixtures in SnapTok and checks the published media.

```sh
sh scripts/build-local.sh :app:assembleDebug :app:assembleDebugAndroidTest
ANDROID_SERIAL=emulator-5554 python3 scripts/test-android-live.py
```

The default seven-platform video matrix uses YouTube's 19-second [Me at the zoo](https://www.youtube.com/watch?v=jNQXAC9IVRw) for a short transfer. The ten-minute [sample used for version 0.4](https://www.youtube.com/watch?v=aqz-KE-bpKQ) remains a separate longer transfer check.

```sh
ANDROID_SERIAL=emulator-5554 python3 scripts/test-android-live.py --source youtube-long
```

Use `--source tiktok-slideshow` for a music-backed slideshow with no separate image files and `--source twitch-vod` for a recorded highlight. Select individual cases with repeatable `--source` flags. Use `--include-album` for the TikTok album with images and music, and `--probe-galleries` for exploratory silent slideshows. An exploratory probe can fail when a provider does not expose a complete public album.

Override a case's fixture with `SNAPTOK_<SOURCE>_URL` and its deadline with `SNAPTOK_<SOURCE>_TIMEOUT_SECONDS` between 30 and 900 seconds. Replace hyphens in the source name with underscores. The default deadlines are 180 seconds for short videos, 240 for albums and 600 for `youtube-long`.

The report distinguishes the slideshow's slide count from the number of individual images published. A normal source failure permits the remaining cases to run after verified cleanup. An interrupted runner or unconfirmed cleanup leaves the remaining cases as **NOT RUN**. Rerun those cases individually on a fresh disposable emulator.
