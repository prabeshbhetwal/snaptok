package app.snaptok.data

import app.snaptok.AppContainer
import app.snaptok.core.FailurePolicy
import app.snaptok.core.VideoLink
import app.snaptok.core.usesPhotoPostRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** What a save attempt did. Badges and screens branch on this, never on message wording. */
enum class SaveOutcome { WORKING, QUEUED, SAVED, NEEDS_ACTION, FAILED }

data class SaveResult(val outcome: SaveOutcome, val message: String)

/** [leftover] holds the pasted playlist links that were not fully queued, so they can stay in the input. */
data class BatchResult(val message: String, val leftover: List<String>)

/** What the extractor found. [capReached] is set when it stopped at the requested limit. */
data class PlaylistItems(val urls: List<String>, val capReached: Boolean = false, val unreadable: Int = 0)

enum class PlaylistStep { SINGLE, ASK, EXPAND }

/** The Save screen's playlist rule, shared by every way of saving a link. */
fun playlistStep(url: String, mode: String): PlaylistStep = when {
    !VideoLink.isPlaylistUrl(url) -> PlaylistStep.SINGLE
    mode == "whole" -> PlaylistStep.EXPAND
    // A video opened from a playlist is one video unless the user chose whole playlists.
    mode == "ask" && !url.contains("watch?v=") -> PlaylistStep.ASK
    else -> PlaylistStep.SINGLE
}

/**
 * The rule for a share, the clipboard and shortcuts. There the user has not seen what the link holds, so
 * a link to a whole playlist asks even when the setting is one item.
 */
fun oneTapStep(url: String, mode: String): PlaylistStep = when (val step = playlistStep(url, mode)) {
    PlaylistStep.SINGLE -> playlistStep(url, "ask")
    else -> step
}

