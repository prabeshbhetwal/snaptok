# Android provider reliability

These checks use public posts from an anonymous Android 15 ARM64 emulator on 1 December 2026 (Sydney time). A successful queue check requires SnapTok to record Saved, reopen each published MediaStore URI, and verify the expected media. Twelve of fifteen Android cases saved on their first attempt. One Reddit video required login. Facebook and Reddit gallery URLs were rejected at link validation. Providers decide which media is accessible to a particular network, region and account. A passing sample establishes coverage for that post and format.

| Source | Video sample | Photo sample |
| --- | --- | --- |
| TikTok | [Dance video](https://www.tiktok.com/@patroxofficial/video/6742501081818877190) saved with audio, 27 seconds. | [Techserks photo post](https://www.tiktok.com/@techserks/photo/7676012424734051606) and its [share link](https://vt.tiktok.com/ZSbQFueH8/). In slideshow-only mode, the Android queue saved one 30-second MP4 with audio from ten photos on its first attempt. It published zero separate images. The short share link in Both mode also passed on its first attempt, producing the same duration with audio and ten accessible image receipts. |
| Instagram | [Video post](https://www.instagram.com/p/Chunk8-jurw/) saved, 5 seconds, no audio track. | [Instagram carousel](https://www.instagram.com/p/BoHk1haB5tM/) saved as a 15-second silent MP4 from five photos. |
| X | [Video post](https://x.com/TopHeroes_/status/2001950365332455490) saved with audio, 30 seconds. | [Four-photo post](https://x.com/perrypumas/status/894001459754180609) saved as a 12-second silent MP4. |
| YouTube | [Me at the zoo](https://www.youtube.com/watch?v=jNQXAC9IVRw) saved with audio, 19 seconds, on the first attempt. The separate [long transfer](https://www.youtube.com/watch?v=aqz-KE-bpKQ) exceeded the initial test deadline. | [Minecraft community post](https://www.youtube.com/post/UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1) saved as a 15-second silent MP4 from five photos. |
| Facebook | [Public reel](https://www.facebook.com/reel/1195289147628387) saved with audio, 10 seconds. | [Public album link](https://www.facebook.com/media/set/?set=a.10152716010956729&type=3) is unsupported. Public page inspection did not establish the full ordered album. |
| Reddit | [Native video post](https://www.reddit.com/comments/90bu6w/) returned a login/access requirement in SnapTok. | [Gallery link](https://www.reddit.com/gallery/hrrh23) is unsupported. Anonymous requests did not establish the full album. A second [NASA video post](https://www.reddit.com/r/nasa/comments/1saafkb/when_those_12_hour_shifts_finally_paid_off/) also required authentication in a separate Android queue check. |
| Twitch | A public [clip](https://clips.twitch.tv/ObeseAlertBobaDoggo) saved with audio, 31 seconds, on the first attempt. A [recorded highlight](https://www.twitch.tv/videos/1832066494) also saved with audio, 21 seconds, on the first attempt. | Channels and current streams are outside the supported routes. |

## What happens to the user's format choice

Share, paste and the floating button capture the job's options when queued. An image-only post can produce originals, a slideshow, or both. For slideshows SnapTok checks video duration, the availability of requested music, and completion of the requested tracks. It checks the entire public image sequence before publishing. The X, Instagram and YouTube samples above were requested with music off. They do not establish soundtrack support on those services. On supported TikTok posts, accessible music can be looped to match the slideshow. If a requested soundtrack is unavailable, **Retry without music** changes that job alone.

Video and gallery access can fail independently. Where the extractor returns video entries on a mixed-media post, SnapTok saves the selected video entry. Full mixed-media album export has not been verified. A thumbnail, cover image or cropped feed preview is insufficient to establish a complete photo post. The TikTok current-post accessibility shortcut is specific to TikTok. Other providers use Share or paste.

## Preview verification

Preview 0.6.6 (build 18, ARM64) passed 156 JVM unit tests. All 29 offline Android integration tests passed in one clean-emulator run with zero failures, errors or skips, including the gallery, custom-folder, share, retry and soundtrack checks. Preview lint reported 21 warnings and zero errors. Android verified the same signing certificate as build 17. Installing build 18 over build 17 on the disposable emulator preserved the package’s first installation timestamp and the updated app launched successfully. The live downloads used the instrumented Debug app. A physical-phone run and a published update feed were outside these checks.

## Repeating the checks

Use the [live smoke runner](android-live-smoke.md) on a fresh disposable emulator. Individual cases can be rerun when a provider changes its public page. Checks include real downloads, the published file's track and duration, and per-job cleanup. The offline suite separately tests validation, retry and publication using fixed media. See [Android verification](android-ci.md).
