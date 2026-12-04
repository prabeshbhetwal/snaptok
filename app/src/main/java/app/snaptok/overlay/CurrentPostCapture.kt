package app.snaptok.overlay

import app.snaptok.core.VideoLink
import java.net.URI
import java.util.Locale

internal data class AppCaptureProfile(
    val name: String,
    val packages: Set<String>,
    val isBrowser: Boolean = false,
    val expectedHosts: Set<String> = emptySet(),
    val shareLabels: Set<String> = emptySet(),
    val copyLabels: Set<String> = emptySet(),
)

/** Rules shared by the Android adapter and unit tests. Zero UI inspection or clipboard polling while idle. */
internal object CurrentPostRules {
    val browserUrlBarIds = setOf(
        "url_bar",
        "location_bar_edit_text",
        "mozac_browser_toolbar_url_view",
        "omniboxTextInput",
        "url_field",
        "address_bar",
        "search_box_text",
    )

    val profiles: List<AppCaptureProfile> = listOf(
        AppCaptureProfile(
            name = "Browser",
            packages = setOf(
                "com.android.chrome", "com.chrome.beta", "com.chrome.dev",
                "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta",
                "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.focus",
                "com.brave.browser", "com.microsoft.emmx",
                "com.opera.browser", "com.opera.gx",
                "com.vivaldi.browser", "com.duckduckgo.mobile.android",
                "company.thebrowser.arc", "com.kiwibrowser.browser",
            ),
            isBrowser = true,
        ),
        AppCaptureProfile(
            name = "TikTok",
            packages = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            expectedHosts = setOf("www.tiktok.com", "vt.tiktok.com", "vm.tiktok.com"),
            shareLabels = setOf("share", "share video", "share post", "share photo", "share photos"),
            copyLabels = setOf("copy link"),
        ),
        AppCaptureProfile(
            name = "YouTube",
            packages = setOf("com.google.android.youtube", "com.google.android.apps.youtube.music", "app.revanced.android.youtube"),
            expectedHosts = setOf("www.youtube.com", "youtu.be", "music.youtube.com"),
            shareLabels = setOf("share", "share video", "share short", "share this video"),
            copyLabels = setOf("copy link"),
        ),
        AppCaptureProfile(
            name = "Instagram",
            packages = setOf("com.instagram.android"),
            expectedHosts = setOf("www.instagram.com"),
            shareLabels = setOf("share", "share post", "share reel", "send post", "send reel"),
            copyLabels = setOf("copy link"),
        ),
        AppCaptureProfile(
            name = "X",
            packages = setOf("com.twitter.android"),
            expectedHosts = setOf("x.com"),
            shareLabels = setOf("share", "share post", "share via", "share tweet"),
            copyLabels = setOf("copy link", "copy link to post"),
        ),
        AppCaptureProfile(
            name = "Reddit",
            packages = setOf("com.reddit.frontpage"),
            expectedHosts = setOf("www.reddit.com", "v.redd.it"),
            shareLabels = setOf("share", "share post"),
            copyLabels = setOf("copy link"),
        ),
        AppCaptureProfile(
            name = "Facebook",
            packages = setOf("com.facebook.katana", "com.facebook.lite"),
            expectedHosts = setOf("www.facebook.com", "fb.watch"),
            shareLabels = setOf("share", "share video", "share reel", "share post"),
            copyLabels = setOf("copy link"),
        ),
        AppCaptureProfile(
            name = "Twitch",
            packages = setOf("tv.twitch.android.app"),
            expectedHosts = setOf("www.twitch.tv", "clips.twitch.tv"),
            shareLabels = setOf("share", "share clip", "share video"),
            copyLabels = setOf("copy link", "copy url"),
        ),
        AppCaptureProfile(
            name = "Pinterest",
            packages = setOf("com.pinterest"),
            expectedHosts = setOf("pinterest.com", "www.pinterest.com", "pin.it"),
            shareLabels = setOf("share", "share pin"),
            copyLabels = setOf("copy link"),
        ),
        AppCaptureProfile(
            name = "Threads",
            packages = setOf("com.instagram.barcelona"),
            expectedHosts = setOf("threads.net", "www.threads.net", "threads.com", "www.threads.com"),
            shareLabels = setOf("share", "share post"),
            copyLabels = setOf("copy link"),
        ),
        AppCaptureProfile(
            name = "Bluesky",
            packages = setOf("xyz.blueskyweb.app"),
            expectedHosts = setOf("bsky.app"),
            shareLabels = setOf("share", "share post"),
            copyLabels = setOf("copy link", "copy link to post"),
        ),
    )

    val packages: Set<String> = profiles.flatMap { it.packages }.toSet()

