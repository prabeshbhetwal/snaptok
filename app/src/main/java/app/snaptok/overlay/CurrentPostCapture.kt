package app.snaptok.overlay

import app.snaptok.core.VideoLink
import java.net.URI
import java.util.Locale

/** The accessibility service and handoff both enforce the same TikTok package boundary. */
internal object CurrentPostRules {
    const val APP = "TikTok"
    val packages = setOf(
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
        "com.zhiliaoapp.musically.go", "com.ss.android.ugc.trill.go",
    )
    private val hosts = setOf("www.tiktok.com", "vt.tiktok.com", "vm.tiktok.com")

    const val MODE = "currentPost"
    const val CONSENT = "currentPostConsentV1"
    const val TIMEOUT_MS = 8_000L

    private val labelWhitespace = Regex("\\s+")
    fun label(value: CharSequence?) = value?.toString()?.replace('\u00a0', ' ')?.trim()?.replace(labelWhitespace, " ")?.lowercase(Locale.ROOT).orEmpty()

    private data class LocaleSelectors(
        val shareLabels: Set<String>,
        val copyLabels: Set<String>,
        val countedShare: Regex? = null,
    )

    // Verified on TikTok 47.1.4 / S24 Ultra: "Share video 25K shares".
    // Keep every grammar anchored (^...$); never match profile shares, live streams, recipients or captions.
    private val englishCountedShare = Regex(
        "^share(?: (?:video|post|photos?))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*[kmbt]?\\)?(?: shares?)?$",
    )

    private val localeSelectors: Map<String, LocaleSelectors> = mapOf(
        "en" to LocaleSelectors(
            shareLabels = setOf("share", "share video", "share post", "share photo", "share photos"),
            copyLabels = setOf("copy link"),
            countedShare = englishCountedShare,
        ),
        "es" to LocaleSelectors(
            shareLabels = setOf("compartir", "compartir video", "compartir vídeo", "compartir publicación", "compartir foto", "compartir fotos"),
            copyLabels = setOf("copiar enlace", "copiar vínculo", "copiar link", "copiar enlace de la publicación"),
            countedShare = Regex("^compartir(?: (?:video|vídeo|publicación|fotos?))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*mil|[kmbt])?\\)?(?: veces compartido)?$"),
        ),
        "fr" to LocaleSelectors(
            shareLabels = setOf("partager", "partager la vidéo", "partager une vidéo", "partager la publication", "partager la photo", "partager les photos"),
            copyLabels = setOf("copier le lien", "copier le lien vers la publication"),
            countedShare = Regex("^partager(?: (?:la vidéo|une vidéo|vidéo|la publication|publication|la photo|les photos))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,\\s][0-9]+)*[kmbt]?\\)?(?: partages?)?$"),
        ),
        "de" to LocaleSelectors(
            shareLabels = setOf("teilen", "video teilen", "beitrag teilen", "foto teilen", "fotos teilen"),
            copyLabels = setOf("link kopieren", "link zum beitrag kopieren"),
            countedShare = Regex("^(?:(?:video|beitrag|fotos?) )?teilen(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*tsd\\.?|[kmbt])?\\)?(?: mal geteilt)?$"),
        ),
        "pt" to LocaleSelectors(
            shareLabels = setOf("compartilhar", "compartilhar vídeo", "compartilhar video", "compartilhar publicação", "compartilhar foto", "compartilhar fotos"),
            copyLabels = setOf("copiar link", "copiar endereço", "copiar link da publicação"),
            countedShare = Regex("^compartilhar(?: (?:vídeo|video|publicação|fotos?))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*mil|[kmbt])?\\)?(?: compartilhamentos?)?$"),
        ),
        "it" to LocaleSelectors(
            shareLabels = setOf("condividi", "condividi video", "condividi post", "condividi foto"),
            copyLabels = setOf("copia link", "copia il link"),
            countedShare = Regex("^condividi(?: (?:video|post|foto))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*[kmbt]?\\)?(?: condivisioni?)?$"),
        ),
        "id" to LocaleSelectors(
            shareLabels = setOf("bagikan", "bagikan video", "bagikan postingan", "bagikan foto"),
            copyLabels = setOf("salin tautan", "salin link"),
            countedShare = Regex("^bagikan(?: (?:video|postingan|foto))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*(?:rb|jt)|[kmbt])?\\)?$"),
        ),
        "tr" to LocaleSelectors(
            shareLabels = setOf("paylaş", "videoyu paylaş", "gönderiyi paylaş", "fotoğrafı paylaş"),
            copyLabels = setOf("bağlantıyı kopyala", "linki kopyala"),
            countedShare = Regex("^(?:(?:videoyu|gönderiyi|fotoğrafı) )?paylaş(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*b|[kmbt])?\\)?$"),
        ),
        "ru" to LocaleSelectors(
            shareLabels = setOf("поделиться", "поделиться видео", "поделиться публикацией", "поделиться постом"),
            copyLabels = setOf("скопировать ссылку", "копировать ссылку"),
            countedShare = Regex("^поделиться(?: (?:видео|публикацией|постом))?(?:\\s*[,·•.:]\\s*|\\s+)\\(?[0-9]+(?:[.,][0-9]+)*(?:\\s*(?:тыс\\.?|млн)|[kmbt])?\\)?$"),
        ),
        "ja" to LocaleSelectors(
            shareLabels = setOf("シェア", "共有", "動画をシェア", "動画を共有", "投稿をシェア", "投稿を共有"),
            copyLabels = setOf("リンクをコピー", "urlをコピー"),
            countedShare = Regex("^(?:(?:動画|投稿)を?)?(?:シェア|共有)(?:\\s*[,·•.:、]\\s*|\\s*)[0-9]+(?:[.,][0-9]+)*[km万億]?$"),
        ),
        "ko" to LocaleSelectors(
            shareLabels = setOf("공유", "공유하기", "동영상 공유", "게시물 공유"),
            copyLabels = setOf("링크 복사", "url 복사"),
            countedShare = Regex("^(?:(?:동영상|게시물) )?공유(?:하기)?(?:\\s*[,·•.:]\\s*|\\s+)[0-9]+(?:[.,][0-9]+)*[km만억]?$"),
        ),
        "zh" to LocaleSelectors(
            shareLabels = setOf("分享", "转发", "轉發", "分享视频", "分享影片", "分享帖子", "分享貼文"),
            copyLabels = setOf("复制链接", "複製連結", "复制网址", "複製網址"),
            countedShare = Regex("^(?:分享|转发|轉發)(?:视频|影片|帖子|貼文)?(?:\\s*[,·•.:、]\\s*|\\s*)[0-9]+(?:[.,][0-9]+)*[km万萬亿億]?$"),
        ),
        "ar" to LocaleSelectors(
            shareLabels = setOf("مشاركة", "مشاركة الفيديو", "مشاركة المنشور"),
            copyLabels = setOf("نسخ الرابط"),
        ),
        "hi" to LocaleSelectors(
            shareLabels = setOf("शेयर करें", "शेयर", "वीडियो शेयर करें", "पोस्ट शेयर करें"),
            copyLabels = setOf("लिंक कॉपी करें"),
        ),
        "vi" to LocaleSelectors(
            shareLabels = setOf("chia sẻ", "chia sẻ video", "chia sẻ bài viết"),
            copyLabels = setOf("sao chép liên kết", "sao chép đường dẫn"),
        ),
    )

