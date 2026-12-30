package app.snaptok.data

import android.content.Context
import androidx.core.content.edit
import app.snaptok.core.PlatformRoutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

const val DEFAULT_DESTINATION = "Gallery · Movies/SnapTok"
val DOWNLOAD_PLATFORMS = listOf("TikTok", "X", "Instagram", "YouTube", "Facebook", "Reddit", "Twitch", "Other HTTPS")
val DOWNLOAD_SIZE_LIMITS = listOf(50, 100, 250, 500, 1024, 2048, 4096)
val PLAYLIST_CAPS = listOf(25, 50, 100)
val VIDEO_CONTAINERS = listOf("auto", "mp4", "mkv")
/** Chooses item 1 on its own. An item index of 1 is the default of every job, and saves an Instagram post whole. */
const val FIRST_ITEM_ONLY = 0
val AUDIO_FORMATS = listOf("m4a", "original")

data class PlatformPreset(val qualityHeight: Int, val destinationTreeUri: String?, val destinationLabel: String)

data class DownloadOptions(
    val qualityHeight: Int = 0,
    val destinationTreeUri: String? = null,
    val destinationLabel: String = DEFAULT_DESTINATION,
    val unmetered: Boolean = false,
    val charging: Boolean = false,
    val maxSizeMb: Int = 1024,
    val itemIndex: Int = 1,
    val audioOnly: Boolean = false,
    val photoMode: String = "images",
    val slideSeconds: Int = 3,
    val slideMusic: Boolean = true,
    val container: String = "mp4",
    val audioFormat: String = "m4a",
    val subfolderMode: String = "none",
    val filenameTemplate: String = "id",
    val embedMetadata: Boolean = true,
    val downloadSubtitles: Boolean = false,
    val useCookies: Boolean = false,
    val customArgs: String = "",
)

internal fun DownloadOptions.withPlatformPreset(preset: PlatformPreset?): DownloadOptions = if (preset == null) this
else copy(
    qualityHeight = preset.qualityHeight,
    destinationTreeUri = preset.destinationTreeUri,
    destinationLabel = preset.destinationLabel,
)

data class DownloadSettings(
    val options: DownloadOptions = DownloadOptions(),
    val notificationsEnabled: Boolean = true,
    val showProgress: Boolean = true,
    val showCompletion: Boolean = true,
    val showErrors: Boolean = true,
    val theme: String = "system",
    val grid: Boolean = false,
    val reduceMotion: Boolean = false,
    val dynamicColor: Boolean = false,
    val shareMode: String = "instant",
    val allowAnyHttps: Boolean = true,
    val parallelDownloads: Int = 2,
    val playlistMode: String = "ask",
    val playlistCap: Int = 50,
    val skipDuplicates: Boolean = true,
    val onboardingDone: Boolean = false,
)

class DownloadPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("download-settings", Context.MODE_PRIVATE)
    init {
        // Preserve the saved format and layout on upgrade, including the older list-view default.
        if (prefs.all.isEmpty() && !context.getDatabasePath(DOWNLOAD_DATABASE).exists()) {
            prefs.edit { putString("container", "mp4"); putBoolean("grid", true) }
        }
    }
    private val lock = Mutex()
    private val mutable = MutableStateFlow(
        DownloadSettings(
            options = DownloadOptions(
                qualityHeight = prefs.getInt("quality", 0),
                destinationTreeUri = prefs.getString("tree", null),
                destinationLabel = prefs.getString("folder", DEFAULT_DESTINATION) ?: DEFAULT_DESTINATION,
                unmetered = prefs.getBoolean("unmetered", false),
                charging = prefs.getBoolean("charging", false),
                maxSizeMb = prefs.getInt("maxSizeMb", 1024),
                photoMode = prefs.getString("photoMode", "images") ?: "images",
                slideSeconds = prefs.getInt("slideSeconds", 3),
                slideMusic = prefs.getBoolean("slideMusic", true),
                container = prefs.getString("container", "mp4") ?: "mp4",
                audioFormat = prefs.getString("audioFormat", "m4a") ?: "m4a",
                subfolderMode = prefs.getString("subfolderMode", "none") ?: "none",
                filenameTemplate = prefs.getString("filenameTemplate", "id") ?: "id",
                embedMetadata = prefs.getBoolean("embedMetadata", true),
                downloadSubtitles = prefs.getBoolean("downloadSubtitles", false),
                useCookies = prefs.getBoolean("useCookies", false),
                customArgs = prefs.getString("customArgs", "") ?: "",
            ),
            notificationsEnabled = prefs.getBoolean("notifications", true),
            showProgress = prefs.getBoolean("progress", true),
            showCompletion = prefs.getBoolean("completion", true),
            showErrors = prefs.getBoolean("errors", true),
            theme = prefs.getString("theme", "system") ?: "system",
            grid = prefs.getBoolean("grid", false),
            reduceMotion = prefs.getBoolean("reduceMotion", false),
            dynamicColor = prefs.getBoolean("dynamicColor", false),
            shareMode = prefs.getString("shareMode", "instant") ?: "instant",
            allowAnyHttps = prefs.getBoolean("allowAnyHttps", true),
            parallelDownloads = prefs.getInt("parallelDownloads", 2).coerceIn(1, 3),
            playlistMode = prefs.getString("playlistMode", "ask") ?: "ask",
            playlistCap = prefs.getInt("playlistCap", 50).coerceIn(1, 100),
            skipDuplicates = prefs.getBoolean("skipDuplicates", true),
            onboardingDone = prefs.getBoolean("onboardingDone", false),
        )
    )
    val state = mutable.asStateFlow()

    private val presets = MutableStateFlow(
        DOWNLOAD_PLATFORMS.mapNotNull { platform ->
            if (!prefs.getBoolean("override-$platform", false)) null
            else platform to PlatformPreset(
                prefs.getInt("quality-$platform", mutable.value.options.qualityHeight),
                prefs.getString("tree-$platform", null),
                prefs.getString("folder-$platform", DEFAULT_DESTINATION) ?: DEFAULT_DESTINATION,
            )
        }.toMap()
    )
    val platformPresets = presets.asStateFlow()

    fun snapshot() = state.value

    fun optionsFor(url: String): DownloadOptions {
        val detected = app.snaptok.core.videoPlatform(url)
        val key = if (detected in DOWNLOAD_PLATFORMS) detected else "Other HTTPS"
        return snapshot().options.withPlatformPreset(presets.value[key])
    }

    suspend fun savePlatform(platform: String, enabled: Boolean) = lock.withLock {
        storePlatform(platform, if (enabled) defaultPreset() else null)
    }

    suspend fun updatePlatform(platform: String, transform: (PlatformPreset) -> PlatformPreset) = lock.withLock {
        storePlatform(platform, transform(presets.value[platform] ?: defaultPreset()))
    }

    private fun defaultPreset() = mutable.value.options.let {
        PlatformPreset(it.qualityHeight, it.destinationTreeUri, it.destinationLabel)
    }

    private suspend fun storePlatform(platform: String, preset: PlatformPreset?) {
        require(platform in DOWNLOAD_PLATFORMS) { "Unsupported download platform" }
        withContext(Dispatchers.IO) {
            @Suppress("UseKtx")
            val edit = prefs.edit().putBoolean("override-$platform", preset != null)
            if (preset == null) {
                edit.remove("quality-$platform").remove("tree-$platform").remove("folder-$platform")
            } else {
                edit.putInt("quality-$platform", preset.qualityHeight)
                    .putString("tree-$platform", preset.destinationTreeUri)
                    .putString("folder-$platform", preset.destinationLabel)
            }
            check(edit.commit())
            presets.value = if (preset == null) presets.value - platform else presets.value + (platform to preset)
        }
    }

    suspend fun update(transform: (DownloadSettings) -> DownloadSettings) = lock.withLock {
        val value = transform(mutable.value).let { next ->
            next.copy(
                parallelDownloads = next.parallelDownloads.coerceIn(1, 3),
                playlistCap = next.playlistCap.coerceIn(1, 100),
            )
        }
        withContext(Dispatchers.IO) {
            @Suppress("UseKtx")
            val committed = prefs.edit()
                .putInt("quality", value.options.qualityHeight)
                .putString("tree", value.options.destinationTreeUri)
                .putString("folder", value.options.destinationLabel)
                .putBoolean("notifications", value.notificationsEnabled)
                .putBoolean("progress", value.showProgress)
                .putBoolean("unmetered", value.options.unmetered)
                .putBoolean("charging", value.options.charging)
                .putInt("maxSizeMb", value.options.maxSizeMb)
                .putString("photoMode", value.options.photoMode)
                .putInt("slideSeconds", value.options.slideSeconds)
                .putBoolean("slideMusic", value.options.slideMusic)
                .putString("container", value.options.container)
                .putString("audioFormat", value.options.audioFormat)
                .putString("subfolderMode", value.options.subfolderMode)
                .putString("filenameTemplate", value.options.filenameTemplate)
                .putBoolean("embedMetadata", value.options.embedMetadata)
                .putBoolean("downloadSubtitles", value.options.downloadSubtitles)
                .putBoolean("useCookies", value.options.useCookies)
                .putString("customArgs", value.options.customArgs)
                .putString("theme", value.theme)
                .putBoolean("grid", value.grid)
                .putBoolean("reduceMotion", value.reduceMotion)
                .putBoolean("dynamicColor", value.dynamicColor)
                .putString("shareMode", value.shareMode)
                .putBoolean("allowAnyHttps", value.allowAnyHttps)
                .putInt("parallelDownloads", value.parallelDownloads)
                .putString("playlistMode", value.playlistMode)
                .putInt("playlistCap", value.playlistCap)
                .putBoolean("skipDuplicates", value.skipDuplicates)
                .putBoolean("onboardingDone", value.onboardingDone)
                .putBoolean("completion", value.showCompletion)
                .putBoolean("errors", value.showErrors)
                .commit()
            check(committed)
            mutable.value = value
        }
    }
}

fun downloadRequestKey(url: String, options: DownloadOptions): String {
    val base = "${PlatformRoutes.requestIdentity(url)}|${options.qualityHeight}|${options.destinationTreeUri.orEmpty()}" +
        (if (options.itemIndex != 1) "|item=${options.itemIndex}" else "") +
        (if (options.audioOnly) "|audio" else "") +
        (if (options.photoMode == "images") "" else "|photos=${options.photoMode}:${options.slideSeconds}:${options.slideMusic}")
    val extra = buildString {
        if (!options.audioOnly && options.container != "mp4") append("|container=${options.container}")
        if (options.audioOnly && options.audioFormat != "m4a") append("|afmt=${options.audioFormat}")
        if (options.downloadSubtitles) append("|subs")
        if (options.useCookies) append("|cookies")
        if (options.customArgs.isNotBlank()) append("|args=${shortSha256(options.customArgs.trim())}")
    }
    return base + extra
}

private fun shortSha256(value: String): String {
    val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    return bytes.take(6).joinToString("") { "%02x".format(it) }
}