    fun profileFor(packageName: String?): AppCaptureProfile? =
        if (packageName.isNullOrBlank()) null else profiles.firstOrNull { packageName in it.packages }

    const val MODE = "currentPost"
    const val CONSENT = "currentPostConsentV1"
    const val TIMEOUT_MS = 8_000L

    fun label(value: CharSequence?) = value?.toString()?.replace('\u00a0', ' ')?.trim()?.replace(Regex("\\s+"), " ")?.lowercase(Locale.ROOT).orEmpty()

    // Verified on TikTok 47.1.4 / S24 Ultra: "Share video 25K shares".
    // Keep the entire shape anchored; never match profile shares, recipients or caption fragments.
    private val countedShare = Regex("share (?:video|post|photos?|reel|short) [0-9]+(?:[.,][0-9]+)*[kmb]? shares?")

    fun isShare(value: CharSequence?, profile: AppCaptureProfile? = null): Boolean {
        val label = label(value)
        val allowed = profile?.shareLabels?.takeIf { it.isNotEmpty() }
            ?: setOf("share", "share video", "share post", "share photo", "share photos")
        return label in allowed || countedShare.matches(label)
    }

    fun isCopy(value: CharSequence?, profile: AppCaptureProfile? = null): Boolean {
        val label = label(value)
        val allowed = profile?.copyLabels?.takeIf { it.isNotEmpty() } ?: setOf("copy link")
        return label in allowed
    }

    /** Extracts a valid public URL from a browser address bar string (adding https:// if omitted by Chrome/Samsung). */
    fun extractBrowserUrl(rawText: CharSequence?, allowAnyHttps: Boolean = true, allowPlaylists: Boolean = true): String? {
        val cleaned = rawText?.toString()?.trim().orEmpty()
        if (cleaned.isBlank() || ' ' in cleaned || cleaned.length > 4096) return null
        val candidate = if (cleaned.startsWith("https://", true) || cleaned.startsWith("http://", true)) cleaned
        else if ('.' in cleaned && '/' in cleaned) "https://$cleaned" else return null
        return runCatching { VideoLink.parse(candidate, allowAnyHttps = allowAnyHttps, allowPlaylists = allowPlaylists).url }.getOrNull()
    }

    fun freshLink(
        text: String?,
        copiedAt: Long,
        clickedAt: Long,
        now: Long,
        sourcePackage: String? = "com.zhiliaoapp.musically",
        allowAnyHttps: Boolean = false,
        allowPlaylists: Boolean = false,
    ): String? {
        if (clickedAt <= 0 || copiedAt < clickedAt || copiedAt > now || now - clickedAt > TIMEOUT_MS) return null
        val profile = profileFor(sourcePackage)
        val link = text?.let {
            runCatching {
                VideoLink.parse(
                    it,
                    allowAnyHttps = allowAnyHttps || (profile?.isBrowser == true) || (profile?.name in setOf("Pinterest", "Threads", "Bluesky")),
                    allowPlaylists = allowPlaylists || profile?.name == "YouTube",
                )
            }.getOrNull()
        } ?: return null
        val host = URI(link.url).host?.lowercase(Locale.ROOT).orEmpty()
        val expected = profile?.expectedHosts.orEmpty()
        if (expected.isNotEmpty() && host !in expected && expected.none { host.endsWith(".$it") }) return null
        return link.url
    }
}

/** A single-use in-memory handoff. Restarting the process deliberately invalidates a capture. */
internal class CaptureTicketStore {
    data class Ticket(
        val token: String,
        val clickedAt: Long,
        val expiresAt: Long,
        val sourcePackage: String = "com.zhiliaoapp.musically",
        val directUrl: String? = null,
    )
    private var ticket: Ticket? = null

    @Synchronized fun issue(
        token: String,
        clickedAt: Long,
        elapsedNow: Long,
        sourcePackage: String = "com.zhiliaoapp.musically",
        directUrl: String? = null,
    ): Ticket = Ticket(token, clickedAt, elapsedNow + CurrentPostRules.TIMEOUT_MS, sourcePackage, directUrl).also { ticket = it }

    @Synchronized fun take(token: String?, elapsedNow: Long): Ticket? {
        val current = ticket ?: return null
        if (elapsedNow > current.expiresAt) { ticket = null; return null }
        if (token != current.token) return null
        ticket = null
        return current
    }

    @Synchronized fun clear() { ticket = null }
}

internal object CurrentPostCapture {
    const val EXTRA_TOKEN = "currentPostCaptureToken"
    val tickets = CaptureTicketStore()
    val busy = kotlinx.coroutines.flow.MutableStateFlow(false)
}
