# Android Preview updates

Public Preview builds have **Settings → Updates**. Install an Android update over the existing SnapTok Preview to keep your Library. Checking for updates fetches `updates/preview.json` from the `master` branch with no sign-in, showing the offered version, download size, and structured **What’s new** notes backed by [`CHANGELOG.md`](../CHANGELOG.md). **Not now** returns to the check screen so you can check again whenever you choose.

The Preview manifest alone requests Android's permission to install packages and exposes the app-update cache to the system installer through a temporary read grant. Android may ask the user to allow installs from SnapTok before presenting the installer. The updater rejects an APK whose size or SHA-256 differs from the manifest, whose package or build number differs from the offered SnapTok update, or whose signing certificates differ from the installed build. The new build number must be higher than the installed one.

## Publishing a Preview update

### Optional feed signing

The Android package signature and file hash remain mandatory. To require a separate feed signature, pin the publisher’s Base64-encoded EC public key in `updates/preview-key.spki` before building. Keep the private half in the publisher’s signing service or Keychain. With that file present, a missing or invalid feed signature prevents an update offer.

Generate the exact bytes with `node scripts/sync-preview-feed.mjs --apk PATH --signing-payload`. Sign those bytes using SHA-256 with ECDSA. Supply the detached DER signature to the same command using `--signature-file FILE` in place of `--signing-payload`. Both the generator and the hygiene check verify it. Preserve the signing key for future releases, since previously installed builds will continue to require it.

### Release steps

For a local candidate, run `sh scripts/check-release-hygiene.sh --pending-release`. This allows the published feed to remain one build behind while its own notes and versioned asset name still match. After publishing, run the strict check without the flag.

Use `sh scripts/package-android-apks.sh preview NEW_DIRECTORY PREVIOUS_UNIVERSAL_APK` with the previous verified public release. It builds each architecture in sequence, checks the payload, application ID and signing continuity, and stages the results under versioned filenames. A plain `:app:assemblePreview` builds the universal package only.

1. Add a user-facing release section for the new `versionName` to [`CHANGELOG.md`](../CHANGELOG.md) grouped under `### New`, `### Improved`, and `### Fixed` in plain language (no internal framework, crypto, or database jargon).
2. Build and validate the next Preview with a higher `versionCode` in `app/build.gradle.kts` and the existing Preview signing certificate. Use the universal Preview APK for the feed so it covers every ABI the app builds for. Keep the smaller ARM64 APK for direct installation where useful.
3. Publish a versioned GitHub Release (reusing the same `CHANGELOG.md` notes) and upload the universal APK. The repository and its release assets are public. Plan signing and Library migration separately for production distribution, and complete the third-party licence and corresponding-source requirements before distributing the binary. [Third-party notices](../THIRD_PARTY_NOTICES.md)
4. Sync `updates/preview.json` from `CHANGELOG.md` and the built universal APK, then run the release hygiene gate before pushing to `master`:

```sh
node scripts/sync-preview-feed.mjs --apk path/to/SnapTok-2.2.1-build27-universal-preview.apk --tag v2.2.1-preview
sh scripts/check-release-hygiene.sh
```

`scripts/check-release-hygiene.sh` fails if `CHANGELOG.md` is missing or uses placeholders/engineering jargon, or if `updates/preview.json` does not match `app/build.gradle.kts`, `CHANGELOG.md`, and `PreviewUpdateFeed` validation rules. Draft release assets cannot serve the feed.

5. From the previous Preview, open **Settings → Updates**, verify the displayed version and release notes, download the update, and confirm installation through Android. Confirm that the version has advanced and that existing Library entries remain intact.

For **2.2.1 (build 27)**, verify the in-place upgrade from **2.2.0 (build 26)** using the existing Preview signing certificate. Confirm that existing TikTok-only capture consent still works on a Floating Save tap, that the other eligible apps require separate opt-in, and that ordinary Share and Paste work without capture consent. [Eligible sources and capture rules](android-terms.md#floating-save-and-accessibility)

Keep the manifest on an existing verified release while a newer one is being prepared. A versioned installer remains available for manual recovery.

## Release verification history

- **2.1.0 (build 24):** Media-first Library grid with multi-select bulk actions and collection management, adaptive 2-pane tablet/foldable layouts, Quick Settings tile and launcher shortcuts, photo album pinch-to-zoom, fast Media3 trim/audio export with live progress, Android 15 foreground fallback & predictive back, scoped Cookies Vault & network hardening, and full 226/226 unit-test + 0-error lint verification.
- **2.0.0 (build 23):** Unified Android release with Dark/AMOLED/Light themes, multi-platform Floating Save capture, playlists, open public website support, parallel downloads, encrypted Cookies Vault, and grouped Everyday/Advanced Settings.
- **0.6.6 Preview verification (1 December 2026):** Build 17 ran the in-app update flow on a disposable Android 15 ARM64 emulator over a local HTTPS fixture serving the manifest and signed universal build 18 APK through the GitHub redirect path. SnapTok verified the package, Android installed the update in place, and existing Library entries and file checksums remained intact.

Verify that applicable platform terms or approval cover automated routes before enabling them. The usage and privacy notice explains the user's responsibility for saved content. [Platform review](android-platform-permissions.md) · [Authorised use and Android privacy](android-terms.md)
