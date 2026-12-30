package app.snaptok.overlay

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import app.snaptok.data.SaveOutcome
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.Locale

/** Synthetic UI trees verify routing/safety; these are not evidence of TikTok compatibility. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CurrentPostServiceTest {
    class FixtureService : CurrentPostAccessibilityService() {
        var tree: AccessibilityNodeInfo? = null
        var reads = 0
        var scanStepMs = 0L
        var browserViewIdMatches: List<AccessibilityNodeInfo>? = null
        var browserLookupDelayMs = 0L
        var onLookup: (() -> Unit)? = null
        var lookups = 0
        private var scanOffsetMs = 0L
        fun connect() = onServiceConnected()
        @Suppress("DEPRECATION") override fun getRootInActiveWindow(): AccessibilityNodeInfo? {
            reads++
            return tree?.let(AccessibilityNodeInfo::obtain)
        }

        override fun scanTimeMillis(): Long {
            scanOffsetMs += scanStepMs
            return super.scanTimeMillis() + scanOffsetMs
        }

        override fun findNodesByViewId(root: AccessibilityNodeInfo, viewId: String): List<AccessibilityNodeInfo> {
            lookups++
            scanOffsetMs += browserLookupDelayMs
            onLookup?.invoke()
            return browserViewIdMatches ?: (0 until root.childCount).mapNotNull { root.getChild(it) }
                .filter { it.viewIdResourceName == viewId }
        }
    }
    private lateinit var service: FixtureService
    private val source = "com.zhiliaoapp.musically"
    private var clicks = mutableListOf<String>()
    @Before fun setup() {
        service = Robolectric.buildService(FixtureService::class.java).create().get()
        service.getSharedPreferences(FloatingSaveService.PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(CurrentPostRules.MODE, true).putBoolean(CurrentPostRules.CONSENT, true)
            .putBoolean(CurrentPostRules.EXPANDED_CONSENT, true).commit()
        service.connect()
    }
    @After fun cleanup() {
        service.onDestroy()
        CurrentPostCapture.tickets.clear()
        CurrentPostCapture.clearDiagnostic()
    }
    @Suppress("DEPRECATION") private fun node(label: String = "", pkg: String = source, visible: Boolean = true, action: (() -> Boolean)? = null): AccessibilityNodeInfo =
        AccessibilityNodeInfo.obtain().apply {
            packageName = pkg; text = label; isVisibleToUser = visible; isEnabled = true; isClickable = action != null
            if (action != null) shadowOf(this).setOnPerformActionListener { _, _ -> clicks += label; action() }
        }
    private fun tree(vararg children: AccessibilityNodeInfo, pkg: String = source): AccessibilityNodeInfo = node(pkg = pkg).apply {
        children.forEach { shadowOf(this).addChild(it) }
    }
    private fun advance(millis: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis)) }
    @Test fun systemEventScopeStartsClosedAndTracksCurrentConsent() {
        val legacy = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
            "com.zhiliaoapp.musically.go", "com.ss.android.ugc.trill.go")
        val android = "http://schemas.android.com/apk/res/android"
        service.resources.getXml(app.snaptok.R.xml.current_post_accessibility).use { xml ->
            if (xml.next() == org.xmlpull.v1.XmlPullParser.START_DOCUMENT) xml.nextTag()
            assertEquals(legacy, xml.getAttributeValue(android, "packageNames").split(",").toSet())
            assertNull(xml.getAttributeValue(android, "accessibilityEventTypes"))
            assertNull(xml.getAttributeValue(android, "accessibilityFlags"))
        }
        val info = AccessibilityServiceInfo()
        val ids = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        val types = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        prefs.edit().remove(CurrentPostRules.EXPANDED_CONSENT).commit()
        service.configureScope(info)
        assertEquals(legacy, info.packageNames.toSet())
        assertEquals(types, info.eventTypes)
        assertEquals(0, info.flags and ids)

        prefs.edit().putBoolean(CurrentPostRules.EXPANDED_CONSENT, true).commit()
        service.configureScope(info)
        assertEquals(36, info.packageNames.size)
        assertEquals(CurrentPostRules.packages + CurrentPostRules.systemShareSheetPackages, info.packageNames.toSet())
        assertEquals(ids, info.flags and ids)
        prefs.edit().putBoolean(CurrentPostRules.MODE, false).commit()
        service.configureScope(info)
        assertEquals(legacy, info.packageNames.toSet())
        assertEquals(0, info.eventTypes)
        assertEquals(0, info.flags and ids)
        assertEquals(0, service.reads)
    }

    @Test fun idleEventsDoNotReadOtherApps() {
        service.tree = tree(node("Share", action = { true }))
        repeat(5) { service.onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)) }
        advance(1000)
        assertEquals(0, service.reads); assertTrue(clicks.isEmpty())
    }
    @Test fun explicitConsentIsRequiredBeforeInspection() {
        service.getSharedPreferences(FloatingSaveService.PREFS, Context.MODE_PRIVATE).edit().putBoolean(CurrentPostRules.CONSENT, false).commit()
        CurrentPostAccessibilityService.startCapture()
        assertEquals(0, service.reads); assertFalse(CurrentPostCapture.busy.value)
    }
    @Test fun unsupportedAppCannotTriggerActionsOrClipboardHandoff() {
        service.tree = tree(node("Share", pkg = "other.app", action = { true }), pkg = "other.app")
        CurrentPostAccessibilityService.startCapture(); advance(1000)
        assertTrue(clicks.isEmpty()); assertNull(shadowOf(service).nextStartedActivity)
        assertFalse(CurrentPostCapture.busy.value)
    }
    @Test fun captureFeedbackCarriesItsOutcome() {
        service.tree = tree(pkg = "other.app")
        CurrentPostAccessibilityService.startCapture()
        assertEquals(SaveOutcome.NEEDS_ACTION, FloatingFeedback.latest.value.outcome)
        service.tree = tree()
        CurrentPostAccessibilityService.startCapture()
        assertEquals(SaveOutcome.WORKING, FloatingFeedback.latest.value.outcome)
        CurrentPostAccessibilityService.stopCapture()
        assertEquals(SaveOutcome.FAILED, FloatingFeedback.latest.value.outcome)
    }
    private fun box(height: Int, action: (() -> Boolean)? = null) = node(action = action).apply {
        @Suppress("DEPRECATION") setBoundsInScreen(android.graphics.Rect(0, 0, 400, height))
    }
    private fun assertNeverPressed(container: AccessibilityNodeInfo) {
        service.tree = tree(container)
        CurrentPostAccessibilityService.startCapture(); advance(1000)
        assertTrue(clicks.isEmpty()); assertNull(shadowOf(service).nextStartedActivity)
        CurrentPostAccessibilityService.stopCapture()
    }
    @Test fun anUnrelatedClickableAncestorIsNeverPressed() {
        // A post that opens when tapped, with a Share label that is not a button.
        assertNeverPressed(box(1200) { true }.apply { shadowOf(this).addChild(node("Share")) })
        // A comment that says "Share", beside its author.
        assertNeverPressed(box(80) { true }.apply {
            shadowOf(this).addChild(node("Someone")); shadowOf(this).addChild(node("Share"))
        })
        // A row described as something else.
        assertNeverPressed(box(80) { true }.apply {
            contentDescription = "Open profile"; shadowOf(this).addChild(node("Share"))
        })
        // A row that also holds another button.
        assertNeverPressed(box(80) { true }.apply {
            shadowOf(this).addChild(node("Share")); shadowOf(this).addChild(node(action = { true }))
        })
    }
    /** A one-word comment looks like this: a clickable row of button size whose only content is the text. */
    private fun commentRow(text: String) = box(80) { true }.apply { shadowOf(this).addChild(node(text)) }

    @Test fun aCommentRowThatOnlySaysShareIsNeverPressed() {
        service.tree = tree(commentRow("Share"))
        CurrentPostAccessibilityService.startCapture()
        assertTrue(clicks.isEmpty())
        assertFalse(CurrentPostCapture.busy.value)
        assertEquals(CaptureFailureReason.AMBIGUOUS_CONTROLS, CurrentPostCapture.lastDiagnostic.value?.reason)
        assertTrue(FloatingFeedback.latest.value.text.contains("Use Share → SnapTok"))
        advance(9000)
        assertTrue(clicks.isEmpty()); assertNull(shadowOf(service).nextStartedActivity)
    }
    @Test fun commentRowsDoNotStopTheRealControls() {
        val sheet = tree(commentRow("Copy link"), node("Copy link", action = { service.tree = tree(); true }))
        service.tree = tree(commentRow("Copy link"), commentRow("Share"),
            node("", action = { service.tree = sheet; true }).apply { contentDescription = "Share video 25K shares" })
        CurrentPostAccessibilityService.startCapture(); advance(1200)
        assertEquals(listOf("", "Copy link"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }
    private fun icon(description: String = "Share video", type: String = "android.widget.ImageView") =
        node().apply { contentDescription = description; className = type }
    /** An unlabelled clickable parent the size of one button. */
    private fun button(vararg children: AccessibilityNodeInfo, width: Int = 80, action: () -> Boolean = { true }) =
        box(80, action).apply {
            @Suppress("DEPRECATION") setBoundsInScreen(android.graphics.Rect(0, 0, width, 80))
            children.forEach { shadowOf(this).addChild(it) }
        }
    private fun assertShareThenCopy(share: (AccessibilityNodeInfo) -> AccessibilityNodeInfo) {
        clicks.clear()
        val sheet = tree(node("Copy link", action = { service.tree = tree(); true }))
        service.tree = share(sheet)
        CurrentPostAccessibilityService.startCapture(); advance(1200)
        assertEquals(listOf("", "Copy link"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
        CurrentPostAccessibilityService.stopCapture()
    }
    @Test fun aShareIconInsideAnUnlabelledButtonIsPressed() {
        assertShareThenCopy { sheet -> tree(button(icon()) { service.tree = sheet; true }) }
    }
    @Test fun aButtonAroundAShareIconAndItsCountIsPressed() {
        assertShareThenCopy { sheet -> tree(button(icon(), node("25.1K")) { service.tree = sheet; true }) }
    }
    @Test fun aButtonThatShowsTheCountItselfIsPressed() {
        assertShareThenCopy { sheet -> tree(button(icon()) { service.tree = sheet; true }.apply { text = "25.1K" }) }
    }
    @Test fun aButtonWithOtherTextOrASecondCountIsNeverPressed() {
        assertNeverPressed(button(icon()).apply { text = "Someone" })
        assertNeverPressed(button(icon()).apply { text = "25.1K"; contentDescription = "Open profile" })
        assertNeverPressed(button(icon(), node("12")).apply { text = "25.1K" })
    }
    @Test fun aFullWidthRowAroundAShareIconIsNeverPressed() {
        assertNeverPressed(button(icon(), width = 400))
        assertNeverPressed(button(icon(), node("25.1K"), width = 400))
    }
    @Test fun aSmallButtonIsOnlyPressedForAnIconOnItsOwn() {
        // Visible text, even in a small bubble, and text that is only described.
        assertNeverPressed(button(node("Share")))
        assertNeverPressed(button(icon("Share", type = "android.widget.TextView")))
        // An icon beside text, another label, a second icon or another button.
        assertNeverPressed(button(icon("Share"), node("Share")))
        assertNeverPressed(button(icon(), node("Someone")))
        assertNeverPressed(button(icon(), icon()))
        assertNeverPressed(button(icon(), node(action = { true })))
    }
    @Test fun aShareButtonBesideACommentThatSaysShareIsPressed() {
        // The button carries its own label.
        assertShareThenCopy { sheet ->
            tree(commentRow("Share"), node(action = { service.tree = sheet; true }).apply { contentDescription = "Share video" })
        }
        // Only its icon does.
        assertShareThenCopy { sheet -> tree(commentRow("Share"), button(icon()) { service.tree = sheet; true }) }
    }
    @Test fun twoShareButtonsStayAmbiguous() {
        service.tree = tree(button(icon()), node(action = { true }).apply { contentDescription = "Share video" })
        CurrentPostAccessibilityService.startCapture(); advance(1000)
        assertTrue(clicks.isEmpty())
        assertEquals(CaptureFailureReason.AMBIGUOUS_CONTROLS, CurrentPostCapture.lastDiagnostic.value?.reason)
    }

    @Suppress("DEPRECATION")
    @Test fun distinctControlsAtIdenticalBoundsStayAmbiguous() {
        val first = node("Copy link", action = { true }).apply { setBoundsInScreen(Rect(0, 0, 120, 48)) }
        val second = node("Copy link", action = { true }).apply { setBoundsInScreen(Rect(0, 0, 120, 48)) }
        service.tree = tree(first, second)
        CurrentPostAccessibilityService.startCapture()
        assertTrue(clicks.isEmpty())
        assertEquals(CaptureFailureReason.AMBIGUOUS_CONTROLS, CurrentPostCapture.lastDiagnostic.value?.reason)
    }

    @Test fun aWideIncompleteTreeCannotAuthorizeACopy() {
        val first = node("Copy link", action = { true })
        val children = Array(1_501) { node(visible = false) }
        service.tree = tree(first, *children)
        CurrentPostAccessibilityService.startCapture()
        assertTrue(clicks.isEmpty())
        assertEquals(CaptureFailureReason.TREE_TRUNCATED, CurrentPostCapture.lastDiagnostic.value?.reason)
    }

    @Test fun slowSharePanelScanRetriesWithoutActingOnThePartialResult() {
        val copy = node("Copy link", action = { service.tree = tree(); true })
        service.tree = tree(node("Share", action = { service.tree = tree(copy); true }))
        CurrentPostAccessibilityService.startCapture()
        service.scanStepMs = 20
        advance(500)
        assertEquals(listOf("Share"), clicks)
        assertTrue(CurrentPostCapture.busy.value)
        assertNull(CurrentPostCapture.lastDiagnostic.value)

        service.scanStepMs = 0
        advance(600)
        assertEquals(listOf("Share", "Copy link"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }

    @Test fun aControlThatDisappearsDuringRefreshRequiresAnotherTap() {
        val stale = node("Share", action = { true })
        shadowOf(stale).setRefreshReturnValue(false)
        service.tree = tree(stale)
        CurrentPostAccessibilityService.startCapture()
        service.tree = tree(node("Share", action = { true }))
        advance(1000)
        assertTrue(clicks.isEmpty())
        assertFalse(CurrentPostCapture.busy.value)
        assertEquals(CaptureFailureReason.INTERRUPTED, CurrentPostCapture.lastDiagnostic.value?.reason)
    }
    @Test fun editableOrContradictoryControlsAreNeverPressed() {
        assertNeverPressed(node("Copy link", action = { true }).apply { isEditable = true })
        assertNeverPressed(node("Share", action = { true }).apply { contentDescription = "Open profile" })
        assertNeverPressed(node("Send", action = { true }).apply { contentDescription = "Copy link" })
        assertNeverPressed(node("Share", action = { true }).apply { contentDescription = "Copy link" })
    }

    @Test fun aPasswordParentIsNeverPressed() {
        val label = node("Share")
        val container = node()
        shadowOf(container).addChild(label)
        // The walk skips password fields, so this stands for a parent that changes between reads.
        val field = box(80) { true }.apply { isPassword = true }
        shadowOf(field).addChild(label)
        service.tree = tree(container)
        CurrentPostAccessibilityService.startCapture(); advance(1000)
        assertTrue(clicks.isEmpty())
    }
    @Test fun oneTapRunsShareThenCopyAndCreatesSingleUseHandoff() {
        val copied = tree()
        val sheet = tree(node("Copy link", action = { service.tree = copied; true }))
        service.tree = tree(node("Share video", action = { service.tree = sheet; true }))
        CurrentPostAccessibilityService.startCapture(); advance(1200)
        assertEquals(listOf("Share video", "Copy link"), clicks)
        val intent = shadowOf(service).nextStartedActivity
        assertEquals(SaveClipboardActivity::class.java.name, intent?.component?.className)
        val token = intent?.getStringExtra(CurrentPostCapture.EXTRA_TOKEN)
        assertNotNull(CurrentPostCapture.tickets.take(token, android.os.SystemClock.elapsedRealtime()))
        assertNull(CurrentPostCapture.tickets.take(token, android.os.SystemClock.elapsedRealtime()))
    }
    @Test fun observedTikTokCountedButtonOpensShareAndCopies() {
        val sheet = tree(node("Copy link", action = { service.tree = tree(); true }))
        service.tree = tree(node("", action = { service.tree = sheet; true }).apply { contentDescription = "Share video 25K shares" })
        CurrentPostAccessibilityService.startCapture(); advance(1200)
        assertEquals(2, clicks.size)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }
    @Test fun ambiguousCopyControlsNeverClickAnything() {
        service.tree = tree(node("Copy link", action = { true }), node("Copy link", action = { true }), node("Share", action = { true }))
        CurrentPostAccessibilityService.startCapture(); advance(1000)
        assertTrue(clicks.isEmpty()); assertFalse(CurrentPostCapture.busy.value)
    }
    @Test fun invisibleAndUnrelatedControlsAreIgnored() {
        service.tree = tree(node("Share", visible = false, action = { true }), node("Share profile", action = { true }), node("Send", action = { true }))
        CurrentPostAccessibilityService.startCapture(); advance(1000)
        assertTrue(clicks.isEmpty()); assertNull(shadowOf(service).nextStartedActivity)
    }
    @Test fun switchingAppsStopsBeforeCopy() {
        service.tree = tree(node("Share", action = { service.tree = tree(pkg = "other.app"); true }))
        CurrentPostAccessibilityService.startCapture(); advance(1000)
        assertEquals(listOf("Share"), clicks); assertFalse(CurrentPostCapture.busy.value)
        assertNull(shadowOf(service).nextStartedActivity)
    }

    private fun AccessibilityNodeInfo.inWindow(id: Int): AccessibilityNodeInfo = apply {
        val window = AccessibilityWindowInfo()
        shadowOf(window).setId(id)
        shadowOf(this).setAccessibilityWindowInfo(window)
    }

    @Test fun copyingFromAnAlreadyOpenNativeDialogCanReturnToThePost() {
        val post = tree().inWindow(71)
        val copy = node("Copy link", action = { service.tree = post; true }).inWindow(72)
        service.tree = tree(copy).inWindow(72)
        assertNotEquals(post.windowId, service.tree!!.windowId)
        CurrentPostAccessibilityService.startCapture()
        advance(600)
        assertEquals(listOf("Copy link"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }

    @Test fun copyingFromAnOverflowMenuCanDismissBothWindowsWithoutAnotherClick() {
        val post = tree(node("Share", action = { true }).inWindow(71)).inWindow(71)
        val sheet = tree(node("Copy link", action = { service.tree = post; true }).inWindow(73)).inWindow(73)
        service.tree = tree(node("Share", action = { service.tree = sheet; true }).inWindow(72)).inWindow(72)
        CurrentPostAccessibilityService.startCapture()
        advance(900)
        assertEquals(listOf("Share", "Copy link"), clicks)
        val token = shadowOf(service).nextStartedActivity?.getStringExtra(CurrentPostCapture.EXTRA_TOKEN)
        assertEquals(source, CurrentPostCapture.tickets.take(token, android.os.SystemClock.elapsedRealtime())?.sourcePackage)
    }

    @Test fun movingToAnotherWindowBeforeAnActionCancelsEvenInTheSameApp() {
        service.tree = tree().inWindow(71)
        CurrentPostAccessibilityService.startCapture()
        service.tree = tree(node("Copy link", action = { true }).inWindow(72)).inWindow(72)
        advance(600)
        assertEquals(CaptureFailureReason.APP_SWITCHED, CurrentPostCapture.lastDiagnostic.value?.reason)
        assertTrue(clicks.isEmpty())
        assertNull(shadowOf(service).nextStartedActivity)
    }

    @Test fun temporarilyMissingWindowAfterCopyCanRecoverWithoutRepeatingCopy() {
        service.tree = tree(node("Copy link", action = { service.tree = null; true }))
        CurrentPostAccessibilityService.startCapture()
        advance(500)
        assertNull(shadowOf(service).nextStartedActivity)
        service.tree = tree()
        advance(300)
        assertEquals(listOf("Copy link"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }

    @Test fun switchingAppsAfterCopyStopsBeforeOpeningTheClipboardReader() {
        service.tree = tree(node("Copy link", action = { service.tree = tree(pkg = "other.app"); true }))
        CurrentPostAccessibilityService.startCapture()
        advance(1000)
        assertEquals(listOf("Copy link"), clicks)
        assertNull(shadowOf(service).nextStartedActivity)
        assertEquals(CaptureFailureReason.APP_SWITCHED, CurrentPostCapture.lastDiagnostic.value?.reason)
    }

    @Test fun interruptionWhileWaitingToHandOffCopyReportsFailure() {
        service.tree = tree(node("Copy link", action = { true }))
        CurrentPostAccessibilityService.startCapture()
        service.onInterrupt()
        advance(1000)
        assertEquals(listOf("Copy link"), clicks)
        assertNull(shadowOf(service).nextStartedActivity)
        assertEquals(CaptureFailureReason.INTERRUPTED, CurrentPostCapture.lastDiagnostic.value?.reason)
    }
    @Test fun repeatedEventsCannotPreventTimeout() {
        service.tree = tree(node("Share", action = { service.tree = tree(); true }))
        CurrentPostAccessibilityService.startCapture()
        repeat(90) { service.onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)); advance(100) }
        assertEquals(listOf("Share"), clicks); assertFalse(CurrentPostCapture.busy.value)
        assertNull(shadowOf(service).nextStartedActivity)
    }
    @Test fun rejectedCopyDoesNotLaunchReader() {
        service.tree = tree(node("Copy link", action = { false }))
        CurrentPostAccessibilityService.startCapture(); advance(1200)
        assertFalse(CurrentPostCapture.busy.value); assertNull(shadowOf(service).nextStartedActivity)
    }
    @Test fun labelledShareActionOnPostContainerUsesItsDeclaredAction() {
        val shareAction = 0x01020001
        val sheet = tree(node("Copy link", action = { service.tree = tree(); true }))
        val post = node("", action = { true }).apply {
            isClickable = false
            addAction(AccessibilityNodeInfo.AccessibilityAction(shareAction, "Share video"))
            shadowOf(this).setOnPerformActionListener { id, _ ->
                assertEquals(shareAction, id); clicks += "Share action"; service.tree = sheet; true
            }
        }
        service.tree = tree(post)
        CurrentPostAccessibilityService.startCapture(); advance(1200)
        assertEquals(listOf("Share action", "Copy link"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }
    @Test fun advertisedClickWorksWithoutClickableFlag() {
        val control = node("Copy link", action = { service.tree = tree(); true }).apply {
            isClickable = false; addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        }
        service.tree = tree(control)
        CurrentPostAccessibilityService.startCapture(); advance(1000)
        assertEquals(listOf("Copy link"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }
    @Test fun delayedShareControlCanAppearBeforeDeadline() {
        service.tree = tree()
        CurrentPostAccessibilityService.startCapture(); advance(500)
        assertTrue(CurrentPostCapture.busy.value)
        val sheet = tree(node("Copy link", action = { service.tree = tree(); true }))
        service.tree = tree(node("Share", action = { service.tree = sheet; true }))
        advance(1400)
        assertEquals(listOf("Share", "Copy link"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }
    @Test fun missingShareStillExpiresWithoutClipboardHandoff() {
        service.tree = tree()
        CurrentPostAccessibilityService.startCapture(); advance(8500)
        assertFalse(CurrentPostCapture.busy.value)
        assertNull(shadowOf(service).nextStartedActivity)
    }
    @Test fun secondTapDoesNotRepeatActionsAndDisconnectClearsCapture() {
        service.tree = tree(node("Share", action = { service.tree = tree(); true }))
        CurrentPostAccessibilityService.startCapture(); CurrentPostAccessibilityService.startCapture()
        assertEquals(listOf("Share"), clicks)
        service.onUnbind(null); advance(9000)
        assertFalse(CurrentPostAccessibilityService.connected.value)
        assertFalse(CurrentPostCapture.busy.value); assertNull(shadowOf(service).nextStartedActivity)
    }

    @Test fun hiddenOffScreenPagerSubtreesDoNotTriggerTruncationOrAmbiguity() {
        val offscreenBefore = node(visible = false).apply {
            repeat(250) { i -> shadowOf(this).addChild(node(if (i == 0) "Share" else "Offscreen $i", visible = false, action = { true })) }
        }
        val offscreenAfter = node(visible = false).apply {
            repeat(250) { i -> shadowOf(this).addChild(node("Next $i", visible = false)) }
        }
        val sheet = tree(node("Copy link", action = { service.tree = tree(); true }))
        service.tree = tree(offscreenBefore, node("Share video", action = { service.tree = sheet; true }), offscreenAfter)
        CurrentPostAccessibilityService.startCapture(); advance(1200)
        assertEquals(listOf("Share video", "Copy link"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
        assertNull(CurrentPostCapture.lastDiagnostic.value)
    }

    @Test fun containerLabelledActionWithMatchingChildLabelDoesNotCauseFalseAmbiguity() {
        val shareAction = 0x01020001
        val sheet = tree(node("Copy link", action = { service.tree = tree(); true }))
        val childShare = node("Share video", action = { true })
        val post = node("", action = { true }).apply {
            isClickable = false
            addAction(AccessibilityNodeInfo.AccessibilityAction(shareAction, "Share video"))
            shadowOf(this).addChild(childShare)
            shadowOf(this).setOnPerformActionListener { id, _ ->
                assertEquals(shareAction, id); clicks += "Container Share"; service.tree = sheet; true
            }
        }
        service.tree = tree(post)
        CurrentPostAccessibilityService.startCapture(); advance(1200)
        assertEquals(listOf("Container Share", "Copy link"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }

    @Test fun systemShareSheetCopyHandoffWorksOnlyAfterOpeningShare() {
        val intentResolver = "com.google.android.intentresolver"
        installResolver(intentResolver, ApplicationInfo.FLAG_SYSTEM)
        // Direct capture starting on the system sharesheet is never allowed.
        service.tree = tree(node("Copy", pkg = intentResolver, action = { true }), pkg = intentResolver)
        CurrentPostAccessibilityService.startCapture(); advance(500)
        assertTrue(clicks.isEmpty())
        assertEquals(CaptureFailureReason.UNSUPPORTED_APP, CurrentPostCapture.lastDiagnostic.value?.reason)

        // After opening Share from TikTok, system sharesheet's "Copy" completes the handoff safely.
        val systemSheet = tree(node("Copy", pkg = intentResolver, action = { service.tree = tree(pkg = intentResolver); true }), pkg = intentResolver)
        service.tree = tree(node("Share video", action = { service.tree = systemSheet; true }))
        CurrentPostAccessibilityService.startCapture(); advance(1400)
        assertEquals(listOf("Share video", "Copy"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }

    @Test fun resolverPackageWithoutSystemFlagIsRejectedAfterShare() {
        val intentResolver = "com.android.intentresolver"
        installResolver(intentResolver, 0)
        val sheet = tree(node("Copy", pkg = intentResolver, action = { true }), pkg = intentResolver)
        service.tree = tree(node("Share video", action = { service.tree = sheet; true }))
        CurrentPostAccessibilityService.startCapture(); advance(1000)
        assertEquals(listOf("Share video"), clicks)
        assertNull(shadowOf(service).nextStartedActivity)
        assertEquals(CaptureFailureReason.APP_SWITCHED, CurrentPostCapture.lastDiagnostic.value?.reason)
    }

    private fun installResolver(pkg: String, appFlags: Int) {
        shadowOf(service.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply { packageName = pkg; flags = appFlags }
        })
    }

    private val chrome = "com.android.chrome"
    private val youtube = "com.google.android.youtube"
    private val page = "https://www.youtube.com/watch?v=abcdefghijk"
    private val prefs get() = service.getSharedPreferences(FloatingSaveService.PREFS, Context.MODE_PRIVATE)

    private fun address(url: String = page, pkg: String = chrome, id: String = "$pkg:id/url_bar") =
        node(url, pkg = pkg).apply { viewIdResourceName = id }

    @Test fun legacyConsentNeverReadsBrowserBarsOrActsOutsideTikTok() {
        prefs.edit().remove(CurrentPostRules.EXPANDED_CONSENT).commit()
        for (pkg in CurrentPostRules.packages.filter { CurrentPostRules.profileFor(it)?.name != "TikTok" }) {
            service.tree = tree(address(pkg = pkg), node("Share", pkg, action = { true }), pkg = pkg)
            CurrentPostAccessibilityService.startCapture()
            assertEquals(pkg, CaptureFailureReason.CONSENT_REQUIRED, CurrentPostCapture.lastDiagnostic.value?.reason)
            assertFalse(CurrentPostCapture.busy.value)
        }
        assertEquals(0, service.lookups)
        assertTrue(clicks.isEmpty())
        assertNull(shadowOf(service).nextStartedActivity)
        assertShareThenCopy { sheet -> tree(node(action = { service.tree = sheet; true }).apply { contentDescription = "Share" }) }
    }

    @Test fun legacyConsentLeavesSystemSheetSelectionToTheUser() {
        prefs.edit().remove(CurrentPostRules.EXPANDED_CONSENT).commit()
        val resolver = "com.android.intentresolver"
        installResolver(resolver, ApplicationInfo.FLAG_SYSTEM)
        val sheet = tree(node("Copy", resolver, action = { true }), pkg = resolver)
        service.tree = tree(node("Share", action = { service.tree = sheet; true }))
        CurrentPostAccessibilityService.startCapture()
        advance(900)
        assertEquals(listOf("Share"), clicks)
        assertTrue(FloatingFeedback.latest.value.text.contains("choose SnapTok"))
        assertNull(shadowOf(service).nextStartedActivity)
    }

    @Test fun expandedConsentCanBeWithdrawnBetweenShareAndCopyOrBeforeHandoff() {
        val copy = tree(node("Copy link", youtube, action = { true }), pkg = youtube)
        service.tree = tree(node("Share short", youtube, action = { service.tree = copy; true }), pkg = youtube)
        CurrentPostAccessibilityService.startCapture()
        prefs.edit().remove(CurrentPostRules.EXPANDED_CONSENT).commit()
        advance(800)
        assertEquals(listOf("Share short"), clicks)
        assertFalse(CurrentPostCapture.busy.value)
        prefs.edit().putBoolean(CurrentPostRules.EXPANDED_CONSENT, true).commit()
        CurrentPostAccessibilityService.startCapture()
        assertEquals(listOf("Share short", "Copy link"), clicks)
        prefs.edit().putBoolean(CurrentPostRules.MODE, false).commit()
        advance(800)
        assertFalse(CurrentPostCapture.busy.value)
        assertNull(shadowOf(service).nextStartedActivity)
    }

    @Test fun addressBarMustBeExactUniqueVisibleAndStable() {
        val lookalike = address(id = "other.package:id/url_bar")
        val search = address(id = "$chrome:id/search_box_text")
        val mismatches = listOf(
            tree(lookalike, search, node(page, chrome), pkg = chrome),
            tree(address().apply { isPassword = true }, pkg = chrome),
            tree(address().apply { isFocused = true }, pkg = chrome),
            tree(address().apply { isEnabled = false }, pkg = chrome),
            tree(address().apply { isShowingHintText = true }, pkg = chrome),
            tree(address(pkg = youtube, id = "$chrome:id/url_bar"), pkg = chrome),
            tree(address(), address("https://vimeo.com/76979871"), pkg = chrome),
            tree(address(), address("unfinished"), pkg = chrome),
        )
        for (bad in mismatches) {
            service.tree = bad
            CurrentPostAccessibilityService.startCapture()
            assertFalse(CurrentPostCapture.busy.value)
            assertNull(shadowOf(service).nextStartedActivity)
        }
        service.tree = tree(pkg = chrome)
        service.browserViewIdMatches = listOf(lookalike)
        CurrentPostAccessibilityService.startCapture()
        assertNull(shadowOf(service).nextStartedActivity)
        assertEquals(CaptureFailureReason.NO_BROWSER_URL, CurrentPostCapture.lastDiagnostic.value?.reason)
        service.browserViewIdMatches = null
        val browser = "org.mozilla.firefox"
        service.tree = tree(address(pkg = browser, id = "$browser:id/mozac_browser_toolbar_url_view"),
            address("https://vimeo.com/76979871", browser, "$browser:id/toolbar_url"), pkg = browser)
        CurrentPostAccessibilityService.startCapture()
        assertNull(shadowOf(service).nextStartedActivity)
        assertTrue(clicks.isEmpty())
    }

    @Test fun browserCannotHandOffAfterAppSwitchNavigationOrOptOut() {
        for (replacement in listOf(tree(pkg = youtube), tree(address("https://vimeo.com/76979871"), pkg = chrome))) {
            service.tree = tree(address(), pkg = chrome)
            service.onLookup = { service.tree = replacement }
            CurrentPostAccessibilityService.startCapture()
            assertNull(shadowOf(service).nextStartedActivity)
            assertEquals(CaptureFailureReason.APP_SWITCHED, CurrentPostCapture.lastDiagnostic.value?.reason)
        }
        service.tree = tree(address(), pkg = chrome)
        service.onLookup = { prefs.edit().remove(CurrentPostRules.EXPANDED_CONSENT).commit() }
        CurrentPostAccessibilityService.startCapture()
        assertEquals(CaptureFailureReason.CONSENT_REQUIRED, CurrentPostCapture.lastDiagnostic.value?.reason)
        assertNull(shadowOf(service).nextStartedActivity)
        assertFalse(CurrentPostCapture.busy.value)
    }

    @Test fun frameworkCopyNeedsTheExactAndroidChooserIdInThisTap() {
        installResolver("android", ApplicationInfo.FLAG_SYSTEM)
        fun trySheet(id: String) {
            val sheet = tree(node("Copy", "android", action = { true }).apply { viewIdResourceName = id }, pkg = "android")
            service.tree = tree(node("Share", action = { service.tree = sheet; true }))
            CurrentPostAccessibilityService.startCapture()
            advance(900)
        }
        trySheet("android:id/copy")
        assertEquals(listOf("Share"), clicks)
        assertNull(shadowOf(service).nextStartedActivity)
        trySheet("android:id/chooser_copy_button")
        assertEquals(listOf("Share", "Share", "Copy"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }

    @Test fun aCompletedSlowBrowserIdLookupCanStillResolveOneUrl() {
        service.tree = tree(address(), pkg = chrome)
        service.browserLookupDelayMs = 100

        CurrentPostAccessibilityService.startCapture()

        val token = shadowOf(service).nextStartedActivity?.getStringExtra(CurrentPostCapture.EXTRA_TOKEN)
        val ticket = CurrentPostCapture.tickets.take(token, android.os.SystemClock.elapsedRealtime())
        assertEquals(FloatingFeedback.latest.value.text, page, ticket?.directUrl)
        assertEquals(2, service.lookups)
    }

    @Test fun duckDuckGoOmnibarCapturesDirectlyWhileFocusedOrHiddenBarsFailSafely() {
        val ddg = "com.duckduckgo.mobile.android"
        val omnibar = node("https://www.youtube.com/watch?v=dQw4w9WgXcQ", pkg = ddg).apply {
            viewIdResourceName = "$ddg:id/omnibarTextInput"
            isFocused = false
        }
        service.tree = tree(omnibar, pkg = ddg)
        CurrentPostAccessibilityService.startCapture(); advance(200)
        val started = shadowOf(service).nextStartedActivity
        assertEquals(SaveClipboardActivity::class.java.name, started?.component?.className)
        val ticket = CurrentPostCapture.tickets.take(
            started?.getStringExtra(CurrentPostCapture.EXTRA_TOKEN),
            android.os.SystemClock.elapsedRealtime(),
        )
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", ticket?.directUrl)
        CurrentPostAccessibilityService.finishCapture(requireNotNull(ticket).token)

        // Focused omnibar (user typing) must be ignored.
        val focusedBar = node("https://www.youtube.com/watch?v=dQw4w9WgXcQ", pkg = ddg).apply {
            viewIdResourceName = "$ddg:id/omnibarTextInput"
            isFocused = true
        }
        service.tree = tree(focusedBar, pkg = ddg)
        CurrentPostAccessibilityService.startCapture(); advance(200)
        assertNull(shadowOf(service).nextStartedActivity)
        assertEquals(CaptureFailureReason.NO_BROWSER_URL, CurrentPostCapture.lastDiagnostic.value?.reason)

        // Hidden Chrome address bar records ADDRESS_BAR_HIDDEN diagnostic guidance.
        val chrome = "com.android.chrome"
        val hiddenBar = node("https://www.youtube.com/watch?v=dQw4w9WgXcQ", pkg = chrome, visible = false).apply {
            viewIdResourceName = "$chrome:id/url_bar"
        }
        service.tree = tree(hiddenBar, pkg = chrome)
        CurrentPostAccessibilityService.startCapture(); advance(200)
        assertNull(shadowOf(service).nextStartedActivity)
        assertEquals(CaptureFailureReason.ADDRESS_BAR_HIDDEN, CurrentPostCapture.lastDiagnostic.value?.reason)
    }

    @Test fun spanishLocaleOneTapCapturesShareAndCopy() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("es"))
        try {
            val sheet = tree(node("Copiar enlace", action = { service.tree = tree(); true }))
            service.tree = tree(node("", action = { service.tree = sheet; true }).apply { contentDescription = "Compartir video 25 mil" })
            CurrentPostAccessibilityService.startCapture(); advance(1200)
            assertEquals(2, clicks.size)
            assertNotNull(shadowOf(service).nextStartedActivity)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test fun idleInterruptDoesNotRecordFailureDiagnostic() {
        CurrentPostCapture.clearDiagnostic()
        service.onInterrupt()
        assertNull(CurrentPostCapture.lastDiagnostic.value)
        assertFalse(CurrentPostCapture.busy.value)
    }

    @Suppress("DEPRECATION")
    @Test fun clickableRowWithTwoMatchingChildrenDeduplicatesAndClicksOnce() {
        val row = node("Copy link row", action = { service.tree = tree(); true }).apply {
            text = ""
            setBoundsInScreen(android.graphics.Rect(0, 100, 400, 160))
        }
        val label = node("Copy link")
        val icon = node("").apply { contentDescription = "Copy link" }
        shadowOf(row).addChild(label)
        shadowOf(row).addChild(icon)
        service.tree = tree(row)
        CurrentPostAccessibilityService.startCapture(); advance(1000)
        assertEquals(listOf("Copy link row"), clicks)
        assertNotNull(shadowOf(service).nextStartedActivity)
    }
}
