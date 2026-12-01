# Android Preview updates

Public Preview builds 16 and later have **Settings → App updates**. Install an Android update over the existing SnapTok Preview to keep the Library. A check fetches `updates/preview.json` from the `master` branch with no sign-in. Version 1.0.0 shows the offered build, download size and **What’s new** before download. **Not now** returns to the check screen. The user can check again whenever they choose.

The Preview manifest alone requests Android's permission to install packages and exposes the app-update cache to the system installer through a temporary read grant. Android may ask the user to allow installs from SnapTok before presenting the installer. The updater rejects an APK whose size or SHA-256 differs from the manifest, whose package or build number differs from the offered SnapTok update, or whose signing certificates differ from the installed build. The new build number must be higher than the installed one.

## Publishing a Preview update

1. Build and validate the next Preview with a higher `versionCode` and the existing Preview signing certificate. Use the universal Preview APK for the feed so it covers every ABI the app builds for. Keep the smaller ARM64 APK for direct installation where useful.
2. Publish a versioned GitHub Release and upload the universal APK. The repository and its release assets are public. The Preview key is intended for the existing personal Preview installation. Plan signing and Library migration separately for production distribution, and complete the third-party licence and corresponding-source requirements before distributing the binary. [Third-party notices](../THIRD_PARTY_NOTICES.md)
3. Verify the exact public release asset downloads successfully and matches the compiled APK. Then publish `updates/preview.json` on `master`. Use the APK's exact byte count and SHA-256. The manifest fields are `versionCode` and `minSdk` as integers, `size` as the integer byte count, and `versionName`, `sha256`, `url` and `releaseNotes` as strings. `url` is the direct APK asset under this repository's `/releases/download/` path. Draft release assets cannot serve the feed.
4. From the previous Preview, check for the update, verify the displayed version, download it and confirm installation through Android. Confirm that the version has advanced and that existing Library entries are still available.

Keep the manifest on an existing verified release while a newer one is being prepared. A versioned installer remains available for manual recovery.

## 0.6.6 Preview verification

On 1 December 2026, build 17 ran the in-app update flow on a disposable Android 15 ARM64 emulator. A local HTTPS fixture served the planned manifest and the signed universal build 18 APK using the expected GitHub redirect path. SnapTok finished its verification and Android installed the update in place. After reopening SnapTok, the Library contained the same saved video, its file checksum was unchanged, and the video played.

Build 19 keeps the existing Preview package, signing certificate and Library schema. It uses the platform’s own download and export tools followed by media import. The release includes the matching native source archive and notices. The original Android code is licensed under [GPL‑3.0-only](../LICENSE). [Native runtime audit](../THIRD_PARTY_NOTICES.md)

Verify that the applicable platform terms or approval cover the automated method before enabling a public route. For other routes, use the provider's own download or export tool. The authorised-use notice explains the user's responsibility for the content. [Platform review](android-platform-permissions.md) · [Authorised use and Android privacy](android-terms.md)

## Personal Preview APK

`sh scripts/build-local.sh :app:assemblePersonalPreview` builds the local variant with the original link downloader and its download, photo, quality and floating-button preferences. The local APK uses `app.snaptok`, the Preview signing certificate and the same Library database. Open it on Android while SnapTok is still installed and choose **Update**. This build uses manual APK updates. Respect the source platform’s terms and download controls when using it.

### Personal Preview 1.0.0 (build 21)

Share a post link to queue it using the photo mode in Settings. For a single link, you can also choose the mode on the Save tab. **Images** saves the originals in order, **Slideshow** saves one MP4, and **Both** saves the MP4 and the originals. If you requested music and the post cannot supply a playable soundtrack, the Library offers **Retry without music**.

If the source app lets you save or share the original media, you can select those files in Android, choose **Share → SnapTok**, and select the same three photo modes. For a slideshow made from shared files, you can add an M4A soundtrack. This also works for photos from platforms without a supported album link.
