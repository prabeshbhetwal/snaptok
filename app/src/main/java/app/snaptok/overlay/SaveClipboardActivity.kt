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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
            ticket = CurrentPostCapture.tickets.take(intent.getStringExtra(CurrentPostCapture.EXTRA_TOKEN), SystemClock.elapsedRealtime())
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
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { cancel() }
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier
                            .border(1.dp, semantics.hairline, RoundedCornerShape(22.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {},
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
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            TextButton(onClick = { cancel() }) { Text("Cancel") }
                        }
                    }
                }
            }
        }
        // Tier 1 browser captures already extracted a verified URL — queue immediately without waiting for clipboard!
        ticket?.directUrl?.let { direct ->
            handled = true
            enqueue(direct)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled || isFinishing) return
        handled = true
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            finish()
            return
        }
        val app = application as SnapTokApplication
        val settings = app.container.preferences.snapshot()
        if (captureRequested) {
            lifecycleScope.launch {
                val capture = ticket ?: return@launch
                val clipboard = getSystemService(ClipboardManager::class.java)
                val initialTimestamp = runCatching { clipboard.primaryClipDescription?.timestamp ?: 0L }.getOrDefault(0L)
                val clipEvents = Channel<Unit>(Channel.CONFLATED)
                val listener = ClipboardManager.OnPrimaryClipChangedListener { clipEvents.trySend(Unit) }
                runCatching { clipboard.addPrimaryClipChangedListener(listener) }
                var liveClipObserved = false
                var lastReadTimestamp = Long.MIN_VALUE
                try {
                    val deadline = minOf(capture.expiresAt, SystemClock.elapsedRealtime() + 4_500L)
                    while (SystemClock.elapsedRealtime() < deadline) {
                        val prefs = getSharedPreferences(FloatingSaveService.PREFS, MODE_PRIVATE)
                        if (!hasWindowFocus() || getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
                            !CurrentPostCapture.tickets.owns(capture.token) ||
                            !CurrentPostCapture.busy.value || !prefs.getBoolean(CurrentPostRules.MODE, false) ||
                            !prefs.getBoolean(CurrentPostRules.CONSENT, false)
                        ) break

                        // Inspect ClipDescription metadata first so we avoid triggering Android 12+ paste toasts on stale data.
                        val descTimestamp = runCatching { clipboard.primaryClipDescription?.timestamp ?: 0L }.getOrDefault(0L)
                        val freshByTimestamp = descTimestamp >= capture.clickedAt
                        val freshByLiveChange = liveClipObserved && descTimestamp != initialTimestamp
                        if ((freshByTimestamp || freshByLiveChange) && descTimestamp != lastReadTimestamp) {
                            lastReadTimestamp = descTimestamp
                            val clip = runCatching { clipboard.primaryClip }.getOrNull()
                            val text = if (clip?.itemCount == 1) clip.getItemAt(0).text?.toString() else null
                            val rawCopiedAt = clip?.description?.timestamp ?: descTimestamp
                            val effectiveCopiedAt = if (rawCopiedAt >= capture.clickedAt) rawCopiedAt
                            else if (freshByLiveChange) capture.clickedAt else rawCopiedAt
                            val now = maxOf(System.currentTimeMillis(), effectiveCopiedAt)
                            val link = CurrentPostRules.freshLink(
                                text = text,
                                copiedAt = effectiveCopiedAt,
                                clickedAt = capture.clickedAt,
                                now = now,
                                sourcePackage = capture.sourcePackage,
                                allowAnyHttps = settings.allowAnyHttps,
                                allowPlaylists = settings.playlistMode != "off",
                            )
                            if (link != null) {
                                CurrentPostCapture.clearDiagnostic()
                                enqueue(link)
                                return@launch
                            }
                        }

                        val remaining = deadline - SystemClock.elapsedRealtime()
                        if (remaining <= 0L) break
                        if (withTimeoutOrNull(minOf(250L, remaining)) { clipEvents.receive() } != null) {
                            liveClipObserved = true
                        }
                    }
                } finally {
                    runCatching { clipboard.removePrimaryClipChangedListener(listener) }
                    clipEvents.close()
                }
                // A stopped or replaced capture has already said why; leave the current one alone.
                if (!CurrentPostCapture.tickets.owns(capture.token)) {
                    finish()
                    return@launch
                }
                val message = "No fresh post link was captured. Use Share → SnapTok."
                CurrentPostCapture.recordFailure(
                    CaptureFailureReason.CLIPBOARD_TIMEOUT,
                    CurrentPostRules.profileFor(capture.sourcePackage)?.name,
                    message,
                )
                FloatingFeedback.latest.value = SaveFeedback(message, SaveOutcome.FAILED)
                Toast.makeText(this@SaveClipboardActivity, message, Toast.LENGTH_LONG).show()
                finish()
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

    /** Stops a playlist read. A single link already handed over is still queued. */
    private fun cancel() {
        submission?.cancel()
        finish()
    }

    private fun enqueue(text: String) {
        val app = application as SnapTokApplication
        // The link is in hand, so the capture deadline must not report a timeout while it is queued.
        ticket?.let { CurrentPostAccessibilityService.finishCapture(it.token) }
        // Only a tap on the floating button may expand a whole playlist without asking.
        val floatingTap = captureRequested || intent.getBooleanExtra(EXTRA_FLOATING_TAP, false)
        // Undispatched, so a single link is already with the queue before anything can cancel it.
        val job = app.container.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val result = app.container.linkSubmission().submit(text, mayExpand = floatingTap) { readingPlaylist = true }
            runOnUiThread {
                FloatingFeedback.latest.value = SaveFeedback(result.message, result.outcome)
                if (result.outcome == SaveOutcome.NEEDS_ACTION) {
                    if (!isFinishing && !isDestroyed) startActivity(ShareActivity.optionsIntent(this@SaveClipboardActivity, text))
                } else {
                    Toast.makeText(app, result.message, Toast.LENGTH_LONG).show()
                }
                if (!isDestroyed) finish()
            }
        }
        submission = job
        if (floatingTap && readingPlaylist) {
            FloatingPlaylistRead.job = job
            job.invokeOnCompletion { error -> if (error is CancellationException) runOnUiThread { finish() } }
        }
    }

    override fun onDestroy() {
        if (isFinishing) submission?.cancel()
        ticket?.let { CurrentPostAccessibilityService.finishCapture(it.token) }
        super.onDestroy()
    }

    companion object {
        internal const val EXTRA_FLOATING_TAP = "app.snaptok.FLOATING_TAP"
    }
}
