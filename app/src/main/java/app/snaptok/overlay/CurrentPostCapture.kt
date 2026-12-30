package app.snaptok.overlay

import android.content.SharedPreferences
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
    fun browserUrlBarIdsFor(packageName: String?): List<String> = when (packageName) {
        "com.duckduckgo.mobile.android" -> listOf("omnibarTextInput", "url_bar")
        "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta" -> listOf("location_bar_edit_text", "url_bar")
        "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix" ->
            listOf("mozac_browser_toolbar_url_view", "url_bar_title", "toolbar_url", "url_edit_text")
        "org.mozilla.focus" -> listOf("mozac_browser_toolbar_url_view", "url_bar_title", "url_edit_text")
        "com.opera.browser", "com.opera.gx" -> listOf("url_field", "url_bar")
        "company.thebrowser.arc" -> listOf("address_bar", "url_bar")
        else -> if (profileFor(packageName)?.isBrowser == true) listOf("url_bar") else emptyList()
    }

    val systemShareSheetPackages = setOf("android", "com.android.intentresolver", "com.google.android.intentresolver")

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
            packages = setOf(
                "com.zhiliaoapp.musically",
                "com.ss.android.ugc.trill",
                "com.zhiliaoapp.musically.go",
                "com.ss.android.ugc.trill.go",
            ),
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
    val legacyPackages = profiles.single { it.name == "TikTok" }.packages

    fun profileFor(packageName: String?): AppCaptureProfile? =
        if (packageName.isNullOrBlank()) null else profiles.firstOrNull { packageName in it.packages }

    const val MODE = "currentPost"
    const val CONSENT = "currentPostConsentV1"
    // Builds 25 and 26 used the same key, even though 26 disclosed only TikTok.
    const val EXPANDED_CONSENT = "currentPostConsentV2"
    const val TIMEOUT_MS = 8_000L

    fun enabled(prefs: SharedPreferences) = prefs.getBoolean(MODE, false) && prefs.getBoolean(CONSENT, false)

    fun allowed(prefs: SharedPreferences, profile: AppCaptureProfile) =
        enabled(prefs) && (profile.packages == legacyPackages || prefs.getBoolean(EXPANDED_CONSENT, false))

    private val labelWhitespace = Regex("\\s+")
    private fun label(value: CharSequence?): String {
        if (value == null || value.length !in 1..160) return ""
        return value.toString().replace('\u00a0', ' ').trim().replace(labelWhitespace, " ").lowercase(Locale.ROOT)
    }

    private data class LocaleSelectors(
        val shareLabels: Set<String>,
        val copyLabels: Set<String>,
        val systemSheetCopyLabels: Set<String> = copyLabels,
        val countedShare: Regex? = null,
    )

    // Verified on TikTok 47.1.4 / S24 Ultra: "Share video 25K shares".
    // Keep every grammar anchored (^...$); never match profile shares, live streams, recipients or captions.
    private val englishCountedShare = Regex(
        "^(share(?: (?:video|post|photos?|reel|short|tweet|clip|pin))?)(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*[kmbt]?\\)?(?: shares?)?$",
    )

    private val localeSelectors: Map<String, LocaleSelectors> = mapOf(
        "en" to LocaleSelectors(
            shareLabels = setOf("share", "share video", "share post", "share photo", "share photos"),
            copyLabels = setOf("copy link", "copy url", "copy link to post"),
            systemSheetCopyLabels = setOf("copy", "copy link", "copy url"),
            countedShare = englishCountedShare,
        ),
        "es" to LocaleSelectors(
            shareLabels = setOf("compartir", "compartir video", "compartir vídeo", "compartir publicación", "compartir foto", "compartir fotos", "compartir reel", "compartir short"),
            copyLabels = setOf("copiar enlace", "copiar vínculo", "copiar link", "copiar enlace de la publicación"),
            systemSheetCopyLabels = setOf("copiar", "copiar enlace", "copiar vínculo", "copiar link"),
            countedShare = Regex("^compartir(?: (?:video|vídeo|publicación|fotos?|reel|short))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*mil|[kmbt])?\\)?(?: veces compartido)?$"),
        ),
        "fr" to LocaleSelectors(
            shareLabels = setOf("partager", "partager la vidéo", "partager une vidéo", "partager la publication", "partager la photo", "partager les photos", "partager le reel"),
            copyLabels = setOf("copier le lien", "copier le lien vers la publication"),
            systemSheetCopyLabels = setOf("copier", "copier le lien"),
            countedShare = Regex("^partager(?: (?:la vidéo|une vidéo|vidéo|la publication|publication|la photo|les photos|le reel))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,\\s][0-9]+)*[kmbt]?\\)?(?: partages?)?$"),
        ),
        "de" to LocaleSelectors(
            shareLabels = setOf("teilen", "video teilen", "beitrag teilen", "foto teilen", "fotos teilen", "reel teilen"),
            copyLabels = setOf("link kopieren", "link zum beitrag kopieren"),
            systemSheetCopyLabels = setOf("kopieren", "link kopieren"),
            countedShare = Regex("^(?:(?:video|beitrag|fotos?|reel) )?teilen(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*tsd\\.?|[kmbt])?\\)?(?: mal geteilt)?$"),
        ),
        "pt" to LocaleSelectors(
            shareLabels = setOf("compartilhar", "compartilhar vídeo", "compartilhar video", "compartilhar publicação", "compartilhar foto", "compartilhar fotos", "compartilhar reel"),
            copyLabels = setOf("copiar link", "copiar endereço", "copiar link da publicação"),
            systemSheetCopyLabels = setOf("copiar", "copiar link"),
            countedShare = Regex("^compartilhar(?: (?:vídeo|video|publicação|fotos?|reel))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*mil|[kmbt])?\\)?(?: compartilhamentos?)?$"),
        ),
        "it" to LocaleSelectors(
            shareLabels = setOf("condividi", "condividi video", "condividi post", "condividi foto", "condividi reel"),
            copyLabels = setOf("copia link", "copia il link"),
            systemSheetCopyLabels = setOf("copia", "copia link", "copia il link"),
            countedShare = Regex("^condividi(?: (?:video|post|foto|reel))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*[kmbt]?\\)?(?: condivisioni?)?$"),
        ),
        "id" to LocaleSelectors(
            shareLabels = setOf("bagikan", "bagikan video", "bagikan postingan", "bagikan foto"),
            copyLabels = setOf("salin tautan", "salin link"),
            systemSheetCopyLabels = setOf("salin", "salin tautan", "salin link"),
            countedShare = Regex("^bagikan(?: (?:video|postingan|foto))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*(?:rb|jt)|[kmbt])?\\)?$"),
        ),
        "tr" to LocaleSelectors(
            shareLabels = setOf("paylaş", "videoyu paylaş", "gönderiyi paylaş", "fotoğrafı paylaş"),
            copyLabels = setOf("bağlantıyı kopyala", "linki kopyala"),
            systemSheetCopyLabels = setOf("kopyala", "bağlantıyı kopyala", "linki kopyala"),
            countedShare = Regex("^(?:(?:videoyu|gönderiyi|fotoğrafı) )?paylaş(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*b|[kmbt])?\\)?$"),
        ),
        "ru" to LocaleSelectors(
            shareLabels = setOf("поделиться", "поделиться видео", "поделиться публикацией", "поделиться постом"),
            copyLabels = setOf("скопировать ссылку", "копировать ссылку"),
            systemSheetCopyLabels = setOf("копировать", "скопировать", "скопировать ссылку", "копировать ссылку"),
            countedShare = Regex("^поделиться(?: (?:видео|публикацией|постом))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*(?:тыс\\.?|млн)|[kmbt])?\\)?$"),
        ),
        "ja" to LocaleSelectors(
            shareLabels = setOf("シェア", "共有", "動画をシェア", "動画を共有", "投稿をシェア", "投稿を共有"),
            copyLabels = setOf("リンクをコピー", "urlをコピー"),
            systemSheetCopyLabels = setOf("コピー", "リンクをコピー", "urlをコピー"),
            countedShare = Regex("^(?:(?:動画|投稿)を?)?(?:シェア|共有)(?:\\s*[,·•.:、]\\s*|\\s*)[0-9]+(?:[.,][0-9]+)*[km万億]?$"),
        ),
        "ko" to LocaleSelectors(
            shareLabels = setOf("공유", "공유하기", "동영상 공유", "게시물 공유"),
            copyLabels = setOf("링크 복사", "url 복사"),
            systemSheetCopyLabels = setOf("복사", "링크 복사", "url 복사"),
            countedShare = Regex("^(?:(?:동영상|게시물) )?공유(?:하기)?(?:\\s*[,·•.:]\\s*|\\s+)[0-9]+(?:[.,][0-9]+)*[km만억]?$"),
        ),
        "zh" to LocaleSelectors(
            shareLabels = setOf("分享", "转发", "轉發", "分享视频", "分享影片", "分享帖子", "分享貼文"),
            copyLabels = setOf("复制链接", "複製連結", "复制网址", "複製網址"),
            systemSheetCopyLabels = setOf("复制", "複製", "复制链接", "複製連結"),
            countedShare = Regex("^(?:分享|转发|轉發)(?:视频|影片|帖子|貼文)?(?:\\s*[,·•.:、]\\s*|\\s*)[0-9]+(?:[.,][0-9]+)*[km万萬亿億]?$"),
        ),
        "ar" to LocaleSelectors(
            shareLabels = setOf("مشاركة", "مشاركة الفيديو", "مشاركة المنشور"),
            copyLabels = setOf("نسخ الرابط"),
            systemSheetCopyLabels = setOf("نسخ", "نسخ الرابط"),
        ),
        "hi" to LocaleSelectors(
            shareLabels = setOf("शेयर करें", "शेयर", "वीडियो शेयर करें", "पोस्ट शेयर करें"),
            copyLabels = setOf("लिंक कॉपी करें"),
            systemSheetCopyLabels = setOf("कॉपी करें", "लिंक कॉपी करें"),
        ),
        "vi" to LocaleSelectors(
            shareLabels = setOf("chia sẻ", "chia sẻ video", "chia sẻ bài viết"),
            copyLabels = setOf("sao chép liên kết", "sao chép đường dẫn"),
            systemSheetCopyLabels = setOf("sao chép", "sao chép liên kết", "sao chép đường dẫn"),
        ),
    )

    val supportedLanguages: Set<String> = localeSelectors.keys

    private fun activeLocaleSelectors(language: String): List<LocaleSelectors> {
        val code = language.lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        val primary = localeSelectors[code]
        val english = localeSelectors.getValue("en")
        return if (primary != null && code != "en") listOf(primary, english) else listOf(english)
    }

    // These classify only labels that already matched an exact translation or anchored count.
    private val translatedSubjects = mapOf(
        "share reel" to Regex("reel"),
        "share short" to Regex("short"),
        "share photo" to Regex("foto|photo"),
        "share video" to Regex("video|vídeo|vidéo|видео|動画|동영상|视频|影片|الفيديو|वीडियो"),
        "share post" to Regex("publica|beitrag|post|gönderi|публикац|пост|投稿|게시물|帖子|貼文|المنشور|पोस्ट|bài viết"),
    )

    fun isShare(
        value: CharSequence?,
        profile: AppCaptureProfile? = null,
        language: String = Locale.getDefault().language,
    ): Boolean {
        val label = label(value)
        if (label.isEmpty()) return false
        if (profile?.isBrowser == true) return false
        if (profile != null) {
            if (label in profile.shareLabels) return true
            val counted = englishCountedShare.matchEntire(label)
            if (counted != null) return counted.groupValues[1] in profile.shareLabels
        }
        val recognised = activeLocaleSelectors(language).any { sel ->
            (profile == null || sel !== localeSelectors["en"]) &&
                (label in sel.shareLabels || sel.countedShare?.matches(label) == true)
        }
        if (!recognised || profile == null) return recognised
        val action = translatedSubjects.entries.firstOrNull { it.value.containsMatchIn(label) }?.key ?: "share"
        return action in profile.shareLabels
    }

    fun isCopy(
        value: CharSequence?,
        profile: AppCaptureProfile? = null,
        language: String = Locale.getDefault().language,
    ): Boolean {
        val label = label(value)
        if (label.isEmpty()) return false
        if (profile?.isBrowser == true) return false
        val profileAllowed = profile?.copyLabels ?: setOf("copy link")
        if (label in profileAllowed) return true
        val code = language.lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        val localized = localeSelectors[code]
        return localized != null && code != "en" && label in localized.copyLabels
    }

    fun isSystemShareSheetCopy(
        value: CharSequence?,
        language: String = Locale.getDefault().language,
    ): Boolean {
        val label = label(value)
        if (label.isEmpty()) return false
        return activeLocaleSelectors(language).any { label in it.systemSheetCopyLabels }
    }

    private val count = Regex("^\\(?[0-9]+(?:[.,][0-9]+)*\\s*(?:[kmbt]|mil|mln|mio\\.?|tsd\\.?|тыс\\.?|млн|[万萬亿億만억])?\\)?$")

    /** A bare number such as the share count shown under a Share icon. */
    fun isCount(value: CharSequence?): Boolean = count.matches(label(value))

    /** Extracts a valid public URL from a browser address bar string (adding https:// if omitted by Chrome/Samsung). */
    fun extractBrowserUrl(rawText: CharSequence?, allowAnyHttps: Boolean = true, allowPlaylists: Boolean = true): String? {
        if (rawText == null || rawText.length !in 1..4096) return null
        val cleaned = rawText.toString().trim()
        if (cleaned.any { it.isWhitespace() || it.isISOControl() } || '…' in cleaned || "..." in cleaned) return null
        val candidate = when {
            cleaned.startsWith("https://", true) || cleaned.startsWith("http://", true) -> cleaned
            '.' in cleaned && '/' in cleaned -> "https://$cleaned"
            else -> return null
        }
        // VideoLink also accepts prose. A browser bar must contain exactly one complete address.
        if (candidate.indexOf("://", candidate.indexOf("://") + 3) >= 0) return null
        return runCatching {
            require(URI(candidate).host != null)
            VideoLink.parse(candidate, allowAnyHttps, allowPlaylists).url
        }.getOrNull()
    }

    private val regionalPinterest = Regex("[a-z]{2}\\.pinterest\\.com")

    fun freshLink(
        text: String?,
        copiedAt: Long,
        clickedAt: Long,
        now: Long,
        sourcePackage: String? = "com.zhiliaoapp.musically",
        allowAnyHttps: Boolean = false,
        allowPlaylists: Boolean = false,
    ): String? {
        if (clickedAt <= 0 || copiedAt <= clickedAt || copiedAt > now || now - clickedAt > TIMEOUT_MS) return null
        val profile = profileFor(sourcePackage) ?: return null
        if (profile.isBrowser || text == null) return null
        val link = runCatching { VideoLink.parse(text, allowAnyHttps, allowPlaylists) }.getOrNull() ?: return null
        val uri = URI(link.url)
        val regionalPin = profile.name == "Pinterest" && regionalPinterest.matches(uri.host) && uri.rawPath.startsWith("/pin/")
        return link.url.takeIf { uri.host in profile.expectedHosts || regionalPin }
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
    private var issued: String? = null

    /** True until another capture starts or this one is cleared, even after its ticket was taken. */
    @Synchronized fun owns(token: String): Boolean = token == issued

    @Synchronized fun issue(
        token: String,
        clickedAt: Long,
        elapsedNow: Long,
        sourcePackage: String = "com.zhiliaoapp.musically",
        directUrl: String? = null,
    ): Ticket = Ticket(token, clickedAt, elapsedNow + CurrentPostRules.TIMEOUT_MS, sourcePackage, directUrl).also {
        ticket = it
        issued = token
    }

    @Synchronized fun take(token: String?, elapsedNow: Long, onExpired: (String) -> Unit = {}): Ticket? {
        val current = ticket ?: return null
        if (token != current.token) return null
        ticket = null
        if (elapsedNow >= current.expiresAt) {
            onExpired(current.token)
            return null
        }
        return current
    }

    @Synchronized fun clear() {
        ticket = null
        issued = null
    }
}

