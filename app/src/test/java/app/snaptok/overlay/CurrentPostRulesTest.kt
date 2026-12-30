package app.snaptok.overlay

import org.junit.Assert.*
import org.junit.Test

class CurrentPostRulesTest {
    private val url = "https://vt.tiktok.com/ZSbQFueH8/"
    @Test fun acceptsOnlyFreshTikTokPosts() {
        assertEquals(url, CurrentPostRules.freshLink(url, 1001, 1000, 1200))
        assertEquals("https://www.tiktok.com/@a/photo/123456789", CurrentPostRules.freshLink("Caption https://www.tiktok.com/@a/photo/123456789", 1001, 1000, 1200))
        assertNull(CurrentPostRules.freshLink("https://x.com/a/status/123456789", 1001, 1000, 1200))
        assertNull(CurrentPostRules.freshLink("https://www.tiktok.com/@a", 1001, 1000, 1200))
    }
    @Test fun staleFutureMissingAndExpiredClipboardAreRejected() {
        assertNull(CurrentPostRules.freshLink(url, 999, 1000, 1200))
        assertNull(CurrentPostRules.freshLink(url, 1000, 1000, 1200))
        assertNull(CurrentPostRules.freshLink(url, 0, 1000, 1200))
        assertNull(CurrentPostRules.freshLink(url, 1400, 1000, 1200))
        assertNull(CurrentPostRules.freshLink(url, 1001, 1000, 9001))
        assertNull(CurrentPostRules.freshLink(null, 1001, 1000, 1200))
    }
    @Test fun unrelatedLabelsCannotTriggerSocialActions() {
        assertTrue(CurrentPostRules.isShare(" Share video "))
        assertTrue(CurrentPostRules.isCopy("COPY LINK"))
        assertTrue(CurrentPostRules.isCopy(" Copy\nlink "))
        assertTrue(CurrentPostRules.isShare("Share\u00a0video"))
        listOf("Share profile", "Share live", "Repost", "Send", "Share to friends", "Unshare").forEach { assertFalse(CurrentPostRules.isShare(it)) }
        listOf("Copy", "Copy message", "Copy link to profile", "Copied link", "Copy Link and send").forEach { assertFalse(CurrentPostRules.isCopy(it)) }
    }
    @Test fun liveTikTokShareCountLabelIsAcceptedWithoutMatchingOtherActions() {
        listOf("Share video 25K shares", "Share video 1 share", "Share video 1,234 shares", "Share video 2.5M shares", "Share photo 12 shares")
            .forEach { assertTrue(it, CurrentPostRules.isShare(it)) }
        listOf("Share profile 25K shares", "Share video with friends", "Do not share video 25K shares", "Share video 25K shares Send", "25K", "Share live 25K shares")
            .forEach { assertFalse(it, CurrentPostRules.isShare(it)) }
    }
    @Test fun ticketCannotBeReplayedOrUsedByAnotherRequest() {
        val store = CaptureTicketStore()
        store.issue("one", 1000, 50)
        assertNull(store.take("wrong", 51))
        assertEquals("one", store.take("one", 52)?.token)
        assertNull(store.take("one", 53))
    }
    @Test fun expiredCancelledAndSupersededTicketsCannotBeUsed() {
        val store = CaptureTicketStore()
        store.issue("old", 1000, 50)
        assertNull(store.take("old", 8051))
        store.issue("first", 1000, 100)
        store.issue("second", 1000, 101)
        assertNull(store.take("first", 102))
        store.clear()
        assertNull(store.take("second", 103))
    }
    @Test fun ambiguousOrOversizedClipboardIsRejected() {
        assertNull(CurrentPostRules.freshLink("$url https://vt.tiktok.com/Different/", 1001, 1000, 1200))
        assertNull(CurrentPostRules.freshLink("x".repeat(17000) + url, 1001, 1000, 1200))
    }

    @Test fun countedShareAcceptsObservedPunctuationAndRejectsNonPostControls() {
        listOf(
            "Share video, 25K shares",
            "Share video · 25K",
            "Share (25K)",
            "Share reel 1.2M shares",
            "Share photo 12",
        ).forEach { assertTrue(it, CurrentPostRules.isShare(it)) }
        listOf(
            "Share profile, 25K shares",
            "Share live · 1K",
            "25K shares",
            "Share with 2 friends",
        ).forEach { assertFalse(it, CurrentPostRules.isShare(it)) }
    }

