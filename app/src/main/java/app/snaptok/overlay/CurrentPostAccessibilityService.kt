package app.snaptok.overlay

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import app.snaptok.SnapTokApplication
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/**
 * Tap-triggered multi-platform capture:
 * - Tier 1 (Browsers): reads the visible address bar directly with zero popup.
 * - Tier 2 (Social apps): runs safe Share -> Copy link automation on verified English controls.
 * Zero UI tree reads or clipboard polling when idle.
 */
open class CurrentPostAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var attempt: Attempt? = null
    private var ambiguousControls = false

    private data class Attempt(
        val source: String,
        val profile: AppCaptureProfile,
        val deadline: Long,
        var openedShare: Boolean = false,
    )

    private data class Control(val node: AccessibilityNodeInfo, val actionId: Int) {
        fun click() = node.performAction(actionId)
    }

    private val tick = Runnable { inspectSafely() }

    override fun onServiceConnected() {
        instance = this
        connected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No tree access, event content retention or monitoring outside a requested capture.
        if (attempt != null) schedule()
    }

    override fun onInterrupt() { cancel("Capture interrupted. Tap again or use Share → SnapTok.") }
    override fun onUnbind(intent: Intent?): Boolean { disconnect(); return super.onUnbind(intent) }
    override fun onDestroy() { disconnect(); super.onDestroy() }

    private fun disconnect() {
        if (instance === this) { instance = null; connected.value = false }
        handler.removeCallbacksAndMessages(null)
        attempt = null
        CurrentPostCapture.tickets.clear()
        CurrentPostCapture.busy.value = false
    }

    private fun allowed(): Boolean {
        val prefs = getSharedPreferences(FloatingSaveService.PREFS, MODE_PRIVATE)
        return prefs.getBoolean(CurrentPostRules.MODE, false) && prefs.getBoolean(CurrentPostRules.CONSENT, false) &&
            !getSystemService(KeyguardManager::class.java).isKeyguardLocked
    }

    private fun allowAnyHttps(): Boolean =
        (application as? SnapTokApplication)?.container?.preferences?.snapshot()?.allowAnyHttps ?: true

    private fun allowPlaylists(): Boolean =
        (application as? SnapTokApplication)?.container?.preferences?.snapshot()?.playlistMode != "off"

    private fun begin() {
        if (CurrentPostCapture.busy.value) { feedback("Capturing this post… Please wait."); return }
        handler.removeCallbacksAndMessages(null)
        if (!allowed()) { feedback("Enable Save current post in SnapTok’s Floating Save settings."); return }
        val root = rootInActiveWindow
        val source = root?.packageName?.toString()
        val profile = CurrentPostRules.profileFor(source)
        if (profile == null) {
            root?.let(::recycle)
            feedback("Open a supported app or browser page first, or use Share → SnapTok.")
            return
        }
        CurrentPostCapture.tickets.clear()
        val active = Attempt(requireNotNull(source), profile, SystemClock.elapsedRealtime() + CurrentPostRules.TIMEOUT_MS)
        CurrentPostCapture.busy.value = true

        // Tier 1: Mobile browser instant zero-popup address bar capture.
        if (profile.isBrowser) {
            val browserUrl = try {
                findBrowserUrl(requireNotNull(root), allowAnyHttps(), allowPlaylists())
            } finally {
                root?.let(::recycle)
            }
            if (browserUrl != null) {
                feedback("Capturing page…")
                handOffDirect(active, browserUrl)
                return
            }
            cancel("No supported link found in the address bar. Open a post or use Share → SnapTok.")
            return
        }

        root?.let(::recycle)
        attempt = active
        feedback("Capturing ${profile.name} post…")
        inspectSafely()
    }

    private fun findBrowserUrl(root: AccessibilityNodeInfo, anyHttps: Boolean, playlists: Boolean): String? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        @Suppress("DEPRECATION")
        queue.add(AccessibilityNodeInfo.obtain(root))
        var visited = 0
        try {
            while (queue.isNotEmpty() && visited++ < 350) {
                val node = queue.removeFirst()
                try {
                    if (node.isPassword) continue
                    val resName = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
                    if (node.isVisibleToUser && resName in CurrentPostRules.browserUrlBarIds) {
                        CurrentPostRules.extractBrowserUrl(node.text, anyHttps, playlists)?.let { return it }
                    }
                    for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
                } finally {
                    recycle(node)
                }
            }
            return null
        } finally {
            queue.forEach(::recycle)
        }
    }

    private fun inspectSafely() {
        runCatching { inspect() }.onFailure { cancel("App controls are unavailable. Use Share → SnapTok.") }
    }

    private fun schedule() { if (!handler.hasCallbacks(tick)) handler.postDelayed(tick, 250) }

    private fun inspect() {
        val active = attempt ?: return
        val name = active.profile.name
        if (!allowed()) { cancel("Capture stopped. No download was started."); return }
        if (SystemClock.elapsedRealtime() >= active.deadline) {
            cancel(
                if (active.openedShare) "Could not find $name’s Copy link control. Use Share → SnapTok."
                else "$name’s Share control is not exposed in a recognised form. Open Share, then tap the floating button again.",
            )
            return
        }
        val root = rootInActiveWindow
        if (root == null) { schedule(); return }
        try {
            if (root.packageName?.toString() != active.source) {
                cancel("You changed apps. Tap again on the $name post.")
                return
            }
            val copy = uniqueControl(root) { CurrentPostRules.isCopy(it, active.profile) }
            if (ambiguousControls) { cancel("$name’s controls are ambiguous. Use Share → SnapTok."); return }
            if (copy != null) {
                val clickedAt = System.currentTimeMillis()
                val accepted = try { copy.click() } finally { recycle(copy.node) }
                if (!accepted) { cancel("$name did not accept Copy link. Use Share → SnapTok."); return }
                handler.removeCallbacks(tick)
                attempt = null
                // Allow the host app to populate the clipboard before taking focus for Android's clipboard API.
                handler.postDelayed({
                    runCatching { handOff(active, clickedAt) }.onFailure { cancel("Capture could not finish. Use Share → SnapTok.") }
                }, 650)
                return
            }
            if (!active.openedShare) {
                val share = uniqueControl(root) { CurrentPostRules.isShare(it, active.profile) }
                if (ambiguousControls) { cancel("$name’s Share controls are ambiguous. Use Share → SnapTok."); return }
                if (share == null) { schedule(); return }
                active.openedShare = true
                val accepted = try { share.click() } finally { recycle(share.node) }
                if (!accepted) { cancel("$name did not open Share. Use Share → SnapTok."); return }
            }
        } catch (_: Exception) {
            cancel("$name’s controls changed. Use Share → SnapTok.")
            return
        } finally {
            recycle(root)
        }
        schedule()
    }

    private fun handOffDirect(active: Attempt, directUrl: String) {
        val ticket = CurrentPostCapture.tickets.issue(
            token = UUID.randomUUID().toString(),
            clickedAt = System.currentTimeMillis(),
            elapsedNow = SystemClock.elapsedRealtime(),
            sourcePackage = active.source,
            directUrl = directUrl,
        )
        launchReader(ticket)
    }

    private fun handOff(active: Attempt, clickedAt: Long) {
        if (!allowed() || SystemClock.elapsedRealtime() >= active.deadline) { cancel("Capture expired. Tap again."); return }
        val root = rootInActiveWindow
        if (root == null || root.packageName?.toString() != active.source) {
            root?.let(::recycle)
            cancel("Capture stopped because ${active.profile.name} is no longer active.")
            return
        }
        // Close only a share sheet we opened and can still recognise. Never blindly navigate Back.
        val copy = uniqueControl(root) { CurrentPostRules.isCopy(it, active.profile) }
        recycle(root)
        if (copy != null) {
            recycle(copy.node)
            if (active.openedShare) performGlobalAction(GLOBAL_ACTION_BACK)
        }
        val ticket = CurrentPostCapture.tickets.issue(
            token = UUID.randomUUID().toString(),
            clickedAt = clickedAt,
            elapsedNow = SystemClock.elapsedRealtime(),
            sourcePackage = active.source,
        )
        launchReader(ticket)
    }

    private fun launchReader(ticket: CaptureTicketStore.Ticket) {
        try {
            startActivity(
                Intent(this, SaveClipboardActivity::class.java)
                    .putExtra(CurrentPostCapture.EXTRA_TOKEN, ticket.token)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
            handler.postDelayed({
                if (CurrentPostCapture.busy.value) cancel("Capture timed out. Use Share → SnapTok.")
            }, CurrentPostRules.TIMEOUT_MS)
        } catch (_: Exception) {
            cancel("Open SnapTok or use Share → SnapTok to save this post.")
        }
    }

    /** One visible, enabled, non-password action only. No guessed coordinates or scrolling. */
    private fun uniqueControl(root: AccessibilityNodeInfo, matches: (CharSequence?) -> Boolean): Control? {
        ambiguousControls = false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val found = mutableListOf<Control>()
        @Suppress("DEPRECATION")
        queue.add(AccessibilityNodeInfo.obtain(root))
        var visited = 0
        try {
            while (queue.isNotEmpty() && visited++ < 400) {
                val node = queue.removeFirst()
                try {
                    if (node.isPassword) continue
                    val labelledActions = node.actionList.filter { matches(it.label) }
                    if (node.isVisibleToUser && node.isEnabled && node.packageName?.toString() == root.packageName?.toString() && labelledActions.isNotEmpty()) {
                        labelledActions.forEach { action ->
                            if (found.none { it.node == node && it.actionId == action.id }) {
                                @Suppress("DEPRECATION")
                                found += Control(AccessibilityNodeInfo.obtain(node), action.id)
                            }
                        }
                    } else if (node.isVisibleToUser && node.isEnabled && (matches(node.text) || matches(node.contentDescription))) {
                        @Suppress("DEPRECATION")
                        var target: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
                        var depth = 0
                        while (target != null && !canClick(target) && depth++ < 3) {
                            val parent = target.parent
                            recycle(target)
                            target = parent
                        }
                        if (target != null) {
                            if (canClick(target) && target.isEnabled && target.isVisibleToUser && target.packageName?.toString() == root.packageName?.toString() &&
                                found.none { it.node == target && it.actionId == AccessibilityNodeInfo.ACTION_CLICK }
                            ) {
                                found += Control(target, AccessibilityNodeInfo.ACTION_CLICK)
                            } else {
                                recycle(target)
                            }
                        }
                    }
                    for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
                } finally {
                    recycle(node)
                }
            }
            if (queue.isNotEmpty() || found.size != 1) {
                ambiguousControls = queue.isNotEmpty() || found.size > 1
                found.forEach { recycle(it.node) }
                return null
            }
            return found.single()
        } finally {
            queue.forEach(::recycle)
        }
    }

    private fun canClick(node: AccessibilityNodeInfo) =
        node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

    @Suppress("DEPRECATION")
    private fun recycle(node: AccessibilityNodeInfo) = node.recycle()

    private fun cancel(message: String) {
        handler.removeCallbacksAndMessages(null)
        attempt = null
        CurrentPostCapture.tickets.clear()
        CurrentPostCapture.busy.value = false
        feedback(message)
    }

    private fun feedback(message: String) {
        FloatingFeedback.latest.value = SaveFeedback(message)
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private var instance: CurrentPostAccessibilityService? = null
        internal val connected = MutableStateFlow(false)

        internal fun startCapture(): Boolean {
            val service = instance ?: return false
            runCatching { service.begin() }.onFailure { service.cancel("Capture is unavailable. Use Share → SnapTok.") }
            return true
        }

        internal fun stopCapture() { instance?.cancel("Capture stopped. No download was started.") }

        internal fun finishCapture() {
            instance?.handler?.removeCallbacksAndMessages(null)
            CurrentPostCapture.busy.value = false
            CurrentPostCapture.tickets.clear()
        }
    }
}