internal enum class CaptureFailureReason {
    CONSENT_REQUIRED,
    UNSUPPORTED_APP,
    ADDRESS_BAR_HIDDEN,
    NO_BROWSER_URL,
    TREE_TRUNCATED,
    AMBIGUOUS_CONTROLS,
    LOCALE_UNSUPPORTED,
    SHARE_NOT_FOUND,
    COPY_NOT_FOUND,
    APP_SWITCHED,
    CLIPBOARD_TIMEOUT,
    INTERRUPTED,
}

/** Privacy-safe structured diagnostic only: never retains screen text, captions, or URLs. */
internal data class CaptureDiagnostic(
    val reason: CaptureFailureReason,
    val appName: String? = null,
    val guidance: String,
    val timestamp: Long = System.currentTimeMillis(),
)

internal object CurrentPostCapture {
    const val EXTRA_TOKEN = "currentPostCaptureToken"
    val tickets = CaptureTicketStore()
    val busy = kotlinx.coroutines.flow.MutableStateFlow(false)
    val lastDiagnostic = kotlinx.coroutines.flow.MutableStateFlow<CaptureDiagnostic?>(null)

    fun recordFailure(reason: CaptureFailureReason, appName: String?, guidance: String) {
        lastDiagnostic.value = CaptureDiagnostic(reason, appName, guidance)
    }

    fun clearDiagnostic() {
        lastDiagnostic.value = null
    }
}
