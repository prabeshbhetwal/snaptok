# Changelog

All notable user-facing changes to SnapTok for Android are documented here.
Release notes in GitHub Releases and the in-app updater are generated from this file.

## [2.3.0] - 2027-01-01

### New
- Floating translucent glass navigation bar at the bottom of phone screens, with a compact pill that expands the active tab to show its label.
- Automatic scroll-tuck gently hides the navigation bar while you scroll down for a fuller view of your Library, Save, and Settings screens, and brings it back when you scroll up or switch views.

### Improved
- Live backdrop blur on Android 12 and later with a matching frosted glass style on Android 10 and 11, adapting cleanly across Dark, AMOLED, Light, wallpaper colour tint, and Reduce Motion settings.
- Edge-to-edge scrolling underneath the floating bar with adjusted bottom spacing so bulk selection controls, the Save button, and notifications stay clear and easy to reach.

## [2.2.1] - 2026-12-31

### New
- Opt into current-post capture across supported apps and browsers in Floating Save settings. If you already enabled TikTok and TikTok Lite, they keep working with your existing permission.

### Improved
- Capture starts only when you tap Floating Save. It uses a visible browser address bar when you are out of the address field, or a single recognised Share or Copy link control in the app.

### Fixed
- Floating Save supports the same apps and browsers as 2.1.1 again. Share to SnapTok and Paste work independently of Floating Save.

## [2.2.0] - 2026-12-31

### New
- SnapTok opens in your Library. Tap Save to paste a link, preview a post or use Paste & Save.
- Check the files before sharing an album. Subtitles and earlier copies are separate choices.
- Play saved subtitles, double-tap to seek ten seconds or open picture-in-picture from Video controls.
- Preview frames while trimming. Exports can continue after you leave the app.

### Improved
- The Library shows which files still need attention. Largest and Longest now work even when thumbnails leave memory.
- Watch download speed, estimated time and item numbers when the source provides them.
- Cancel a download, retry a temporary failure or share a saved file from its notification.
- A smaller installer includes updated download support. New installations start with the gallery grid and MP4. Your existing choices stay in place.
- Photo albums handle more link formats and rotated images. Vertical slideshows use the short edge for the selected quality.

### Fixed
- Repairing a save keeps earlier files when the contents differ. Interrupted album deletions can be finished or retried.
- Playlist selections survive rotation. Limits and unavailable entries are shown before you lose track of them.
- Retry with current defaults now applies filename, folder and metadata choices.
- Fixed problems with Instagram share links, original audio, stalled downloads and some mobile networks.
- Direct WebM videos can now be saved when a host incorrectly labels them as audio.
- Updating the app shows the new download engine before your first save.
- An unavailable update feed now gives you a way to retry.
- Floating Save checks for a fresh link only after your tap. Accessibility capture is limited to TikTok and TikTok Lite. For other apps and browsers, use Share → SnapTok or paste the link.

## [2.1.1] - 2026-12-29

### New
- Instagram posts with several photos and videos are now saved whole, in their original order. You can still pick a single video.
- New "Best quality (MP4 or WebM)" format in Settings. New installs start with it. If you already use SnapTok, your format stays as it was: MP4, unless you changed it.

### Improved
- Downloads now pick the highest resolution your quality limit and chosen format allow.
- An Instagram video download still waiting in the queue when you update saves the whole post, even if you had picked only its first item.
- If part of an Instagram post cannot be saved, SnapTok saves the rest and tells you which items are missing.
- Your playlist setting now also applies to shared links, copied links, Floating Save, and pasted lists. You can also cancel while a playlist is being read.
- Posts that mix photos and videos, or hold several videos, open as one album in the Library.
- If saving a post again fails, its Library entry offers Retry, and you can still open the files you already had.
- Download engine updates are now verified, with clearer messages when an update fails.
- The privacy notice and Accessibility description now explain more clearly what SnapTok reads and when.

