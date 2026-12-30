package app.snaptok.overlay

import android.app.KeyguardManager
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.snaptok.SnapTokApplication
import app.snaptok.data.SaveOutcome
import app.snaptok.data.linkSubmission
import app.snaptok.ui.LocalSnapTokSemanticColors
import app.snaptok.ui.ShareActivity
import app.snaptok.ui.SnapTokTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** User-triggered foreground clipboard/capture handoff; automatic capture requires a fresh single-use ticket. */
class SaveClipboardActivity : ComponentActivity() {
    private var handled = false
    private var ticket: CaptureTicketStore.Ticket? = null
    private var captureRequested = false
    private var submission: Job? = null
    private var readingPlaylist by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Back, Cancel and a tap outside all end the same way.
        onBackPressedDispatcher.addCallback(this) { cancel() }
        captureRequested = intent.hasExtra(CurrentPostCapture.EXTRA_TOKEN)
        if (savedInstanceState != null) { finish(); return }
        if (captureRequested) {
            ticket = CurrentPostCapture.tickets.take(
                intent.getStringExtra(CurrentPostCapture.EXTRA_TOKEN), SystemClock.elapsedRealtime(),
            ) { CurrentPostAccessibilityService.finishCapture(it) }
            if (ticket == null) {
                Toast.makeText(this, "Capture expired. Tap the floating button again.", Toast.LENGTH_LONG).show()
                finish()
                return
            }
        }
        val snapshot = (application as SnapTokApplication).container.preferences.snapshot()
        setContent {
            SnapTokTheme(snapshot.theme, snapshot.dynamicColor) {
                val semantics = LocalSnapTokSemanticColors.current
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) { detectTapGestures { cancel() } }
                        .systemBarsPadding()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier
                            .border(1.dp, semantics.hairline, RoundedCornerShape(22.dp))
                            .pointerInput(Unit) { detectTapGestures {} },
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                when {
                                    readingPlaylist -> "Reading playlist…"
                                    captureRequested -> "Capturing this post…"
                                    else -> "Saving copied link…"
                                },
                                Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            TextButton(onClick = { cancel() }) { Text("Cancel") }
                        }
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled || isFinishing) return
        handled = true
        val capture = ticket
        if (capture != null && !canReadCapture(capture)) {
            failCapture(capture)
            return
        }
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            if (capture != null) failCapture(capture) else finish()
            return
        }
        val app = application as SnapTokApplication
        val settings = app.container.preferences.snapshot()
        if (capture != null) {
            val direct = capture.directUrl
            if (direct != null) {
                val confirmed = CurrentPostRules.extractBrowserUrl(direct, settings.allowAnyHttps, settings.playlistMode != "off")
                if (confirmed == direct) enqueue(direct) else failCapture(capture)
                return
            }
            lifecycleScope.launch {
                val clipboard = getSystemService(ClipboardManager::class.java)
                val clipEvents = Channel<Unit>(Channel.CONFLATED)
                val listener = ClipboardManager.OnPrimaryClipChangedListener { clipEvents.trySend(Unit) }
                runCatching { clipboard.addPrimaryClipChangedListener(listener) }
                var lastReadTimestamp = Long.MIN_VALUE
                try {
                    val deadline = minOf(capture.expiresAt, SystemClock.elapsedRealtime() + 4_500L)
                    while (SystemClock.elapsedRealtime() < deadline) {
                        if (!canReadCapture(capture)) {
                            failCapture(capture)
                            return@launch
                        }

                        // Inspect ClipDescription metadata first so we avoid triggering Android 12+ paste toasts on stale data.
                        // Only Android's own copy time shows a clip is newer than the press on Copy link. A clip
                        // without one is never read, and the capture ends as a failure below.
                        val descTimestamp = if (hasWindowFocus()) {
                            runCatching { clipboard.primaryClipDescription?.timestamp ?: 0L }.getOrDefault(0L)
                        } else 0L
                        if (descTimestamp > capture.clickedAt && descTimestamp <= System.currentTimeMillis() &&
                            descTimestamp != lastReadTimestamp && hasWindowFocus()
                        ) {
                            val clip = runCatching { clipboard.primaryClip }.getOrNull()
                            if (clip != null && clip.description.timestamp == descTimestamp) {
                                lastReadTimestamp = descTimestamp
                                val text = if (clip.itemCount == 1) clip.getItemAt(0).text?.toString() else null
                                val link = CurrentPostRules.freshLink(
                                    text = text,
                                    copiedAt = descTimestamp,
                                    clickedAt = capture.clickedAt,
                                    now = System.currentTimeMillis(),
                                    sourcePackage = capture.sourcePackage,
                                    allowAnyHttps = settings.allowAnyHttps,
                                    allowPlaylists = settings.playlistMode != "off",
                                )
                                if (link != null && hasWindowFocus() && canReadCapture(capture)) {
                                    CurrentPostCapture.clearDiagnostic()
                                    enqueue(link)
                                    return@launch
                                }
                            }
                        }

                        val remaining = deadline - SystemClock.elapsedRealtime()
                        if (remaining <= 0L) break
                        withTimeoutOrNull(minOf(250L, remaining)) { clipEvents.receive() }
                    }
                } finally {
                    runCatching { clipboard.removePrimaryClipChangedListener(listener) }
                    clipEvents.close()
                }
                failCapture(
                    capture,
                    CaptureFailureReason.CLIPBOARD_TIMEOUT,
                    "No fresh post link was captured. Use Share → SnapTok.",
                )
            }
            return
        }
        // Text only: never dereference arbitrary clipboard content URIs.
        val text = runCatching {
            getSystemService(ClipboardManager::class.java).primaryClip?.let {
                if (it.itemCount > 0) it.getItemAt(0).text?.toString() else null
            }
        }.getOrNull()
        if (text.isNullOrBlank()) {
            val message = "Copy a supported media link first."
            FloatingFeedback.latest.value = SaveFeedback(message, SaveOutcome.NEEDS_ACTION)
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            finish()
        } else {
            enqueue(text)
        }
    }

    private fun canReadCapture(capture: CaptureTicketStore.Ticket): Boolean {
        val prefs = getSharedPreferences(FloatingSaveService.PREFS, MODE_PRIVATE)
        val profile = CurrentPostRules.profileFor(capture.sourcePackage) ?: return false
        return profile.isBrowser == (capture.directUrl != null) && CurrentPostRules.allowed(prefs, profile) &&
            !isFinishing && CurrentPostCapture.tickets.owns(capture.token) && CurrentPostCapture.busy.value &&
            SystemClock.elapsedRealtime() < capture.expiresAt && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
    }

    override fun onPause() {
        super.onPause()
        val capture = ticket ?: return
        if (!isFinishing && CurrentPostCapture.tickets.owns(capture.token)) failCapture(capture)
    }

    private fun failCapture(
        capture: CaptureTicketStore.Ticket,
        reason: CaptureFailureReason = CaptureFailureReason.INTERRUPTED,
        message: String = "Capture was interrupted. Tap again on the post or use Share → SnapTok.",
    ) {
        if (isFinishing) return
        // A stopped or replaced capture has already reported its outcome.
        if (CurrentPostCapture.tickets.owns(capture.token)) {
            CurrentPostCapture.recordFailure(reason, CurrentPostRules.profileFor(capture.sourcePackage)?.name, message)
            FloatingFeedback.latest.value = SaveFeedback(message, SaveOutcome.FAILED)
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            CurrentPostAccessibilityService.finishCapture(capture.token)
        }
        finish()
    }

    /** Stops a playlist read. A single link already handed over is still queued. */
    private fun cancel() {
        ticket?.let { CurrentPostAccessibilityService.finishCapture(it.token) }
        submission?.cancel()
        finish()
    }

    private fun enqueue(text: String) {
        val app = application as SnapTokApplication
        // The link is in hand, so the capture deadline must not report a timeout while it is queued.
        ticket?.let {
            if (!canReadCapture(it) || !hasWindowFocus()) {
                failCapture(it)
                return
            }
            CurrentPostAccessibilityService.finishCapture(it.token)
        }
        // Only a tap on the floating button may expand a whole playlist without asking.
        val session = intent.getStringExtra(EXTRA_FLOATING_SESSION)
        // Floating Save was turned off after the tap: no playlist may start, and nothing more is shown for one.
        val ended = session != null && session != FloatingPlaylistReads.session
        val floatingTap = captureRequested || (session != null && !ended)
        // Undispatched, so a single link is already with the queue before anything can cancel it.
        val job = app.container.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val result = app.container.linkSubmission().submit(text, mayExpand = floatingTap) { readingPlaylist = true }
            runOnUiThread {
                val asks = result.outcome == SaveOutcome.NEEDS_ACTION
                // A playlist left over from an ended session gives a newly shown button nothing to act on.
                if (!asks || !ended) FloatingFeedback.latest.value = SaveFeedback(result.message, result.outcome)
                if (asks) {
                    if (!ended && !isFinishing && !isDestroyed) startActivity(ShareActivity.optionsIntent(this@SaveClipboardActivity, text))
                } else {
                    Toast.makeText(app, result.message, Toast.LENGTH_LONG).show()
                }
                if (!isDestroyed) finish()
            }
        }
        submission = job
        if (floatingTap && readingPlaylist) {
            FloatingPlaylistReads.add(job)
            job.invokeOnCompletion { error -> if (error is CancellationException) runOnUiThread { finish() } }
        }
    }

    override fun onDestroy() {
        // A recreated reader closes itself, so nothing would be left to stop a playlist read.
        if (isFinishing || readingPlaylist) submission?.cancel()
        ticket?.let { CurrentPostAccessibilityService.finishCapture(it.token) }
        super.onDestroy()
    }

    companion object {
        /** Set for a tap on the floating button, to the Floating Save session it came from. */
        internal const val EXTRA_FLOATING_SESSION = "app.snaptok.FLOATING_SESSION"
    }
}