    val supportedLanguages: Set<String> = localeSelectors.keys

    private fun activeLocaleSelectors(language: String): List<LocaleSelectors> {
        val code = language.lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        val primary = localeSelectors[code]
        val english = localeSelectors.getValue("en")
        return if (primary != null && code != "en") listOf(primary, english) else listOf(english)
    }

    fun isShare(
        value: CharSequence?,
        language: String = Locale.getDefault().language,
    ): Boolean {
        val label = label(value)
        if (label.isEmpty()) return false
        return activeLocaleSelectors(language).any { sel ->
            label in sel.shareLabels || (sel.countedShare?.matches(label) == true)
        }
    }

    fun isCopy(
        value: CharSequence?,
        language: String = Locale.getDefault().language,
    ): Boolean {
        val label = label(value)
        if (label.isEmpty()) return false
        return activeLocaleSelectors(language).any { label in it.copyLabels }
    }

    private val count = Regex("^\\(?[0-9]+(?:[.,][0-9]+)*\\s*(?:[kmbt]|mil|mln|mio\\.?|tsd\\.?|тыс\\.?|млн|[万萬亿億만억])?\\)?$")

    /** A bare number such as the share count shown under a Share icon. */
    fun isCount(value: CharSequence?): Boolean = count.matches(label(value))

    fun freshLink(
        text: String?,
        copiedAt: Long,
        clickedAt: Long,
        now: Long,
        sourcePackage: String? = "com.zhiliaoapp.musically",
    ): String? {
        if (sourcePackage !in packages || text == null) return null
        if (clickedAt <= 0 || copiedAt <= clickedAt || copiedAt > now || now - clickedAt > TIMEOUT_MS) return null
        val link = runCatching { VideoLink.parse(text) }.getOrNull() ?: return null
        return link.url.takeIf { URI(it).host in hosts }
    }
}

/** A single-use in-memory handoff. Restarting the process deliberately invalidates a capture. */
internal class CaptureTicketStore {
    data class Ticket(
        val token: String,
        val clickedAt: Long,
        val expiresAt: Long,
        val sourcePackage: String = "com.zhiliaoapp.musically",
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
    ): Ticket = Ticket(token, clickedAt, elapsedNow + CurrentPostRules.TIMEOUT_MS, sourcePackage).also {
        ticket = it
        issued = token
    }

    @Synchronized fun take(token: String?, elapsedNow: Long): Ticket? {
        val current = ticket ?: return null
        if (elapsedNow > current.expiresAt) { ticket = null; return null }
        if (token != current.token) return null
        ticket = null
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