### Fixed
- Saving a post again no longer removes your earlier files before the new ones are saved.
- Deleting a Library entry no longer deletes a file that another entry still uses.
- Tapping Select in the Library no longer selects the newest item by itself.
- Retrying right after cancelling a download no longer mixes up the two attempts.
- Pausing the Cookies Vault now also applies to downloads that are already waiting.
- Sharing a second link while the first is still open no longer loses it.
- The Floating Save button now shows the right symbol for saved, queued, and failed links, and is much less likely to mistake a comment for a Share button.
- Library dialogs stay open when you rotate the screen.
- Updating the download engine in Settings now works. Before, installing a new version always failed.
- Saving an X photo post that contains a link no longer saves an unrelated video from that link.

## [2.1.0] - 2026-12-12

### New
- Media-first Library grid with long-press multi-select for batch delete, batch share, batch favourites, and moving items to collections.
- Collection manager to rename or remove collections, plus platform filters, media-type chips, sorting (newest, largest, creator, longest), and one-tap Clear filters.
- Adaptive two-pane layouts for tablets, foldables, and landscape screens across Library, Save, and Settings.
- Android Quick Settings tile and home-screen shortcuts for instant Save, Floating Save toggle, and Library access.
- Pinch-to-zoom and double-tap zoom inside the photo album viewer, plus per-domain toggles and screen privacy protection in the Cookies Vault.

### Improved
- Clearer Save button labels showing playlist and batch item counts, contextual photo options in the Share sheet, and automatic separation between audio-only and photo slideshow modes.
- Faster clip trimming and audio exports with live progress, proper media audio focus and keep-screen-on during playback, and predictive back gestures on Android 13+.
- Stronger on-device privacy and safety checks with scoped cookie mounting, redacted diagnostic exports, stricter custom flag allowlisting, and higher contrast across Dark, AMOLED, and Light themes.

### Fixed
- Prevents background save retries and interruptions from failing on Android 15 foreground limits and automatically cleans up stale temporary files.
- Improved one-tap capture reliability across supported apps, system share sheets, and non-English locales while ignoring hidden off-screen controls.
- Fixed status pill text clipping, tabular progress numbers, and photo-post option badges.

## [2.0.0] - 2026-12-11

### New
- Redesigned Dark, AMOLED, and Light themes with optional wallpaper colour tint on Android 12+.
- One-tap Floating Save capture over TikTok, YouTube, Instagram, X, Reddit, Facebook, Twitch, and mobile browsers.
- Support for playlists, 1,000+ public websites, parallel downloads, custom filename templates, English subtitles, and an on-device encrypted Cookies Vault.
- Optional 3-step quick setup for default quality, theme, and floating capture.

### Improved
- Organised Settings into Everyday and Advanced sections with clearer plain-language controls and faster access to updates, storage, and privacy.
- Smoother transitions, edge-docking gestures, and live progress indicators across Save, Library, and the Floating Save button.

### Fixed
- Clearer recovery actions for folder permissions, file size limits, and slideshow soundtracks without losing queued options.

## [1.0.0] - 2026-12-02

### New
- Public Android Preview release with in-app update checking and verification.
- Saved photo posts in Images, Slideshow, or Both modes with optional soundtrack support.

### Improved
- Hardened link validation, folder publication, and accessibility support across phones and tablets.

## [0.6.0] - 2026-11-28

### New
- Optional tap-triggered current-post capture for the Floating Save button.

## [0.5.0] - 2026-11-24

### New
- Photo carousel downloads with ordered image saving and slideshow rendering.

## [0.4.0] - 2026-11-18

### New
- Personal Media Library with search, favourites, collections, list/grid view, built-in player, and clip trimming/audio export.

## [0.3.0] - 2026-11-12

### New
- Draggable Floating Save button and Android Share Sheet background saving.

## [0.2.0] - 2026-11-05

### New
- Initial on-device Android downloader with private storage, quality defaults, and custom save folders.