class LinkSubmission(
    private val queue: DownloadQueue,
    private val settings: () -> DownloadSettings,
    private val optionsFor: (String) -> DownloadOptions,
    private val playlistItems: suspend (url: String, cap: Int, useCookies: Boolean) -> PlaylistItems,
    private val playlistFailure: (Throwable) -> String,
) {
    private class Expansion(val result: SaveResult, val items: Int, val limited: Boolean)

    private val limit get() = settings().playlistCap.coerceIn(1, 100)

    /**
     * A one-tap save. A whole playlist is expanded only when [mayExpand] says the user tapped SnapTok
     * itself. NEEDS_ACTION means nothing was queued and the user has to choose.
     */
    suspend fun submit(text: String, mayExpand: Boolean = false, onReadingPlaylist: () -> Unit = {}): SaveResult = guarded {
        val url = parse(text)
        val step = oneTapStep(url, settings().playlistMode)
        when {
            step == PlaylistStep.SINGLE -> save(url, optionsFor(url))
            step == PlaylistStep.EXPAND && mayExpand -> {
                onReadingPlaylist()
                savePlaylist(url, optionsFor(url))
            }
            else -> SaveResult(SaveOutcome.NEEDS_ACTION, CHOOSE_PLAYLIST)
        }
    }

    /** One link. Once handed over it is stored and scheduled, even if the screen that sent it closes. */
    suspend fun save(url: String, options: DownloadOptions): SaveResult = guarded {
        val link = parse(url)
        val queued = withContext(NonCancellable) { queue.enqueueForResult(link, options) }
        SaveResult(queued.outcome, queued.message)
    }

    /** Queues at most the user's playlist limit, and says when that limit was reached. */
    suspend fun savePlaylist(url: String, options: DownloadOptions): SaveResult = guarded {
        val cap = limit
        val expansion = expand(url, options, cap)
        if (!expansion.limited) expansion.result
        else expansion.result.copy(message = "${expansion.result.message.removeSuffix(".")} (playlist limit $cap)")
    }

    /**
     * Several pasted links. Links pasted on their own are always queued; the playlist limit covers
     * them and everything the playlists add, across the whole batch.
     */
    suspend fun saveBatch(urls: List<String>, options: (String) -> DownloadOptions): BatchResult {
        val mode = settings().playlistMode
        val cap = limit
        val incompatible = urls.filter { usesPhotoPostRoute(it) && options(it).audioOnly }
        var room = cap - urls.count { it !in incompatible && playlistStep(it, mode) == PlaylistStep.SINGLE }
        var singles = 0
        var last = ""
        var limited = false
        val playlists = mutableListOf<String>()
        val choose = mutableListOf<String>()
        val unfinished = mutableListOf<String>()
        val noRoom = mutableListOf<String>()
        for (url in urls) {
            if (url in incompatible) continue
            when (playlistStep(url, mode)) {
                PlaylistStep.SINGLE -> {
                    currentCoroutineContext().ensureActive()
                    last = withContext(NonCancellable) { queue.enqueue(url, options(url)) }
                    singles++
                }
                PlaylistStep.ASK -> choose += url
                PlaylistStep.EXPAND -> {
                    if (room <= 0) {
                        noRoom += url
                        continue
                    }
                    val expansion = expand(url, options(url), room)
                    room -= expansion.items
                    limited = limited || expansion.limited
                    playlists += expansion.result.message
                    if (expansion.result.outcome == SaveOutcome.FAILED) unfinished += url
                }
            }
        }
        val parts = mutableListOf<String>()
        if (singles == 1 && urls.size == 1) parts += last
        else if (singles > 0) parts += "$singles link${if (singles == 1) "" else "s"} processed. Existing saves were kept."
        parts += playlists.distinct()
        if (noRoom.isNotEmpty() && singles >= cap) parts += "The links you pasted already use the playlist limit of $cap."
        else if (limited || noRoom.isNotEmpty()) parts += "Playlist limit $cap reached."
        if (noRoom.isNotEmpty()) {
            parts += "${noRoom.size} playlist link${if (noRoom.size == 1) " was" else "s were"} not read."
        }
        if (choose.isNotEmpty()) {
            parts += "${choose.size} playlist link${if (choose.size == 1) " needs" else "s need"} a choice. Paste one on its own to pick items."
        }
        if (incompatible.isNotEmpty()) {
            parts += "Photo links left in the box: ${incompatible.size}. Turn off Audio only to save them."
        }
        return BatchResult(parts.joinToString(" · "), choose + unfinished + noRoom + incompatible)
    }

    private suspend fun expand(url: String, options: DownloadOptions, room: Int): Expansion {
        fun failed(message: String, limited: Boolean = false) =
            Expansion(SaveResult(SaveOutcome.FAILED, message), 0, limited)
        val found = try {
            playlistItems(url, room, options.useCookies)
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            return failed("Reading the playlist timed out. Try again.")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return failed(playlistFailure(error))
        }
        val items = found.urls.filter(String::isNotBlank).distinct()
        if (items.isEmpty()) return failed(emptyPlaylist(found.unreadable), found.capReached)
        val taken = items.take(room)
        val queued = queue.enqueuePlaylistForResult(taken, options.copy(itemIndex = 1), cap = room)
        val detail = if (found.unreadable == 0) queued.message
            else "${queued.message}. Unavailable playlist items: ${found.unreadable}."
        return Expansion(SaveResult(queued.outcome, detail), taken.size, found.capReached || items.size >= room)
    }

    private fun parse(text: String) =
        VideoLink.parse(text, allowAnyHttps = settings().allowAnyHttps, allowPlaylists = true).url

    private suspend fun guarded(block: suspend () -> SaveResult): SaveResult = try {
        block()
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
        const val EMPTY_PLAYLIST = "No downloadable items found in this playlist."
        fun emptyPlaylist(unreadable: Int) = if (unreadable > 0)
            "$EMPTY_PLAYLIST SnapTok could not read $unreadable of its entries." else EMPTY_PLAYLIST
    }
}

private fun defaultLinkSubmission(container: AppContainer) = LinkSubmission(
    queue = container.queue,
    settings = { container.preferences.snapshot() },
    optionsFor = { container.preferences.optionsFor(it) },
    playlistItems = { url, cap, useCookies ->
        val found = container.engine.inspect(url, playlistCap = cap, useCookies = useCookies)
        PlaylistItems(found.items.map { it.url }, found.capReached, found.unreadable)
    },
    playlistFailure = {
        (it as? IllegalArgumentException)?.message ?: FailurePolicy.classify(it, container.engine.isStale()).message
    },
)

/** Tests replace this to stand in for the extractor, which needs the native runtime. */
internal var linkSubmissionFactory: (AppContainer) -> LinkSubmission = ::defaultLinkSubmission

fun AppContainer.linkSubmission() = linkSubmissionFactory(this)
