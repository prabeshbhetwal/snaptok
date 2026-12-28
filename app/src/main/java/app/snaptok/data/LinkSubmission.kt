package app.snaptok.data

import app.snaptok.AppContainer
import app.snaptok.core.FailurePolicy
import app.snaptok.core.VideoLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** What a save attempt did. Badges and screens branch on this, never on message wording. */
enum class SaveOutcome { WORKING, QUEUED, SAVED, NEEDS_ACTION, FAILED }

data class SaveResult(val outcome: SaveOutcome, val message: String)

/** [leftover] holds the pasted playlist links that queued nothing, so they can stay in the input. */
data class BatchResult(val message: String, val leftover: List<String>)

enum class PlaylistStep { SINGLE, ASK, EXPAND }

/** The Save screen's playlist rule, shared by every way of saving a link. */
fun playlistStep(url: String, mode: String): PlaylistStep = when {
    !VideoLink.isPlaylistUrl(url) -> PlaylistStep.SINGLE
    mode == "whole" -> PlaylistStep.EXPAND
    // A video opened from a playlist is one video unless the user chose whole playlists.
    mode == "ask" && !url.contains("watch?v=") -> PlaylistStep.ASK
    else -> PlaylistStep.SINGLE
}

class LinkSubmission(
    private val queue: DownloadQueue,
    private val dao: DownloadDao,
    private val settings: () -> DownloadSettings,
    private val optionsFor: (String) -> DownloadOptions,
    private val playlistItems: suspend (url: String, cap: Int, useCookies: Boolean) -> List<String>,
    private val playlistFailure: (Throwable) -> String,
) {
    /** A one-tap save. NEEDS_ACTION means nothing was queued and the user has to choose. */
    suspend fun submit(text: String, onReadingPlaylist: () -> Unit = {}): SaveResult = guarded {
        val url = parse(text)
        when (playlistStep(url, settings().playlistMode)) {
            PlaylistStep.ASK -> SaveResult(SaveOutcome.NEEDS_ACTION, CHOOSE_PLAYLIST)
            PlaylistStep.EXPAND -> {
                onReadingPlaylist()
                savePlaylist(url, optionsFor(url))
            }
            PlaylistStep.SINGLE -> save(url, optionsFor(url))
        }
    }

    suspend fun save(url: String, options: DownloadOptions): SaveResult = guarded {
        val link = parse(url)
        val message = queue.enqueue(link, options)
        val saved = settings().skipDuplicates &&
            dao.findRequest(downloadRequestKey(link, options))?.status == JobStatus.SAVED
        SaveResult(if (saved) SaveOutcome.SAVED else SaveOutcome.QUEUED, message)
    }

    /** Queues at most the user's playlist limit, and says when that limit was reached. */
    suspend fun savePlaylist(url: String, options: DownloadOptions): SaveResult = guarded {
        val cap = settings().playlistCap.coerceIn(1, 100)
        val items = try {
            playlistItems(url, cap, options.useCookies)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return@guarded SaveResult(SaveOutcome.FAILED, playlistFailure(error))
        }.filter(String::isNotBlank).distinct().take(cap)
        if (items.isEmpty()) return@guarded save(url, options)
        val itemOptions = options.copy(itemIndex = 1)
        val summary = queue.enqueuePlaylist(items, itemOptions, cap = cap)
        currentCoroutineContext().ensureActive()
        val jobs = items.mapNotNull { dao.findRequest(downloadRequestKey(it, itemOptions)) }
        val outcome = when {
            jobs.isEmpty() -> SaveOutcome.FAILED
            settings().skipDuplicates && jobs.size == items.size && jobs.all { it.status == JobStatus.SAVED } -> SaveOutcome.SAVED
            else -> SaveOutcome.QUEUED
        }
        SaveResult(outcome, if (items.size == cap) "$summary (playlist limit $cap)" else summary)
    }

    /** Several pasted links. Single posts queue as before; each playlist follows the user's setting. */
    suspend fun saveBatch(urls: List<String>, options: (String) -> DownloadOptions): BatchResult {
        val mode = settings().playlistMode
        var singles = 0
        var last = ""
        val playlists = mutableListOf<String>()
        val choose = mutableListOf<String>()
        val unread = mutableListOf<String>()
        for (url in urls) {
            when (playlistStep(url, mode)) {
                PlaylistStep.SINGLE -> {
                    last = queue.enqueue(url, options(url))
                    singles++
                }
                PlaylistStep.ASK -> choose += url
                PlaylistStep.EXPAND -> {
                    val result = savePlaylist(url, options(url))
                    if (result.outcome == SaveOutcome.FAILED) unread += url else playlists += result.message
                }
            }
        }
        val parts = mutableListOf<String>()
        if (singles == 1 && urls.size == 1) parts += last
        else if (singles > 0) parts += "$singles link${if (singles == 1) "" else "s"} processed. Existing saves were kept."
        parts += playlists
        if (choose.isNotEmpty()) {
            parts += "${choose.size} playlist link${if (choose.size == 1) " needs" else "s need"} a choice. Paste one on its own to pick items."
        }
        if (unread.isNotEmpty()) {
            parts += "${unread.size} playlist${if (unread.size == 1) "" else "s"} could not be read. Try again."
        }
        return BatchResult(parts.joinToString(" · "), choose + unread)
    }

    private fun parse(text: String) =
        VideoLink.parse(text, allowAnyHttps = settings().allowAnyHttps, allowPlaylists = true).url

    private suspend fun guarded(block: suspend () -> SaveResult): SaveResult = try {
        block()
    } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        SaveResult(SaveOutcome.FAILED, "Reading the playlist timed out. Try again.")
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        SaveResult(
            SaveOutcome.FAILED,
            (error as? IllegalArgumentException)?.message
                ?: "Could not schedule this download. Open SnapTok to recover the queue.",
        )
    }

    companion object {
        const val CHOOSE_PLAYLIST = "Playlist link. Choose what to save."
    }
}

fun AppContainer.linkSubmission() = LinkSubmission(
    queue = queue,
    dao = dao,
    settings = { preferences.snapshot() },
    optionsFor = { preferences.optionsFor(it) },
    playlistItems = { url, cap, useCookies ->
        engine.inspect(url, playlistCap = cap, useCookies = useCookies).items.map { it.url }
    },
    playlistFailure = {
        (it as? IllegalArgumentException)?.message ?: FailurePolicy.classify(it, engine.isStale()).message
    },
)
