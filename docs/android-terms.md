# SnapTok for Android

## Authorised use

Only use SnapTok to download, edit or share content you own, have the necessary permission to use, or are otherwise legally entitled to use. You are responsible for the content you choose and what you do with it, including any audio, images or other material contained in a post. Public availability does not grant permission to copy or reuse it.

Comply with applicable laws and regulations, respect copyright and privacy rights, and follow the source platform’s applicable terms. Those terms can restrict automated access or downloads even when you own the content. Use the platform’s own download or export tools where required. Do not use SnapTok to bypass access restrictions, download controls or digital rights management.

SnapTok is an independent project. Platforms and rights holders retain their respective rights in their services and content. SnapTok downloads posts on your device when you ask it to. Whether a download works depends on the original service. [TikTok](https://www.tiktok.com/legal/page/row/terms-of-service/en) · [Instagram](https://help.instagram.com/581066165581870) · [X](https://x.com/en/tos) · [YouTube](https://www.youtube.com/t/terms) · [Facebook](https://www.facebook.com/terms.php) · [Reddit](https://redditinc.com/policies/user-agreement) · [Twitch](https://legal.twitch.com/en/legal/terms-of-service/)

To the extent permitted by law, responsibility for your unauthorised use of content rests with you. These terms preserve applicable consumer guarantees, rights and remedies that the law makes mandatory, including under the Australian Consumer Law where it applies. [ACCC consumer guarantees](https://www.accc.gov.au/business/selling-products-and-services/consumer-rights-and-guarantees)

## Android privacy notice

SnapTok has no account, no developer-run server, no ads and no analytics. It downloads from your phone.

### What stays on your device

Library history (links, titles, creator names, captions and download status) and your settings are stored in SnapTok’s private app storage. Android backup is turned off for that data.

### Network connections

- **Saving, inspecting and playlists.** SnapTok connects to the site in the link and to the servers that host its media. Those services see the usual connection details, such as your IP address, and apply their own policies.
- **Other websites.** If you allow any HTTPS site, SnapTok can connect to other public websites. Private and local network addresses are blocked.
- **SponsorBlock.** Off unless you turn on the Skip sponsors preset or add a SponsorBlock option to the custom arguments. For a YouTube video it then asks sponsor.ajay.app for segments, sending the first four characters of a hash of the video ID and the segment categories.
- **Geo bypass.** If you turn this preset on, download requests carry an added forwarding header.

### Download engine and app updates

- The download engine (yt-dlp) ships inside the app. It is updated only when you tap an engine update button, including “update engine and retry”. That contacts GitHub and its download servers, and the file is checked against the checksum GitHub publishes for the release.
- The Preview build checks for a new app version only when you tap the check button. It reads an update file from this project on GitHub. Downloading and installing an update are separate actions that you choose.

### Cookies

SnapTok uses cookies only if you import or paste a cookies.txt file yourself.

- The cookies are stored encrypted (AES-256-GCM) with a key held in Android Keystore. A separate, unencrypted index on the device lists the site names, how many cookies each has, expiry dates and whether each is enabled.
- They are used for video, audio and playlist requests only when the use-cookies option is on, and only for the site they belong to (YouTube links can also use google.com cookies). Expired and disabled cookies are skipped. Photo-post downloads do not use them.
- Other public websites receive cookies only if you also turn on “Allow cookies on other public websites”. Cookies for the main social sites are never sent to those other websites.
- While a request runs, a temporary readable copy is written to private app storage. It is overwritten and deleted afterwards; a copy left behind by a crash is removed at the next start.
- **Clear Cookies Vault** deletes the stored cookies and resets the key.

### Clipboard

SnapTok does not watch your clipboard in the background. It reads it when you tap **Paste link**, or use **Save copied link** (from the floating button, the Quick Settings tile or the app shortcut). During current-post capture it reads only a link copied after your tap. Copying library diagnostics puts a report, with sensitive parts removed, on your clipboard.

### Floating Save and Accessibility

The Floating Save button needs Android’s permission to display over other apps. Current-post capture is optional and also needs SnapTok’s Accessibility service, which you turn on in Android settings.

- Android keeps the service connected and tells it when the screen changes in the apps and browsers listed below. SnapTok reads the screen only after you tap the Floating Save button.
- **Browsers** (Chrome, Samsung Internet, Firefox, Firefox Focus, Brave, Edge, Opera, Vivaldi, DuckDuckGo, Arc and Kiwi): it finds the address bar and reads the link in it.
- **Apps** (TikTok, YouTube, YouTube Music, ReVanced, Instagram, X, Reddit, Facebook, Twitch, Pinterest, Threads and Bluesky) and the Android share menu: for a few seconds it reads the text and labels visible on screen to find the Share and Copy link buttons, which can include captions, comments or messages. It presses those buttons and may press Back to close the share menu. Copying the link replaces what was on your clipboard.
- It skips password fields. It does not take screenshots. Apart from the post link, it does not save or send what it reads. If a capture fails, the app name and a short hint are kept in memory until dismissed or replaced.

### Where files are saved

Finished files go to Movies/SnapTok (video), Music/SnapTok (audio), Pictures/SnapTok (images) and Download/SnapTok (subtitles), or to a folder you choose. A chosen folder may belong to a cloud provider, which can then upload the files. Temporary working files stay in the app’s cache. If you share a saved file, the app you choose gets access to it.

### Removing data

You can remove Library entries and separately delete their files. Clearing the app’s cache removes temporary files. Uninstalling SnapTok removes its private data; saved files stay until you delete them.

## Report a concern

Use [SnapTok’s public GitHub Issues](https://github.com/prabeshbhetwal/snaptok/issues) for concerns about the app, including rights or privacy concerns you can describe without sharing sensitive details. Keep private links, personal information and copies of the content out of public reports. To report content hosted on a platform, use that platform’s reporting process.
