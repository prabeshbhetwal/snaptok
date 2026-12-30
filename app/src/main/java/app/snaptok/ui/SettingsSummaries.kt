package app.snaptok.ui

import app.snaptok.core.VideoQuality
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadSettings
import app.snaptok.data.StorageSummary
import app.snaptok.download.MediaNaming

/** Ids of the collapsible groups on the Settings root. Only one is open at a time. */
internal object SettingsFocus {
    const val LOCATION = "location"
    const val MEDIA = "media"
    const val SHARE = "share"
    const val STORAGE = "storage"
    const val THEME = "theme"
    const val ALERTS = "alerts"

    /** Opening a group closes the previous one; tapping the open group closes it. */
    fun toggle(current: String?, id: String): String? = if (current == id) null else id
}

internal val THEME_CHOICES = listOf("system" to "System", "dark" to "Dark", "amoled" to "AMOLED", "light" to "Light")
internal val SHARE_MODE_CHOICES = listOf("instant" to "Instant background save", "sheet" to "Quick options sheet")

internal fun saveLocationSummary(options: DownloadOptions): String {
    val subfolders = MediaNaming.SUBFOLDERS.firstOrNull { it.first == options.subfolderMode }?.second
    return listOfNotNull(options.destinationLabel, subfolders).joinToString(" · ")
}

internal fun mediaDefaultsSummary(options: DownloadOptions): String {
    val photos = when (options.photoMode) {
        "images" -> "Photos as images"
        "slideshow" -> "Photos as slideshow"
        else -> "Photos as images and slideshow"
    }
    return "${VideoQuality.label(options.qualityHeight)} · $photos"
}

internal fun shareModeSummary(mode: String): String =
    SHARE_MODE_CHOICES.firstOrNull { it.first == mode }?.second ?: SHARE_MODE_CHOICES.first().second

internal fun appearanceSummary(settings: DownloadSettings, wallpaperTintAvailable: Boolean): String {
    val theme = THEME_CHOICES.firstOrNull { it.first == settings.theme }?.second ?: "System"
    return buildList {
        add("$theme theme")
        if (wallpaperTintAvailable && settings.dynamicColor) add("Wallpaper tint")
        if (settings.reduceMotion) add("Reduced motion")
    }.joinToString(" · ")
}

internal fun notificationSummary(settings: DownloadSettings): String {
    if (!settings.notificationsEnabled) return "Off"
    val kinds = buildList {
        if (settings.showProgress) add("progress")
        if (settings.showCompletion) add("completed")
        if (settings.showErrors) add("failed")
    }
    return if (kinds.isEmpty()) "On · No alert types selected" else "On · " + kinds.joinToString(", ").replaceFirstChar { it.uppercase() }
}

internal fun storageSummary(summary: StorageSummary?, size: (Long) -> String): String =
    if (summary == null) "Checking storage…"
    else "Saved ${size(summary.savedBytes)} · Temporary ${size(summary.temporaryBytes)} · Free ${size(summary.freeBytes)}"