    @Test fun multiLocaleShareCopyAndSystemSheetLabelsMatchWithoutFalsePositives() {
        val sharePositive = listOf(
            "es" to "Compartir video",
            "es" to "Compartir video 25 mil",
            "fr" to "Partager la vidéo",
            "fr" to "Partager la vidéo 12,4K partages",
            "de" to "Video teilen",
            "de" to "Teilen 1,2 Tsd.",
            "pt" to "Compartilhar vídeo",
            "it" to "Condividi video",
            "id" to "Bagikan video",
            "tr" to "Videoyu paylaş",
            "ru" to "Поделиться видео",
            "ja" to "動画をシェア",
            "ja" to "シェア 2.5万",
            "ko" to "공유하기",
            "zh" to "分享视频",
            "zh" to "转发 1.2万",
            "ar" to "مشاركة الفيديو",
            "hi" to "वीडियो शेयर करें",
            "vi" to "Chia sẻ video",
        )
        sharePositive.forEach { (lang, label) ->
            assertTrue("$lang share '$label'", CurrentPostRules.isShare(label, language = lang))
        }
        assertFalse(CurrentPostRules.isShare("Compartir perfil", language = "es"))
        assertFalse(CurrentPostRules.isShare("Partager le profil", language = "fr"))
        assertFalse(CurrentPostRules.isShare("Profil teilen", language = "de"))

        val copyPositive = listOf(
            "es" to "Copiar enlace",
            "fr" to "Copier le lien",
            "de" to "Link kopieren",
            "pt" to "Copiar link",
            "it" to "Copia link",
            "id" to "Salin tautan",
            "tr" to "Bağlantıyı kopyala",
            "ru" to "Скопировать ссылку",
            "ja" to "リンクをコピー",
            "ko" to "링크 복사",
            "zh" to "复制链接",
            "zh" to "複製連結",
            "ar" to "نسخ الرابط",
            "hi" to "लिंक कॉपी करें",
            "vi" to "Sao chép liên kết",
        )
        copyPositive.forEach { (lang, label) ->
            assertTrue("$lang copy '$label'", CurrentPostRules.isCopy(label, language = lang))
        }

        // Bare "Copy" / localized equivalents are rejected inside social apps and accepted only on Android's system sharesheet.
        assertFalse(CurrentPostRules.isCopy("Copy", language = "en"))
        assertFalse(CurrentPostRules.isCopy("Copiar", language = "es"))
        assertFalse(CurrentPostRules.isCopy("コピー", language = "ja"))
        assertTrue(CurrentPostRules.isSystemShareSheetCopy("Copy", language = "en"))
        assertTrue(CurrentPostRules.isSystemShareSheetCopy("Copiar", language = "es"))
        assertTrue(CurrentPostRules.isSystemShareSheetCopy("Copier", language = "fr"))
        assertTrue(CurrentPostRules.isSystemShareSheetCopy("Kopieren", language = "de"))
        assertTrue(CurrentPostRules.isSystemShareSheetCopy("コピー", language = "ja"))
        assertFalse(CurrentPostRules.isSystemShareSheetCopy("Copy message", language = "en"))
    }

    @Test fun tikTokLiteAndBrowserPreferredIdsAreMapped() {
        assertEquals("TikTok", CurrentPostRules.profileFor("com.zhiliaoapp.musically.go")?.name)
        assertEquals("TikTok", CurrentPostRules.profileFor("com.ss.android.ugc.trill.go")?.name)
        assertEquals("omnibarTextInput", CurrentPostRules.browserUrlBarIdsFor("com.duckduckgo.mobile.android").first())
        val firefoxIds = CurrentPostRules.browserUrlBarIdsFor("org.mozilla.firefox")
        assertTrue(firefoxIds.containsAll(listOf("mozac_browser_toolbar_url_view", "url_bar_title", "toolbar_url", "url_edit_text")))
    }
}
