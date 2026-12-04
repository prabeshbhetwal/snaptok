package app.snaptok.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

const val DEFAULT_DESTINATION = "Gallery · Movies/SnapTok"
val DOWNLOAD_PLATFORMS = listOf("TikTok", "X", "Instagram", "YouTube", "Facebook", "Reddit", "Twitch")
val DOWNLOAD_SIZE_LIMITS = listOf(50, 100, 250, 500, 1024, 2048, 4096)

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
    val slideMusic: Boolean = true
)

internal fun DownloadOptions.withPlatformPreset(preset: PlatformPreset?): DownloadOptions = if (preset == null) this
else copy(qualityHeight = preset.qualityHeight, destinationTreeUri = preset.destinationTreeUri,
    destinationLabel = preset.destinationLabel)

data class DownloadSettings(
    val options: DownloadOptions = DownloadOptions(),
    val notificationsEnabled: Boolean = true,
    val showProgress: Boolean = true,
    val showCompletion: Boolean = true,
    val showErrors: Boolean = true,
    val theme: String = "system",
    val grid: Boolean = false,
    val reduceMotion: Boolean = false
)

class DownloadPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("download-settings", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val mutable = MutableStateFlow(DownloadSettings(
        DownloadOptions(prefs.getInt("quality", 0), prefs.getString("tree", null), prefs.getString("folder", DEFAULT_DESTINATION) ?: DEFAULT_DESTINATION,
            prefs.getBoolean("unmetered", false), prefs.getBoolean("charging", false), prefs.getInt("maxSizeMb", 1024),
            photoMode = prefs.getString("photoMode", "images") ?: "images", slideSeconds = prefs.getInt("slideSeconds", 3), slideMusic = prefs.getBoolean("slideMusic", true)),
        prefs.getBoolean("notifications", true), prefs.getBoolean("progress", true),
        prefs.getBoolean("completion", true), prefs.getBoolean("errors", true), prefs.getString("theme", "system") ?: "system", prefs.getBoolean("grid", false), prefs.getBoolean("reduceMotion", false)
    ))
    val state = mutable.asStateFlow()
    private val presets = MutableStateFlow(DOWNLOAD_PLATFORMS.mapNotNull { platform ->
        if (!prefs.getBoolean("override-$platform", false)) null
        else platform to PlatformPreset(
            prefs.getInt("quality-$platform", mutable.value.options.qualityHeight),
            prefs.getString("tree-$platform", null),
            prefs.getString("folder-$platform", DEFAULT_DESTINATION) ?: DEFAULT_DESTINATION
        )
    }.toMap())
    val platformPresets = presets.asStateFlow()

    fun snapshot() = state.value
    fun optionsFor(url: String): DownloadOptions {
        val platform = app.snaptok.core.videoPlatform(url)
        return snapshot().options.withPlatformPreset(presets.value[platform])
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
            // Retain explicit commit() verification; KTX edit(commit = true) discards its Boolean result.
            @Suppress("UseKtx")
            val edit = prefs.edit().putBoolean("override-$platform", preset != null)
            if (preset == null) {
                edit.remove("quality-$platform").remove("tree-$platform").remove("folder-$platform")
            } else {
                edit.putInt("quality-$platform", preset.qualityHeight).putString("tree-$platform", preset.destinationTreeUri)
                    .putString("folder-$platform", preset.destinationLabel)
            }
            check(edit.commit())
            presets.value = if (preset == null) presets.value - platform else presets.value + (platform to preset)
        }
    }

    suspend fun update(transform: (DownloadSettings) -> DownloadSettings) = lock.withLock {
        val value = transform(mutable.value)
        withContext(Dispatchers.IO) {
            @Suppress("UseKtx")
            val committed = prefs.edit().putInt("quality", value.options.qualityHeight)
                .putString("tree", value.options.destinationTreeUri).putString("folder", value.options.destinationLabel)
                .putBoolean("notifications", value.notificationsEnabled).putBoolean("progress", value.showProgress)
                .putBoolean("unmetered", value.options.unmetered).putBoolean("charging", value.options.charging).putInt("maxSizeMb", value.options.maxSizeMb)
                .putString("photoMode", value.options.photoMode).putInt("slideSeconds", value.options.slideSeconds).putBoolean("slideMusic", value.options.slideMusic)
                .putString("theme", value.theme).putBoolean("grid", value.grid).putBoolean("reduceMotion", value.reduceMotion)
                .putBoolean("completion", value.showCompletion).putBoolean("errors", value.showErrors).commit()
            check(committed)
            mutable.value = value
        }
    }
}

fun downloadRequestKey(url: String, options: DownloadOptions) = "$url|${options.qualityHeight}|${options.destinationTreeUri.orEmpty()}" +
    (if (options.itemIndex != 1) "|item=${options.itemIndex}" else "") + (if (options.audioOnly) "|audio" else "") +
    (if (options.photoMode == "images") "" else "|photos=${options.photoMode}:${options.slideSeconds}:${options.slideMusic}")
