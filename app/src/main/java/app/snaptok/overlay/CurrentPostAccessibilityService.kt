package app.snaptok.overlay

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Build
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
 * - Tier 2 (Social apps): uses recognised Share and Copy link controls.
 * Zero UI tree reads or clipboard polling when idle.
 */
open class CurrentPostAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var attempt: Attempt? = null

    private data class Attempt(
        val source: String,
        val profile: AppCaptureProfile,
        val deadline: Long,
        val sourceWindow: Int,
        var openedShare: Boolean = false,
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
    }

    private sealed interface BrowserUrlLookup {
        data class Found(val url: String) : BrowserUrlLookup
        data object AddressBarHidden : BrowserUrlLookup
        data object NotFound : BrowserUrlLookup
    }

    private val tick = Runnable { inspectSafely() }

    override fun onServiceConnected() {
        instance = this
        refreshScope()
        connected.value = true
    }

    internal fun configureScope(info: AccessibilityServiceInfo) {
        val enabled = CurrentPostRules.enabled(capturePrefs)
        val expanded = enabled && capturePrefs.getBoolean(CurrentPostRules.EXPANDED_CONSENT, false)
        val packages = if (expanded) CurrentPostRules.packages + CurrentPostRules.systemShareSheetPackages
            else CurrentPostRules.legacyPackages
        info.packageNames = packages.toTypedArray()
        info.eventTypes = if (enabled) AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED else 0
        val ids = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        info.flags = if (expanded) info.flags or ids else info.flags and ids.inv()
    }

    private fun refreshScope() {
        val info = serviceInfo ?: return
        configureScope(info)
        serviceInfo = info
        if (Build.VERSION.SDK_INT >= 33) clearCache()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Android uses the package-scoped window events to update its node cache. The tap drives inspection.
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

    private val capturePrefs by lazy { getSharedPreferences(FloatingSaveService.PREFS, MODE_PRIVATE) }

    private fun allowed(profile: AppCaptureProfile? = null): Boolean =
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            if (profile == null) CurrentPostRules.enabled(capturePrefs) else CurrentPostRules.allowed(capturePrefs, profile)

    private fun readActiveRoot(): AccessibilityNodeInfo? {
        // A same-window panel can change before its content event reaches the cache.
        if (Build.VERSION.SDK_INT >= 33) clearCache()
        return rootInActiveWindow
    }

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
        val root = readActiveRoot()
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
        if (!allowed(profile)) {
            root?.let(::recycle)
            cancel("Choose Enable more apps in Floating Save settings, or use Share → SnapTok.", CaptureFailureReason.CONSENT_REQUIRED)
            return
        }
        CurrentPostCapture.clearDiagnostic()
        CurrentPostCapture.tickets.clear()
        val captureRoot = requireNotNull(root)
        val active = Attempt(requireNotNull(source), profile, SystemClock.elapsedRealtime() + CurrentPostRules.TIMEOUT_MS, captureRoot.windowId)
        attempt = active
        CurrentPostCapture.busy.value = true

        // Tier 1: Mobile browser instant zero-popup address bar capture.
        if (profile.isBrowser) {
            val lookup = try {
                findBrowserUrl(captureRoot, active.source)
            } finally {
                recycle(captureRoot)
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

        feedback("Capturing ${profile.name} post…", SaveOutcome.WORKING)
        try {
            inspectWindow(active, captureRoot)
        } finally {
            recycle(captureRoot)
        }
    }

    private fun findBrowserUrl(root: AccessibilityNodeInfo, sourcePackage: String): BrowserUrlLookup {
        val settings = (application as? SnapTokApplication)?.container?.preferences?.snapshot()
        val deadline = scanTimeMillis() + SCAN_TIMEOUT_MS
        var hiddenBarSeen = false
        var url: String? = null
        // Check all exact IDs, even after a match. Never scan web content for URL-like text.
        for (id in CurrentPostRules.browserUrlBarIdsFor(sourcePackage)) {
            if (scanTimeMillis() >= deadline) return BrowserUrlLookup.NotFound
            val viewId = "$sourcePackage:id/$id"
            val nodes = findNodesByViewId(root, viewId)
            try {
                if (nodes.size > MAX_BUTTON_NODES) return BrowserUrlLookup.NotFound
                for (node in nodes) {
                    if (node.packageName?.toString() != sourcePackage || node.windowId != root.windowId ||
                        node.viewIdResourceName != viewId || node.isPassword
                    ) return BrowserUrlLookup.NotFound
                    if (!node.isVisibleToUser) {
                        hiddenBarSeen = true
                        continue
                    }
                    if (url != null || node.isFocused || !node.isEnabled || node.isShowingHintText) return BrowserUrlLookup.NotFound
                    url = CurrentPostRules.extractBrowserUrl(
                        node.text, settings?.allowAnyHttps ?: true, settings?.playlistMode != "off",
                    ) ?: return BrowserUrlLookup.NotFound
                }
            } finally {
                nodes.forEach(::recycle)
            }
        }
        return when {
            url != null -> BrowserUrlLookup.Found(url)
            hiddenBarSeen -> BrowserUrlLookup.AddressBarHidden
            else -> BrowserUrlLookup.NotFound
        }
    }

    private fun inspectSafely() {
        runCatching { inspect() }.onFailure {
            cancel("App controls are unavailable. Use Share → SnapTok.", CaptureFailureReason.INTERRUPTED, attempt?.profile?.name)
        }
    }

    private fun schedule() { if (!handler.hasCallbacks(tick)) handler.postDelayed(tick, POLL_INTERVAL_MS) }

    private fun inspect() {
        val active = attempt ?: return
        val name = active.profile.name
        if (!allowed(active.profile)) {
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
        val root = readActiveRoot()
        if (root == null) { schedule(); return }
        try {
            inspectWindow(active, root)
        } finally {
            recycle(root)
        }
    }

    private fun inspectWindow(active: Attempt, root: AccessibilityNodeInfo) {
        val name = active.profile.name
        val rootPkg = root.packageName?.toString()
        val onSystemSheet = active.openedShare && capturePrefs.getBoolean(CurrentPostRules.EXPANDED_CONSENT, false) &&
            isSystemShareSheet(root, rootPkg)
        if ((!onSystemSheet && rootPkg != active.source) || (!active.openedShare && root.windowId != active.sourceWindow)) {
            val message = if (active.openedShare) "If the share sheet is open, choose SnapTok to finish."
                else "The active window changed. Tap again on the $name post."
            cancel(message, CaptureFailureReason.APP_SWITCHED, name)
            return
        }
        val copy = Selector(copyRows = true) {
            if (onSystemSheet) CurrentPostRules.isSystemShareSheetCopy(it)
            else CurrentPostRules.isCopy(it, active.profile)
        }
        val share = if (active.openedShare) null else Selector { CurrentPostRules.isShare(it, active.profile) }
        val selectors = listOfNotNull(copy, share)
        try {
            val budget = ScanBudget(MAX_CONTROL_NODES)
            val scan = walk(root, budget, selectors) { node, isRoot, remaining ->
                if (node.isPassword || node.isEditable || node.windowId != root.windowId ||
                    node.packageName?.toString() != rootPkg || (!isRoot && !node.isVisibleToUser)
                ) {
                    return@walk null
                }
                if (!node.isVisibleToUser || !node.isEnabled) return@walk remaining
                remaining.filterNot { it.inspect(node, rootPkg, budget.deadline) }.takeIf { it.isNotEmpty() }
            }
            when (scan) {
                ScanResult.NODE_LIMIT -> {
                    cancel("$name’s screen is too complex to inspect safely. Use Share → SnapTok.", CaptureFailureReason.TREE_TRUNCATED, name)
                    return
                }
                ScanResult.TIME_LIMIT -> {
                    schedule()
                    return
                }
                ScanResult.COMPLETE -> Unit
            }
            if (SystemClock.elapsedRealtime() >= active.deadline) {
                schedule()
                return
            }
            val copyLookup = copy.result()
            val shareLookup = share?.result()
            if (copyLookup == ControlLookup.Ambiguous ||
                (copyLookup !is ControlLookup.Found && (shareLookup == ControlLookup.Ambiguous || shareLookup == ControlLookup.Unclear))
            ) {
                cancel("$name’s controls are ambiguous. Use Share → SnapTok.", CaptureFailureReason.AMBIGUOUS_CONTROLS, name)
                return
            }
            val isCopy = copyLookup is ControlLookup.Found
            val selector = if (isCopy) copy else share
            val control = ((copyLookup as? ControlLookup.Found) ?: (shareLookup as? ControlLookup.Found))?.control
            if (selector == null || control == null) {
                schedule()
                return
            }
            val current = readActiveRoot()
            val sameWindow = current != null && current.packageName?.toString() == rootPkg && current.windowId == root.windowId
            current?.let(::recycle)
            if (!sameWindow) {
                cancel("The active window changed. Tap again on the $name post.", CaptureFailureReason.APP_SWITCHED, name)
                return
            }
            if (!selector.isCurrent(control, root, budget.deadline) ||
                (rootPkg == "android" && control.node.viewIdResourceName != CHOOSER_COPY_ID)
            ) {
                cancel("$name’s controls changed. Tap again on the post.", CaptureFailureReason.INTERRUPTED, name)
                return
            }
            if (SystemClock.elapsedRealtime() >= active.deadline) {
                schedule()
                return
            }
            if (!allowed(active.profile) || (onSystemSheet && !capturePrefs.getBoolean(CurrentPostRules.EXPANDED_CONSENT, false))) {
                cancel("Capture stopped. No download was started.", CaptureFailureReason.CONSENT_REQUIRED, name)
                return
            }
            if (isCopy) {
                val clickedAt = System.currentTimeMillis()
                val copyDeadline = SystemClock.elapsedRealtime() + COPY_WINDOW_SETTLE_MS
                if (!control.click()) {
                    cancel("$name did not accept Copy link. Use Share → SnapTok.", CaptureFailureReason.COPY_NOT_FOUND, name)
                    return
                }
                handler.removeCallbacks(tick)
                scheduleHandoff(active, clickedAt, copyDeadline, rootPkg.takeIf { onSystemSheet }, root.windowId)
                return
            }
            if (!control.click()) {
                cancel("$name did not open Share. Use Share → SnapTok.", CaptureFailureReason.SHARE_NOT_FOUND, name)
                return
            }
            active.openedShare = true
        } finally {
            selectors.forEach(Selector::close)
        }
        schedule()
    }

    @Suppress("DEPRECATION")
    private fun isSystemShareSheet(root: AccessibilityNodeInfo, packageName: String?): Boolean {
        if (packageName == null || packageName !in CurrentPostRules.systemShareSheetPackages) return false
        val info = runCatching { packageManager.getApplicationInfo(packageName, 0) }.getOrNull() ?: return false
        if (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) return false
        if (packageName != "android") return true
        // The framework also hosts unrelated dialogs. Only accept its chooser's own Copy button.
        val nodes = findNodesByViewId(root, CHOOSER_COPY_ID)
        return try {
            nodes.singleOrNull()?.let {
                it.windowId == root.windowId && it.packageName == packageName && it.viewIdResourceName == CHOOSER_COPY_ID &&
                    it.isVisibleToUser && !it.isPassword
            } == true
        } finally {
            nodes.forEach(::recycle)
        }
    }

    private fun handOffDirect(active: Attempt, directUrl: String) {
        val root = if (allowed(active.profile)) readActiveRoot() else null
        val confirmed = try {
            root != null && root.windowId == active.sourceWindow && root.packageName?.toString() == active.source &&
                findBrowserUrl(root, active.source) == BrowserUrlLookup.Found(directUrl)
        } finally {
            root?.let(::recycle)
        }
        if (!allowed(active.profile)) {
            cancel("Capture stopped. No download was started.", CaptureFailureReason.CONSENT_REQUIRED, active.profile.name)
            return
        }
        if (!confirmed || SystemClock.elapsedRealtime() >= active.deadline) {
            cancel("The page changed. Tap again on the post.", CaptureFailureReason.APP_SWITCHED, active.profile.name)
            return
        }
        val ticket = CurrentPostCapture.tickets.issue(
            token = UUID.randomUUID().toString(),
            clickedAt = System.currentTimeMillis(),
            elapsedNow = SystemClock.elapsedRealtime(),
            sourcePackage = active.source,
            directUrl = directUrl,
        )
        launchReader(ticket)
    }

    private fun scheduleHandoff(active: Attempt, clickedAt: Long, windowDeadline: Long, sheetPackage: String?, copyWindow: Int) {
        handler.postDelayed({
            runCatching {
                if (!allowed(active.profile) || (sheetPackage != null && !capturePrefs.getBoolean(CurrentPostRules.EXPANDED_CONSENT, false))) {
                    cancel("Capture stopped. No download was started.", CaptureFailureReason.CONSENT_REQUIRED, active.profile.name)
                    return@postDelayed
                }
                val root = readActiveRoot()
                val rootPkg = root?.packageName?.toString()
                val sameSheet = rootPkg != null && rootPkg == sheetPackage && root?.windowId == copyWindow
                // Copy in a pre-opened native dialog can return to its underlying post window.
                val sameSource = rootPkg == active.source && (!active.openedShare || root?.windowId == active.sourceWindow ||
                    (sheetPackage == null && root?.windowId == copyWindow))
                root?.let(::recycle)
                if (root == null && SystemClock.elapsedRealtime() < windowDeadline) {
                    scheduleHandoff(active, clickedAt, windowDeadline, sheetPackage, copyWindow)
                    return@postDelayed
                }
                if (!sameSource && !sameSheet) {
                    cancel("The active app changed after Copy link. Tap again on the post.", CaptureFailureReason.APP_SWITCHED, active.profile.name)
                    return@postDelayed
                }
                val ticket = CurrentPostCapture.tickets.issue(
                    token = UUID.randomUUID().toString(),
                    clickedAt = clickedAt,
                    elapsedNow = SystemClock.elapsedRealtime(),
                    sourcePackage = active.source,
                )
                launchReader(ticket)
            }.onFailure {
                cancel("Capture could not finish. Use Share → SnapTok.", CaptureFailureReason.INTERRUPTED, active.profile.name)
            }
        }, POLL_INTERVAL_MS)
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

    private inner class Selector(
        private val copyRows: Boolean = false,
        private val matches: (CharSequence?) -> Boolean,
    ) {
        private val found = mutableListOf<Control>()
        private var unclear = false

        private fun exactLabel(node: AccessibilityNodeInfo): Boolean {
            val text = node.text
            val description = node.contentDescription
            val textMatches = matches(text)
            val descriptionMatches = matches(description)
            return (textMatches || descriptionMatches) &&
                (textMatches || text.isNullOrBlank() || (!copyRows && CurrentPostRules.isCount(text))) &&
                (descriptionMatches || description.isNullOrBlank() || (!copyRows && CurrentPostRules.isCount(description)))
        }

        /** A declared action takes precedence over duplicate labels in its own descendants. */
        fun inspect(node: AccessibilityNodeInfo, rootPkg: String?, deadline: Long): Boolean {
            if (found.size > 1) return true
            val labelledActions = node.actionList.filter { matches(it.label) }
            if (labelledActions.isNotEmpty()) {
                for (action in labelledActions) {
                    add(node, action.id)
                    if (found.size > 1) break
                }
                return true
            }
            if (!exactLabel(node)) return false
            var target: AccessibilityNodeInfo? = copyNode(node)
            try {
                for (depth in 0..3) {
                    val candidate = target ?: break
                    if (candidate.isPassword || candidate.isEditable || !candidate.isEnabled || !candidate.isVisibleToUser ||
                        candidate.packageName?.toString() != rootPkg || scanTimeMillis() >= deadline
                    ) break
                    if (canClick(candidate)) {
                        if (exactLabel(candidate) ||
                            wrapsControl(candidate, copyRows, matches, deadline)
                        ) {
                            add(candidate, AccessibilityNodeInfo.ACTION_CLICK)
                        } else {
                            unclear = true
                        }
                        break
                    }
                    if (depth == 3) break
                    val parent = candidate.parent
                    recycle(candidate)
                    target = parent
                }
            } finally {
                target?.let(::recycle)
            }
            return false
        }

        private fun add(node: AccessibilityNodeInfo, actionId: Int) {
            if (found.none { it.node == node && it.actionId == actionId }) {
                found += Control(copyNode(node), actionId)
            }
        }

        fun isCurrent(control: Control, root: AccessibilityNodeInfo, deadline: Long): Boolean {
            val node = control.node
            // Refresh goes back to the provider even on Android versions without explicit cache clearing.
            if (!node.refresh() || node.windowId != root.windowId || node.packageName?.toString() != root.packageName?.toString() ||
                node.isPassword || node.isEditable || !node.isEnabled || !node.isVisibleToUser
            ) return false
            if (node.actionList.any { it.id == control.actionId && matches(it.label) }) return true
            return control.actionId == AccessibilityNodeInfo.ACTION_CLICK && canClick(node) &&
                (exactLabel(node) || wrapsControl(node, copyRows, matches, deadline))
        }

        fun result(): ControlLookup = when {
            found.size > 1 -> ControlLookup.Ambiguous
            found.size == 1 -> ControlLookup.Found(found.single())
            unclear -> ControlLookup.Unclear
            else -> ControlLookup.NotFound
        }

        fun close() = found.forEach { recycle(it.node) }
    }

    internal open fun scanTimeMillis(): Long = SystemClock.elapsedRealtime()

    internal open fun findNodesByViewId(root: AccessibilityNodeInfo, viewId: String): List<AccessibilityNodeInfo> =
        root.findAccessibilityNodeInfosByViewId(viewId)

    private inner class ScanBudget(
        var remaining: Int,
        val deadline: Long = scanTimeMillis() + SCAN_TIMEOUT_MS,
    )

    private enum class ScanResult { COMPLETE, TIME_LIMIT, NODE_LIMIT }

    private class Frame<T : Any>(val node: AccessibilityNodeInfo, val children: T, var index: Int = 0)

    /**
     * Walk one branch at a time. Charge each child request to the budget, including null children,
     * so a single wide node cannot bypass either the time or size limit.
     */
    private fun <T : Any> walk(
        root: AccessibilityNodeInfo,
        budget: ScanBudget,
        initial: T,
        visit: (AccessibilityNodeInfo, Boolean, T) -> T?,
    ): ScanResult {
        if (scanTimeMillis() >= budget.deadline) return ScanResult.TIME_LIMIT
        val children = visit(root, true, initial)
        if (children == null) {
            return if (scanTimeMillis() >= budget.deadline) ScanResult.TIME_LIMIT else ScanResult.COMPLETE
        }
        val stack = ArrayDeque<Frame<T>>()
        stack.addLast(Frame(root, children))
        try {
            while (stack.isNotEmpty()) {
                if (scanTimeMillis() >= budget.deadline) return ScanResult.TIME_LIMIT
                val frame = stack.last()
                if (frame.index == frame.node.childCount) {
                    if (stack.removeLast().node !== root) recycle(frame.node)
                    continue
                }
                if (budget.remaining-- <= 0) return ScanResult.NODE_LIMIT
                val child = frame.node.getChild(frame.index++) ?: continue
                var retained = false
                try {
                    val next = visit(child, false, frame.children)
                    if (next != null) {
                        stack.addLast(Frame(child, next))
                        retained = true
                    }
                } finally {
                    if (!retained) recycle(child)
                }
            }
            return ScanResult.COMPLETE
        } finally {
            stack.forEach { if (it.node !== root) recycle(it.node) }
        }
    }

    /**
     * True for a clickable parent that does not carry the label itself but is still clearly the control. Visible
     * text alone never counts, because a comment can say "Share". Nothing else inside may be labelled or clickable.
     * Two shapes are accepted: a parent the size of one button around one described icon, with or without one bare
     * count, which the parent may show itself; and, for [copyRows], an unlabelled row holding the label both as
     * text and as the description of its icon.
     */
    private fun wrapsControl(
        target: AccessibilityNodeInfo,
        copyRows: Boolean,
        matches: (CharSequence?) -> Boolean,
        deadline: Long,
    ): Boolean {
        val bounds = Rect().also { target.getBoundsInScreen(it) }
        val limit = MAX_BUTTON_SIZE_DP * resources.displayMetrics.density
        if (bounds.isEmpty || bounds.height() > limit) return false
        var valid = true
        var texts = 0
        var icons = 0
        var counts = 0
        val scan = walk(target, ScanBudget(MAX_BUTTON_NODES - 1, deadline), Unit) { node, isTarget, _ ->
            if (!isTarget && !node.isVisibleToUser) return@walk null
            if (node.isPassword || node.isEditable || node.windowId != target.windowId ||
                node.packageName != target.packageName || (!isTarget && canClick(node))
            ) {
                valid = false
                return@walk null
            }
            val labels = listOf(node.text, node.contentDescription).filterNot { it.isNullOrBlank() }
            when {
                labels.isEmpty() -> Unit
                labels.all(CurrentPostRules::isCount) -> counts++
                isTarget || !labels.all(matches) -> valid = false
                node.text.isNullOrBlank() && !isTextView(node) -> icons++
                else -> texts++
            }
            if (valid) Unit else null
        }
        val iconButton = icons == 1 && texts == 0 && counts <= 1 && bounds.width() <= limit
        return scan == ScanResult.COMPLETE && valid && (iconButton || (copyRows && icons > 0 && texts > 0 && counts == 0))
    }

    private fun isTextView(node: AccessibilityNodeInfo) =
        node.className?.let { it.endsWith("TextView") || it.endsWith("EditText") } == true

    @Suppress("DEPRECATION")
    private fun copyNode(node: AccessibilityNodeInfo) = AccessibilityNodeInfo.obtain(node)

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
        private const val CHOOSER_COPY_ID = "android:id/chooser_copy_button"
        private const val POLL_INTERVAL_MS = 250L
        private const val COPY_WINDOW_SETTLE_MS = 1_000L
        private const val SCAN_TIMEOUT_MS = 75L
        private const val MAX_CONTROL_NODES = 1_500
        private const val MAX_BUTTON_SIZE_DP = 120
        private const val MAX_BUTTON_NODES = 24
        private var instance: CurrentPostAccessibilityService? = null
        internal val connected = MutableStateFlow(false)

        internal fun startCapture(): Boolean {
            val service = instance ?: return false
            runCatching { service.begin() }.onFailure { service.cancel("Capture is unavailable. Use Share → SnapTok.") }
            return true
        }

        internal fun refreshConsent() { instance?.refreshScope() }

        internal fun stopCapture() { instance?.cancel("Capture stopped. No download was started.") }

        /** Ends the capture that issued [token]. A reader left over from an earlier one changes nothing. */
        internal fun finishCapture(token: String) {
            if (!CurrentPostCapture.tickets.owns(token)) return
            instance?.let {
                it.handler.removeCallbacksAndMessages(null)
                it.attempt = null
            }
            CurrentPostCapture.busy.value = false
            CurrentPostCapture.tickets.clear()
        }
    }
}
