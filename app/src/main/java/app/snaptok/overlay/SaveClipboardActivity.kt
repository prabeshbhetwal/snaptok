package app.snaptok.overlay

import android.app.KeyguardManager
import android.content.ClipboardManager
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.snaptok.SnapTokApplication
import app.snaptok.ui.SnapTokTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** User-triggered foreground clipboard/capture handoff; automatic capture requires a fresh single-use ticket. */
class SaveClipboardActivity : ComponentActivity() {
    private var handled = false
    private var ticket: CaptureTicketStore.Ticket? = null
    private var captureRequested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Card { Text(if (captureRequested) "Capturing this post…" else "Saving copied link…", Modifier.padding(20.dp)) }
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
                val deadline = minOf(capture.expiresAt, SystemClock.elapsedRealtime() + 1800)
                while (SystemClock.elapsedRealtime() < deadline) {
                    val prefs = getSharedPreferences(FloatingSaveService.PREFS, MODE_PRIVATE)
                    if (!hasWindowFocus() || getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
                        !CurrentPostCapture.busy.value || !prefs.getBoolean(CurrentPostRules.MODE, false) ||
                        !prefs.getBoolean(CurrentPostRules.CONSENT, false)
                    ) break
                    val clip = runCatching { getSystemService(ClipboardManager::class.java).primaryClip }.getOrNull()
                    val text = if (clip?.itemCount == 1) clip.getItemAt(0).text?.toString() else null
                    val link = CurrentPostRules.freshLink(
                        text = text,
                        copiedAt = clip?.description?.timestamp ?: 0L,
                        clickedAt = capture.clickedAt,
                        now = System.currentTimeMillis(),
                        sourcePackage = capture.sourcePackage,
                        allowAnyHttps = settings.allowAnyHttps,
                        allowPlaylists = settings.playlistMode != "off",
                    )
                    if (link != null) {
                        enqueue(link)
                        return@launch
                    }
                    delay(120)
                }
                val message = "No fresh post link was captured. Use Share → SnapTok."
                FloatingFeedback.latest.value = SaveFeedback(message)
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
            Toast.makeText(this, "Copy a supported media link first.", Toast.LENGTH_LONG).show()
            finish()
        } else {
            enqueue(text)
        }
    }

    private fun enqueue(text: String) {
        val app = application as SnapTokApplication
        app.container.scope.launch {
            val result = try {
                app.container.queue.enqueue(text)
            } catch (e: Exception) {
                if (e is IllegalArgumentException) e.message.orEmpty() else "Could not queue the link. Open SnapTok and try again."
            }
            runOnUiThread {
                FloatingFeedback.latest.value = SaveFeedback(result)
                Toast.makeText(app, result, Toast.LENGTH_LONG).show()
                if (!isDestroyed) finish()
            }
        }
    }

    override fun onDestroy() {
        if (ticket != null) CurrentPostAccessibilityService.finishCapture()
        super.onDestroy()
    }
}
