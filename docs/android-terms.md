# SnapTok for Android

This privacy notice describes SnapTok 2.2.1. [2.2.0 notice](https://github.com/prabeshbhetwal/snaptok/blob/v2.2.0-preview/docs/android-terms.md) · [2.1.1 notice](https://github.com/prabeshbhetwal/snaptok/blob/v2.1.1-preview/docs/android-terms.md)

## Authorised use

Only use SnapTok to download, edit or share content you own, have the necessary permission to use, or are otherwise legally entitled to use. You are responsible for the content you choose and what you do with it, including any audio, images or other material contained in a post. Public availability does not grant permission to copy or reuse it.

Comply with applicable laws and regulations, respect copyright and privacy rights, and follow the source platform’s applicable terms. Those terms can restrict automated access or downloads even when you own the content. Use the platform’s own download or export tools where required. Do not use SnapTok to bypass access restrictions, download controls or digital rights management.

SnapTok is an independent project. Platforms and rights holders retain their respective rights in their services and content. SnapTok downloads posts on your device when you ask it to. Whether a download works depends on the original service. [TikTok](https://www.tiktok.com/legal/page/row/terms-of-service/en) · [Instagram](https://help.instagram.com/581066165581870) · [X](https://x.com/en/tos) · [YouTube](https://www.youtube.com/t/terms) · [Facebook](https://www.facebook.com/terms.php) · [Reddit](https://redditinc.com/policies/user-agreement) · [Twitch](https://legal.twitch.com/en/legal/terms-of-service/)

To the extent permitted by law, responsibility for your unauthorised use of content rests with you. These terms preserve applicable consumer guarantees, rights and remedies that the law makes mandatory, including under the Australian Consumer Law where it applies. [ACCC consumer guarantees](https://www.accc.gov.au/business/selling-products-and-services/consumer-rights-and-guarantees)

## Android privacy notice

SnapTok has no account, no developer-run server, no ads and no analytics. It downloads from your phone.

### What stays on your device

Library history (links, titles, creator names, captions, post and item IDs, download status and the list of saved files) and your settings are kept in SnapTok’s private storage. Android backup is turned off for that data.

### Network connections

The services SnapTok connects to see the usual connection details, such as your IP address, and apply their own policies.

- **Saving, link checks and playlists.** The site in the link and whatever it takes to get the post: the service’s APIs, embedded player pages, redirects, media servers and subtitle files.
- **Other websites.** Saving from other public HTTPS sites is on by default, and you can turn it off. When it fetches media, SnapTok blocks private and local network addresses.
- **SponsorBlock.** Off unless you turn on Skip sponsors or add a SponsorBlock option. For a YouTube video SnapTok then asks sponsor.ajay.app, sending the first four characters of a hash of the video ID, the segment categories, the service name and the action types.
- **Regional blocks.** The download engine can add a forwarding header to try to get past a regional block. Whether it does depends on the site, with or without the Geo bypass preset.
- **Updates.** Engine and app update checks and downloads contact GitHub and its download servers.
- **This notice.** Opening it from the app opens GitHub in your browser.

### Download engine and app updates

- The download engine (yt-dlp) ships inside SnapTok, and an app update can carry a newer one. Otherwise it is updated only when you tap an engine update button, including “update engine and retry”.
- Before installing an engine update, SnapTok checks yt-dlp’s own signature on the release’s checksum list, using a key built into SnapTok, and then checks the download against that signed checksum.
- The Preview build checks for a new app version only when you tap the check button. It reads an update file from this project on GitHub. Downloading and installing are separate actions that you choose.

### Cookies

SnapTok keeps account cookies only if you import or paste a cookies.txt file yourself. Importing turns cookie use on.

- Cookies are stored encrypted (AES-256-GCM) with a key held in Android Keystore. A separate, unencrypted list on the device holds the site names, how many cookies each has, expiry dates and whether each is enabled.
- While cookie use is on, they are used for video, audio and playlist downloads and link checks, and only for the site they belong to (YouTube links can also use google.com cookies). Expired and disabled cookies are skipped. SnapTok’s separate photo downloader does not use them, but checks made before it can. For example, an Instagram photo post can first go through the download engine, which uses cookies you have turned on, only for their own site.
- Other public websites receive cookies only if you also turn on “Allow cookies on other public websites”. Cookies for the main social sites are never sent to those other websites.
- SnapTok checks the cookie switch again when it is about to read cookies for a download or link check, so turning it off also covers work that is still waiting. A request that already has its cookies may finish with them.
- A request uses a temporary readable copy in private storage. SnapTok tries to overwrite and delete it afterwards, and clears leftovers at the next start.
- **Clear Cookies Vault** deletes the stored cookies and resets the key.
- Overwriting, deleting and resetting the key are best effort. They do not guarantee that no trace remains on the device.

### Clipboard

SnapTok does not watch your clipboard in the background. It reads it when you tap **Paste link**, **Paste & Save** or **Save copied link**, use the Quick Settings tile or app shortcut, or tap the Floating Save button while current-post capture is off. During current-post capture it may briefly check for a fresh link from a Copy link action in that capture. If capture fails, it never falls back to an older clipboard link.

**Copy redacted diagnostics** puts a report on your clipboard. It includes versions, platform, status, attempt count, whether cookies were enabled and any available failure category or HTTP status. Links, file paths and provider messages stay out of the report. Check it before sharing.

### Floating Save and Accessibility

The Floating Save button needs Android’s permission to display over other apps. To capture a current post, opt in through Floating Save settings and enable SnapTok’s Accessibility service in Android settings. If you previously enabled TikTok-only capture, you can still tap to capture in TikTok and TikTok Lite. To allow capture in the other supported apps and browsers, opt in separately in Floating Save settings.

- While capture is on, Android keeps the service connected and sends window changes for the apps you allowed. The wider setting includes the Android share sheet. Turning off capture stops these requests.
- SnapTok inspects the screen only after you tap Floating Save. In a supported browser it reads the current address only from a recognised address bar that is visible and out of focus.
- In a supported native app, SnapTok checks visible text and labels, which can include captions, comments or messages. It acts only on a unique, exact match for Share or Copy link. It can use a recognised copy control in Android’s share sheet only if it opened Share during the same capture. Copying the link replaces the clipboard contents.
- SnapTok skips password fields and takes no screenshots. It uses recognised controls directly and never taps by screen coordinates. Apart from the captured link, it does not save or send screen content. If capture fails, the app name and a short hint are kept in memory until dismissed or replaced.
- If the address or control is unavailable, you can use the source app’s Share → SnapTok or copy the link and use Paste. Both work independently of capture and its Accessibility permission.

#### Eligible Android apps and browsers

Floating Save covers the same 33 source packages as SnapTok 2.1.1. An eligible app still needs to show an address bar or control SnapTok recognises.

| Browser (17 variants) | Android package IDs |
| --- | --- |
| Google Chrome, Chrome Beta, Chrome Dev | `com.android.chrome`, `com.chrome.beta`, `com.chrome.dev` |
| Samsung Internet, Samsung Internet Beta | `com.sec.android.app.sbrowser`, `com.sec.android.app.sbrowser.beta` |
| Firefox, Firefox Beta, Firefox Nightly, Firefox Focus | `org.mozilla.firefox`, `org.mozilla.firefox_beta`, `org.mozilla.fenix`, `org.mozilla.focus` |
| Brave | `com.brave.browser` |
| Microsoft Edge | `com.microsoft.emmx` |
| Opera, Opera GX | `com.opera.browser`, `com.opera.gx` |
| Vivaldi | `com.vivaldi.browser` |
| DuckDuckGo Browser | `com.duckduckgo.mobile.android` |
| Arc Search | `company.thebrowser.arc` |
| Kiwi Browser | `com.kiwibrowser.browser` |

| Native app (16 variants across 10 services) | Android package IDs |
| --- | --- |
| TikTok and TikTok Lite (two regional variants each) | `com.zhiliaoapp.musically`, `com.ss.android.ugc.trill`, `com.zhiliaoapp.musically.go`, `com.ss.android.ugc.trill.go` |
| YouTube, YouTube Music, YouTube ReVanced | `com.google.android.youtube`, `com.google.android.apps.youtube.music`, `app.revanced.android.youtube` |
| Instagram | `com.instagram.android` |
| X | `com.twitter.android` |
| Reddit | `com.reddit.frontpage` |
| Facebook, Facebook Lite | `com.facebook.katana`, `com.facebook.lite` |
| Twitch | `tv.twitch.android.app` |
| Pinterest | `com.pinterest` |
| Threads | `com.instagram.barcelona` |
| Bluesky | `xyz.blueskyweb.app` |

### Where files are saved

- Finished files go to Movies/SnapTok (video), Music/SnapTok (audio), Pictures/SnapTok (images) and Download/SnapTok (subtitles), or to a folder you choose. If you set it, they are grouped into a subfolder for each site or creator.
- While SnapTok saves to a folder you chose, a partly written file can appear there under a temporary name, and it can be left behind if saving is interrupted. SnapTok keeps a private record of that file and tries to remove it when the same download is saved to that folder again. A chosen folder may belong to a cloud provider, which can upload what is in it.
- Temporary working files stay in the app’s cache. An engine update is held in SnapTok’s private storage while it is checked, and the installed engine stays there.
- If you share a saved file, the app you choose gets access to it.

### Removing data

You can remove Library entries and separately delete their files. Clearing the app’s cache removes temporary working files. Uninstalling SnapTok removes its private data. Saved files, and any partly written file left in a folder you chose, stay until you delete them.

## Report a concern

Use [SnapTok’s public GitHub Issues](https://github.com/prabeshbhetwal/snaptok/issues) for concerns about the app, including rights or privacy concerns you can describe without sharing sensitive details. Keep private links, personal information and copies of the content out of public reports. To report content hosted on a platform, use that platform’s reporting process.
