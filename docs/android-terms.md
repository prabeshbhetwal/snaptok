# SnapTok for Android

The privacy notice on this page describes SnapTok 2.1.1 and later.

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

SnapTok does not watch your clipboard in the background. It reads it when you tap **Paste link**, **Paste & Save** or **Save copied link**, use the Quick Settings tile or app shortcut, or tap the Floating Save button while current-post capture is off. During current-post capture it may look at new clipboard text for a few seconds to check whether it is a link.

**Copy redacted diagnostics** puts a report on your clipboard. It removes sign-in details and file paths that it recognises, but the report can still contain private information. Check it before you share it.

### Floating Save and Accessibility

The Floating Save button needs Android’s permission to display over other apps. Current-post capture is optional and also needs SnapTok’s Accessibility service, which you turn on in Android settings. It works in TikTok and in the other apps and browsers listed below.

- While the service is enabled, Android keeps it connected and tells it when the screen changes in the apps and browsers below. SnapTok reads the screen only after you tap the Floating Save button.
- **Browsers** (Chrome, Samsung Internet, Firefox, Firefox Focus, Brave, Edge, Opera, Vivaldi, DuckDuckGo, Arc and Kiwi): it finds the address bar and reads the link in it.
- **Apps** (TikTok, YouTube, YouTube Music, ReVanced, Instagram, X, Reddit, Facebook, Twitch, Pinterest, Threads and Bluesky): it reads the visible text and labels to find the button it needs, which can include captions, comments or messages. If Copy link is visible it presses it. Otherwise it presses Share first, which may open Android’s share sheet, and then Copy link. If that sheet opens, SnapTok reads its text and labels too. You may need to close the sheet yourself. Copying the link replaces what was on your clipboard.
- It skips password fields and takes no screenshots. Apart from the post link, it does not save or send what it reads. If a capture fails, the app name and a short hint are kept in memory until dismissed or replaced.
- Capture can fail, for example when a button is not recognised, or ask you to choose what to save.

### Where files are saved

- Finished files go to Movies/SnapTok (video), Music/SnapTok (audio), Pictures/SnapTok (images) and Download/SnapTok (subtitles), or to a folder you choose. If you set it, they are grouped into a subfolder for each site or creator.
- While SnapTok saves to a folder you chose, a partly written file can appear there under a temporary name, and it can be left behind if saving is interrupted. SnapTok keeps a private record of that file and tries to remove it when the same download is saved to that folder again. A chosen folder may belong to a cloud provider, which can upload what is in it.
- Temporary working files stay in the app’s cache. An engine update is held in SnapTok’s private storage while it is checked, and the installed engine stays there.
- If you share a saved file, the app you choose gets access to it.

### Removing data

You can remove Library entries and separately delete their files. Clearing the app’s cache removes temporary working files. Uninstalling SnapTok removes its private data. Saved files, and any partly written file left in a folder you chose, stay until you delete them.

## Report a concern

Use [SnapTok’s public GitHub Issues](https://github.com/prabeshbhetwal/snaptok/issues) for concerns about the app, including rights or privacy concerns you can describe without sharing sensitive details. Keep private links, personal information and copies of the content out of public reports. To report content hosted on a platform, use that platform’s reporting process.
