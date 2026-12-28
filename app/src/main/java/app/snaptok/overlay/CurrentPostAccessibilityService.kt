package app.snaptok.overlay

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import app.snaptok.SnapTokApplication
import app.snaptok.data.SaveOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale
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

    private data class Attempt(
        val source: String,
        val profile: AppCaptureProfile,
        val deadline: Long,
        var openedShare: Boolean = false,
        var usedSystemShareSheet: Boolean = false,
    )

    private data class Control(val node: AccessibilityNodeInfo, val actionId: Int) {
        fun click() = node.performAction(actionId)
    }

    private sealed interface ControlLookup {
        data class Found(val control: Control) : ControlLookup
        data object NotFound : ControlLookup
        /** The label is there, but only inside something clickable that does not carry it, such as a comment. */
        data object Unclear : ControlLookup
        data object Ambiguous : ControlLookup
        data object TreeTruncated : ControlLookup
    }

    private sealed interface BrowserUrlLookup {
        data class Found(val url: String) : BrowserUrlLookup
        data object AddressBarHidden : BrowserUrlLookup
        data object NotFound : BrowserUrlLookup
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

    override fun onInterrupt() {
        val active = attempt
        if (active == null) {
            handler.removeCallbacksAndMessages(null)
            CurrentPostCapture.tickets.clear()
            CurrentPostCapture.busy.value = false
            return
        }
        cancel(
            "Capture interrupted. Tap again or use Share → SnapTok.",
            CaptureFailureReason.INTERRUPTED,
            active.profile.name,
        )
    }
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
        if (CurrentPostCapture.busy.value) { feedback("Capturing this post… Please wait.", SaveOutcome.WORKING); return }
        handler.removeCallbacksAndMessages(null)
        if (!allowed()) {
            CurrentPostCapture.recordFailure(
                CaptureFailureReason.CONSENT_REQUIRED,
                null,
                "Enable 1-tap current-post capture in Floating Save settings.",
            )
            feedback("Enable Save current post in SnapTok’s Floating Save settings.", SaveOutcome.NEEDS_ACTION)
            return
        }
        val root = rootInActiveWindow
        val source = root?.packageName?.toString()
        val profile = CurrentPostRules.profileFor(source)
        if (profile == null) {
            root?.let(::recycle)
            CurrentPostCapture.recordFailure(
                CaptureFailureReason.UNSUPPORTED_APP,
                null,
                "Open a supported app or browser first, or use Share → SnapTok.",
            )
            feedback("Open a supported app or browser page first, or use Share → SnapTok.", SaveOutcome.NEEDS_ACTION)
            return
        }
        CurrentPostCapture.clearDiagnostic()
        CurrentPostCapture.tickets.clear()
        val active = Attempt(requireNotNull(source), profile, SystemClock.elapsedRealtime() + CurrentPostRules.TIMEOUT_MS)
        CurrentPostCapture.busy.value = true

        // Tier 1: Mobile browser instant zero-popup address bar capture.
        if (profile.isBrowser) {
            val lookup = try {
                findBrowserUrl(requireNotNull(root), active.source, allowAnyHttps(), allowPlaylists())
            } finally {
                root?.let(::recycle)
            }
            when (lookup) {
                is BrowserUrlLookup.Found -> {
                    feedback("Capturing page…", SaveOutcome.WORKING)
                    handOffDirect(active, lookup.url)
                }
                BrowserUrlLookup.AddressBarHidden -> cancel(
                    "Address bar is hidden. Scroll up slightly to show it, then tap again.",
                    CaptureFailureReason.ADDRESS_BAR_HIDDEN,
                    profile.name,
                )
                BrowserUrlLookup.NotFound -> cancel(
                    "No supported link found in the address bar. Open a post or use Share → SnapTok.",
                    CaptureFailureReason.NO_BROWSER_URL,
                    profile.name,
                )
            }
            return
        }

        root?.let(::recycle)
        attempt = active
        feedback("Capturing ${profile.name} post…", SaveOutcome.WORKING)
        inspectSafely()
    }

    private fun findBrowserUrl(
        root: AccessibilityNodeInfo,
        sourcePackage: String,
        anyHttps: Boolean,
        playlists: Boolean,
    ): BrowserUrlLookup {
        var hiddenBarSeen = false
        // Fast O(1) lookup via Android's view-ID binder index before scanning the DOM.
        for (id in CurrentPostRules.browserUrlBarIdsFor(sourcePackage)) {
            val matched = runCatching { root.findAccessibilityNodeInfosByViewId("$sourcePackage:id/$id") }.getOrNull().orEmpty()
            var extracted: String? = null
            for (node in matched) {
                try {
                    if (extracted != null || node.isPassword || node.isFocused) continue
                    if (!node.isVisibleToUser) {
                        hiddenBarSeen = true
                        continue
                    }
                    extracted = CurrentPostRules.extractBrowserUrl(node.text, anyHttps, playlists)
                } finally {
                    recycle(node)
                }
            }
            if (extracted != null) return BrowserUrlLookup.Found(extracted)
        }

        // Bounded visible-first fallback for non-standard namespaces and synthetic trees.
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        @Suppress("DEPRECATION")
        queue.add(AccessibilityNodeInfo.obtain(root))
        var visited = 0
        val deadline = SystemClock.elapsedRealtime() + 40L
        try {
            while (queue.isNotEmpty() && visited < 600 && SystemClock.elapsedRealtime() <= deadline) {
                val node = queue.removeFirst()
                val isRoot = visited == 0
                visited++
                try {
                    if (node.isPassword) continue
                    val resName = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
                    if (resName in CurrentPostRules.browserUrlBarIds) {
                        if (!node.isVisibleToUser) {
                            hiddenBarSeen = true
                        } else if (!node.isFocused) {
                            CurrentPostRules.extractBrowserUrl(node.text, anyHttps, playlists)?.let {
                                return BrowserUrlLookup.Found(it)
                            }
                        }
                    }
                    if (!isRoot && !node.isVisibleToUser) continue
                    for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
                } finally {
                    recycle(node)
                }
            }
            return if (hiddenBarSeen) BrowserUrlLookup.AddressBarHidden else BrowserUrlLookup.NotFound
        } finally {
            queue.forEach(::recycle)
        }
    }

    private fun inspectSafely() {
        runCatching { inspect() }.onFailure {
            cancel("App controls are unavailable. Use Share → SnapTok.", CaptureFailureReason.INTERRUPTED, attempt?.profile?.name)
        }
    }

    private fun schedule() { if (!handler.hasCallbacks(tick)) handler.postDelayed(tick, 250) }

    private fun inspect() {
        val active = attempt ?: return
        val name = active.profile.name
        if (!allowed()) {
            cancel("Capture stopped. No download was started.", CaptureFailureReason.CONSENT_REQUIRED, name)
            return
        }
        if (SystemClock.elapsedRealtime() >= active.deadline) {
            val lang = Locale.getDefault().language.lowercase(Locale.ROOT)
            val unsupportedLocale = lang.isNotBlank() && lang !in CurrentPostRules.supportedLanguages
            val reason = when {
                unsupportedLocale -> CaptureFailureReason.LOCALE_UNSUPPORTED
                active.openedShare -> CaptureFailureReason.COPY_NOT_FOUND
                else -> CaptureFailureReason.SHARE_NOT_FOUND
            }
            val message = when {
                unsupportedLocale -> "1-tap labels are not yet mapped for this device language. Use Share → SnapTok."
                active.openedShare -> "Could not find $name’s Copy link control. Use Share → SnapTok."
                else -> "$name’s Share control is not exposed in a recognised form. Open Share, then tap the floating button again."
            }
            cancel(message, reason, name)
            return
        }
        val root = rootInActiveWindow
        if (root == null) { schedule(); return }
        try {
            val rootPkg = root.packageName?.toString()
            val onSystemSheet = active.openedShare && rootPkg in CurrentPostRules.systemShareSheetPackages
            if (rootPkg != active.source && !onSystemSheet) {
                cancel("You changed apps. Tap again on the $name post.", CaptureFailureReason.APP_SWITCHED, name)
                return
            }
            when (val copyLookup = uniqueControl(root, copyRows = true) {
                if (onSystemSheet) CurrentPostRules.isSystemShareSheetCopy(it)
                else CurrentPostRules.isCopy(it, active.profile)
            }) {
                ControlLookup.Ambiguous -> {
                    cancel("$name’s controls are ambiguous. Use Share → SnapTok.", CaptureFailureReason.AMBIGUOUS_CONTROLS, name)
                    return
                }
                ControlLookup.TreeTruncated -> {
                    cancel("$name’s screen is too complex to inspect safely. Use Share → SnapTok.", CaptureFailureReason.TREE_TRUNCATED, name)
                    return
                }
                is ControlLookup.Found -> {
                    active.usedSystemShareSheet = onSystemSheet
                    val clickedAt = System.currentTimeMillis()
                    val accepted = try { copyLookup.control.click() } finally { recycle(copyLookup.control.node) }
                    if (!accepted) {
                        cancel("$name did not accept Copy link. Use Share → SnapTok.", CaptureFailureReason.COPY_NOT_FOUND, name)
                        return
                    }
                    handler.removeCallbacks(tick)
                    attempt = null
                    // Allow the host app to populate the clipboard before taking focus for Android's clipboard API.
                    handler.postDelayed({
                        runCatching { handOff(active, clickedAt) }.onFailure {
                            cancel("Capture could not finish. Use Share → SnapTok.", CaptureFailureReason.INTERRUPTED, name)
                        }
                    }, 650)
                    return
                }
                // The real control may still appear, or Share may lead to it.
                ControlLookup.NotFound, ControlLookup.Unclear -> Unit
            }
            if (!active.openedShare && !onSystemSheet) {
                when (val shareLookup = uniqueControl(root) { CurrentPostRules.isShare(it, active.profile) }) {
                    ControlLookup.Ambiguous, ControlLookup.Unclear -> {
                        cancel("$name’s Share controls are ambiguous. Use Share → SnapTok.", CaptureFailureReason.AMBIGUOUS_CONTROLS, name)
                        return
                    }
                    ControlLookup.TreeTruncated -> {
                        cancel("$name’s screen is too complex to inspect safely. Use Share → SnapTok.", CaptureFailureReason.TREE_TRUNCATED, name)
                        return
                    }
                    ControlLookup.NotFound -> {
                        schedule()
                        return
                    }
                    is ControlLookup.Found -> {
                        active.openedShare = true
                        val accepted = try { shareLookup.control.click() } finally { recycle(shareLookup.control.node) }
                        if (!accepted) {
                            cancel("$name did not open Share. Use Share → SnapTok.", CaptureFailureReason.SHARE_NOT_FOUND, name)
                            return
                        }
                    }
                }
            }
        } catch (_: Exception) {
            cancel("$name’s controls changed. Use Share → SnapTok.", CaptureFailureReason.INTERRUPTED, name)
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
        if (!allowed() || SystemClock.elapsedRealtime() >= active.deadline) {
            cancel("Capture expired. Tap again.", CaptureFailureReason.CLIPBOARD_TIMEOUT, active.profile.name)
            return
        }
        val root = rootInActiveWindow
        val rootPkg = root?.packageName?.toString()
        val allowedSheet = active.usedSystemShareSheet && rootPkg in CurrentPostRules.systemShareSheetPackages
        if (root == null || (rootPkg != active.source && !allowedSheet)) {
            root?.let(::recycle)
            cancel("Capture stopped because ${active.profile.name} is no longer active.", CaptureFailureReason.APP_SWITCHED, active.profile.name)
            return
        }
        // Close only a share sheet we opened and can still recognise. Never blindly navigate Back.
        val copyLookup = uniqueControl(root, copyRows = true) {
            if (allowedSheet) CurrentPostRules.isSystemShareSheetCopy(it)
            else CurrentPostRules.isCopy(it, active.profile)
        }
        recycle(root)
        var dismissedSheet = false
        if (copyLookup is ControlLookup.Found) {
            recycle(copyLookup.control.node)
            if (active.openedShare) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                dismissedSheet = true
            }
        }
        val ticket = CurrentPostCapture.tickets.issue(
            token = UUID.randomUUID().toString(),
            clickedAt = clickedAt,
            elapsedNow = SystemClock.elapsedRealtime(),
            sourcePackage = active.source,
        )
        if (dismissedSheet) {
            // Let the share sheet finish dismissing so it doesn't race SaveClipboardActivity focus.
            handler.postDelayed({ launchReader(ticket) }, 150)
        } else {
            launchReader(ticket)
        }
    }

    private fun launchReader(ticket: CaptureTicketStore.Ticket) {
        try {
            startActivity(
                Intent(this, SaveClipboardActivity::class.java)
                    .putExtra(CurrentPostCapture.EXTRA_TOKEN, ticket.token)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
            handler.postDelayed({
                if (CurrentPostCapture.busy.value) {
                    cancel("Capture timed out. Use Share → SnapTok.", CaptureFailureReason.CLIPBOARD_TIMEOUT, CurrentPostRules.profileFor(ticket.sourcePackage)?.name)
                }
            }, CurrentPostRules.TIMEOUT_MS)
        } catch (_: Exception) {
            cancel("Open SnapTok or use Share → SnapTok to save this post.", CaptureFailureReason.INTERRUPTED, CurrentPostRules.profileFor(ticket.sourcePackage)?.name)
        }
    }

    /**
     * One visible, enabled, non-password action only. No guessed coordinates or scrolling. The clickable control must
     * carry the label itself, name it on its action, or have a shape that [wrapsControl] accepts.
     */
    private fun uniqueControl(
        root: AccessibilityNodeInfo,
        copyRows: Boolean = false,
        matches: (CharSequence?) -> Boolean,
    ): ControlLookup {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val found = mutableListOf<Control>()
        var unclear = false
        @Suppress("DEPRECATION")
        queue.add(AccessibilityNodeInfo.obtain(root))
        var visited = 0
        val deadline = SystemClock.elapsedRealtime() + 40L
        val rootPkg = root.packageName?.toString()
        try {
            while (queue.isNotEmpty() && visited < 1_500 && SystemClock.elapsedRealtime() <= deadline) {
                val node = queue.removeFirst()
                val isRoot = visited == 0
                visited++
                try {
                    if (node.isPassword) continue
                    // Prune invisible off-screen ViewPager2/RecyclerView subtrees before descending.
                    if (!isRoot && !node.isVisibleToUser) continue
                    val labelledActions = node.actionList.filter { matches(it.label) }
                    if (node.isVisibleToUser && node.isEnabled && node.packageName?.toString() == rootPkg && labelledActions.isNotEmpty()) {
                        labelledActions.forEach { action ->
                            if (found.none { sameControlNode(it.node, node) && it.actionId == action.id }) {
                                @Suppress("DEPRECATION")
                                found += Control(AccessibilityNodeInfo.obtain(node), action.id)
                            }
                        }
                        // Avoid false ambiguity from descendants inside a container that already declares the labelled action.
                        continue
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
                            val usable = canClick(target) && !target.isPassword && target.isEnabled && target.isVisibleToUser &&
                                target.packageName?.toString() == rootPkg
                            val labelled = matches(target.text) || matches(target.contentDescription) ||
                                wrapsControl(target, copyRows, matches)
                            if (usable && !labelled) unclear = true
                            if (usable && labelled &&
                                found.none { sameControlNode(it.node, target) && it.actionId == AccessibilityNodeInfo.ACTION_CLICK }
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
            if (found.size > 1) {
                found.forEach { recycle(it.node) }
                return ControlLookup.Ambiguous
            }
            if (queue.isNotEmpty()) {
                found.forEach { recycle(it.node) }
                return ControlLookup.TreeTruncated
            }
            return found.singleOrNull()?.let(ControlLookup::Found)
                ?: if (unclear) ControlLookup.Unclear else ControlLookup.NotFound
        } finally {
            queue.forEach(::recycle)
        }
    }

    /**
     * True for a clickable parent that does not carry the label itself but is still clearly the control. Visible
     * text alone never counts, because a comment can say "Share". Nothing else inside may be labelled or clickable.
     * Two shapes are accepted: a parent the size of one button around one described icon, with or without one bare
     * count, which the parent may show itself; and, for [copyRows], an unlabelled row holding the label both as
     * text and as the description of its icon.
     */
    private fun wrapsControl(target: AccessibilityNodeInfo, copyRows: Boolean, matches: (CharSequence?) -> Boolean): Boolean {
        val bounds = Rect().also { target.getBoundsInScreen(it) }
        val limit = MAX_BUTTON_SIZE_DP * resources.displayMetrics.density
        if (bounds.isEmpty || bounds.height() > limit) return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        @Suppress("DEPRECATION")
        queue.add(AccessibilityNodeInfo.obtain(target))
        var visited = 0
        var texts = 0
        var icons = 0
        var counts = 0
        try {
            while (queue.isNotEmpty()) {
                if (visited == MAX_BUTTON_NODES) return false
                val node = queue.removeFirst()
                val isTarget = visited == 0
                visited++
                try {
                    if (!isTarget && !node.isVisibleToUser) continue
                    if (node.isPassword || (!isTarget && canClick(node))) return false
                    val labels = listOf(node.text, node.contentDescription).filterNot { it.isNullOrBlank() }
                    when {
                        labels.isEmpty() -> Unit
                        labels.all(CurrentPostRules::isCount) -> counts++
                        isTarget -> return false
                        !labels.all(matches) -> return false
                        node.text.isNullOrBlank() && !isTextView(node) -> icons++
                        else -> texts++
                    }
                    for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
                } finally {
                    recycle(node)
                }
            }
            val iconButton = icons == 1 && texts == 0 && counts <= 1 && bounds.width() <= limit
            return iconButton || (copyRows && icons > 0 && texts > 0 && counts == 0)
        } finally {
            queue.forEach(::recycle)
        }
    }

    private fun isTextView(node: AccessibilityNodeInfo) =
        node.className?.let { it.endsWith("TextView") || it.endsWith("EditText") } == true

    private fun sameControlNode(a: AccessibilityNodeInfo, b: AccessibilityNodeInfo): Boolean {
        if (a == b) return true
        val boundsA = Rect().also { a.getBoundsInScreen(it) }
        val boundsB = Rect().also { b.getBoundsInScreen(it) }
        return !boundsA.isEmpty &&
            boundsA == boundsB &&
            a.windowId == b.windowId &&
            a.className == b.className &&
            a.viewIdResourceName == b.viewIdResourceName
    }

    private fun canClick(node: AccessibilityNodeInfo) =
        node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

    @Suppress("DEPRECATION")
    private fun recycle(node: AccessibilityNodeInfo) = node.recycle()

    private fun cancel(message: String, reason: CaptureFailureReason? = null, appName: String? = null) {
        handler.removeCallbacksAndMessages(null)
        attempt = null
        CurrentPostCapture.tickets.clear()
        CurrentPostCapture.busy.value = false
        if (reason != null) CurrentPostCapture.recordFailure(reason, appName, message)
        feedback(message, SaveOutcome.FAILED)
    }

    private fun feedback(message: String, outcome: SaveOutcome) {
        FloatingFeedback.latest.value = SaveFeedback(message, outcome)
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val MAX_BUTTON_SIZE_DP = 120
        private const val MAX_BUTTON_NODES = 24
        private var instance: CurrentPostAccessibilityService? = null
        internal val connected = MutableStateFlow(false)

        internal fun startCapture(): Boolean {
            val service = instance ?: return false
            runCatching { service.begin() }.onFailure { service.cancel("Capture is unavailable. Use Share → SnapTok.") }
            return true
        }

        internal fun stopCapture() { instance?.cancel("Capture stopped. No download was started.") }

        /** Ends the capture that issued [token]. A reader left over from an earlier one changes nothing. */
        internal fun finishCapture(token: String) {
            if (!CurrentPostCapture.tickets.owns(token)) return
            instance?.handler?.removeCallbacksAndMessages(null)
            CurrentPostCapture.busy.value = false
            CurrentPostCapture.tickets.clear()
        }
    }
}
