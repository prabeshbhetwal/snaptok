package app.snaptok.overlay

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.snaptok.R
import app.snaptok.SnapTokApplication
import app.snaptok.data.JobStatus
import app.snaptok.data.SaveOutcome
import app.snaptok.ui.MainActivity
import app.snaptok.ui.SnapTokMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Optional, user-started Titanium floating shutter with ColorOS 17 spring edge-docking & 1-tap capture. */
class FloatingSaveService : Service() {
    private lateinit var manager: WindowManager
    private lateinit var display: Display
    private lateinit var overlayContext: Context
    private lateinit var prefs: SharedPreferences
    private var button: FloatingButton? = null
    private var dismissTarget: TextView? = null
    private var dismissTargetParams: WindowManager.LayoutParams? = null
    private var activeTracker: VelocityTracker? = null
    private var imeInsetBottomPx = 0
    private var activeFeedbackText: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var feedbackClear: Job? = null
    private var dockCallback: Choreographer.FrameCallback? = null

    private fun reduceMotion(): Boolean {
        val appPref = (application as? SnapTokApplication)?.container?.preferences?.snapshot()?.reduceMotion ?: false
        val systemScale = runCatching {
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        return appPref || systemScale == 0f
    }

    private val fade = Runnable {
        if (prefs.getBoolean("fade", true)) {
            button?.animate()
                ?.alpha(idleOpacity(prefs.getFloat("opacity", .75f)))
                ?.setDuration(if (reduceMotion()) 0 else 280)
                ?.start()
        }
    }

    private fun resetFade() {
        handler.removeCallbacks(fade)
        handler.postDelayed(fade, 4000)
    }

    private lateinit var position: WindowManager.LayoutParams
    private var registered = false
    private var lastTap = -TAP_INTERVAL_MS

    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        // Dock actions update their own position. Restoring it here would snap before the spring starts.
        if (key == "right" || key == "y") return@OnSharedPreferenceChangeListener
        button?.let {
            it.alpha = opacity(prefs.getFloat("opacity", .75f))
            rebuildContentDescription()
            val size = (buttonSize(prefs.getInt("size", 56)) * resources.displayMetrics.density).toInt()
            position.width = size
            position.height = size
            val padding = (size * 0.26f).roundToInt()
            it.setPadding(padding, padding, padding, padding)
            restorePosition()
            updatePosition()
        }
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { updateVisibility() }
    }

    private val repositionAfterConfiguration = Runnable {
        if (button != null) {
            cancelSpringDock()
            restorePosition()
            updatePosition()
        }
    }

    private val overlayConfiguration = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) = scheduleReposition()
        override fun onLowMemory() = Unit
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        FloatingPlaylistReads.start()
        display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val displayContext = createDisplayContext(display)
        overlayContext = if (Build.VERSION.SDK_INT >= 30) {
            displayContext.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else displayContext
        manager = overlayContext.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= 31) overlayContext.registerComponentCallbacks(overlayConfiguration)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(changed)
        scope.launch {
            var previous: Map<String, String>? = null
            val since = System.currentTimeMillis() - 600_000L
            val container = (application as SnapTokApplication).container
            val live = container.engine.transfers.map { rows -> rows.mapValues { it.value.percent } }.distinctUntilChanged()
            container.dao.observeFloatingSummary(since).combine(live) { jobs, progress ->
                jobs.map { row -> progress[row.id]?.let { row.copy(progress = it) } ?: row }
            }.collect { jobs ->
                val activeJobs = jobs.filter { it.status in listOf(JobStatus.QUEUED, JobStatus.DOWNLOADING, JobStatus.RETRYING, JobStatus.SAVING) }
                val current = activeJobs.firstOrNull { it.status == JobStatus.DOWNLOADING && it.progress > 0 }
                button?.apply {
                    count = activeJobs.size
                    progress = current?.progress ?: -1
                    rebuildContentDescription()
                    invalidate()
                }
                jobs.firstOrNull { previous?.get(it.id) != null && previous?.get(it.id) != it.status && it.status in listOf(JobStatus.SAVED, JobStatus.FAILED) }?.let {
                    FloatingFeedback.latest.value = if (it.status == JobStatus.SAVED) SaveFeedback("Saved", SaveOutcome.SAVED)
                    else SaveFeedback("Needs attention", SaveOutcome.FAILED)
                }
                previous = jobs.associate { it.id to it.status }
            }
        }
        scope.launch {
            FloatingFeedback.latest.collect { feedback ->
                if (System.currentTimeMillis() - feedback.time < 5000 && feedback.text.isNotBlank()) {
                    activeFeedbackText = feedback.text
                    button?.apply {
                        message = feedback.outcome.badge()
                        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                        rebuildContentDescription()
                        alpha = 1f
                        invalidate()
                        if (!reduceMotion() && message == "✓") {
                            animate().scaleX(1.06f).scaleY(1.06f).setDuration(110).withEndAction {
                                animate().scaleX(1f).scaleY(1f).setDuration(180).start()
                            }.start()
                        }
                    }
                    feedbackClear?.cancel()
                    feedbackClear = scope.launch {
                        delay(2500)
                        activeFeedbackText = null
                        button?.apply {
                            message = ""
                            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
                            rebuildContentDescription()
                            alpha = opacity(prefs.getFloat("opacity", .75f))
                            invalidate()
                        }
                        resetFade()
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == HIDE || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val notifications = getSystemService(NotificationManager::class.java)
            notifications.cancel(80102)
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Floating Save button", NotificationManager.IMPORTANCE_LOW))
            val hide = PendingIntent.getService(this, 0, Intent(this, FloatingSaveService::class.java).setAction(HIDE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val open = PendingIntent.getActivity(this, 801, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle("Floating Save is on")
                .setContentText("Tap the Floating Save button to save in 1 tap.")
                .setContentIntent(open)
                .addAction(0, "Hide button", hide)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            ServiceCompat.startForeground(
                this,
                80101,
                notification,
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
            if (button == null) attach()
            mutableActive.value = true
        } catch (_: Exception) {
            Toast.makeText(this, "Could not show the floating button. Check Appear on top permission in Settings.", Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @android.annotation.SuppressLint("RtlHardcoded")
    private fun attach() {
        val density = resources.displayMetrics.density
        val size = (buttonSize(prefs.getInt("size", 56)) * density).toInt()
        position = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            useOverlayInsets()
        }
        restorePosition()
        var longPressed = false
        val view = FloatingButton(overlayContext) {
            // Android 11 has WindowContext bounds and delivers window configuration through the attached view.
            if (Build.VERSION.SDK_INT == 30) scheduleReposition()
        }.apply {
            contentDescription = actionLabel()
            setImageResource(R.drawable.ic_download)
            // Dual-contrast Titanium shutter: obsidian core + crisp alabaster halo (18.37:1 on white, 16.74:1 halo on black).
            imageTintList = ColorStateList.valueOf(FloatingButton.PILL_ICON)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(FloatingButton.PILL_FILL)
                setStroke((2f * density).roundToInt(), FloatingButton.PILL_HALO)
            }
            elevation = 8f * density
            val inset = (size * 0.26f).roundToInt()
            setPadding(inset, inset, inset, inset)
            alpha = opacity(prefs.getFloat("opacity", .75f))
            setOnClickListener { handleTap() }
            setOnLongClickListener {
                longPressed = true
                if (prefs.getBoolean("holdMenu", false)) {
                    openQuickActions()
                } else {
                    stopSelf()
                }
                true
            }
            // Protect docked shutter against Android's edge-swipe Back gesture zone.
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.width > 0 && v.height > 0) {
                    ViewCompat.setSystemGestureExclusionRects(v, listOf(Rect(0, 0, v.width, v.height)))
                }
            }
            // React dynamically when the soft keyboard (IME) opens or closes so the button never covers keys.
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
                val nextIme = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                if (nextIme != imeInsetBottomPx) {
                    imeInsetBottomPx = nextIme
                    cancelSpringDock()
                    if (activeTracker == null) restorePosition() else clampPosition()
                    updatePosition()
                }
                insets
            }
            ViewCompatActions.addOverlayActions(
                view = this,
                hide = { stopSelf() },
                openMenu = { openQuickActions() },
                switchSide = { switchDockedEdge() },
            )
        }
        var startX = 0f
        var startY = 0f
        var windowX = 0
        var windowY = 0
        var dragged = false
        var hoveringDismiss = false
        var multiplePointers = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSpringDock()
                    activeTracker?.recycle()
                    activeTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    startX = event.rawX
                    startY = event.rawY
                    windowX = position.x
                    windowY = position.y
                    dragged = false
                    hoveringDismiss = false
                    multiplePointers = false
                    longPressed = false
                    handler.removeCallbacks(fade)
                    view.animate().cancel()
                    view.alpha = 1f
                    if (!reduceMotion()) {
                        view.animate()
                            .scaleX(SnapTokMotion.TOUCH_SQUASH_SHUTTER)
                            .scaleY(SnapTokMotion.TOUCH_SQUASH_SHUTTER)
                            .setDuration(SnapTokMotion.MICRO_MS.toLong())
                            .start()
                    }
                    false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    multiplePointers = true
                    view.cancelLongPress()
                    view.isPressed = false
                    hideDismissTarget()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (multiplePointers || longPressed) return@setOnTouchListener true
                    activeTracker?.addMovement(event)
                    if (!dragged && (abs(event.rawX - startX) > slop || abs(event.rawY - startY) > slop)) {
                        dragged = true
                        view.cancelLongPress()
                        showDismissTarget()
                    }
                    if (dragged) {
                        val rawX = windowX + (event.rawX - startX)
                        val rawY = windowY + (event.rawY - startY)
                        val safe = safeBounds()
                        val maxX = (safe.right - position.width).coerceAtLeast(safe.left)
                        val maxY = (safe.bottom - position.height).coerceAtLeast(safe.top)
                        position.x = when {
                            rawX < safe.left -> (safe.left - SnapTokMotion.rubberBand(safe.left - rawX)).roundToInt()
                            rawX > maxX -> (maxX + SnapTokMotion.rubberBand(rawX - maxX)).roundToInt()
                            else -> rawX.roundToInt()
                        }
                        position.y = when {
                            rawY < safe.top -> (safe.top - SnapTokMotion.rubberBand(safe.top - rawY)).roundToInt()
                            rawY > maxY -> (maxY + SnapTokMotion.rubberBand(rawY - maxY)).roundToInt()
                            else -> rawY.roundToInt()
                        }
                        updatePosition()
                        val over = isOverDismissTarget(position.x + position.width / 2f, position.y + position.height / 2f)
                        if (over != hoveringDismiss) {
                            hoveringDismiss = over
                            updateDismissTargetHighlight(over)
                            if (over && prefs.getBoolean("haptic", true)) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        }
                    }
                    dragged
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // Always remove pending CheckForLongPress because consuming ACTION_UP bypasses View.onTouchEvent.
                    view.cancelLongPress()
                    if (!reduceMotion()) {
                        view.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                    }
                    view.alpha = opacity(prefs.getFloat("opacity", .75f))
                    var vx = 0f
                    var vy = 0f
                    activeTracker?.let {
                        it.addMovement(event)
                        it.computeCurrentVelocity(1000)
                        vx = it.xVelocity
                        vy = it.yVelocity
                        it.recycle()
                    }
                    activeTracker = null
                    val released = event.actionMasked == MotionEvent.ACTION_UP && !multiplePointers
                    val dropToDismiss = released && dragged && hoveringDismiss
                    hideDismissTarget()
                    if (dropToDismiss) {
                        if (prefs.getBoolean("haptic", true)) {
                            view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
                        }
                        view.isPressed = false
                        stopSelf()
                        return@setOnTouchListener true
                    }
                    if (dragged && !released) {
                        restorePosition()
                        updatePosition()
                    } else if (dragged) {
                        val safe = safeBounds()
                        val maxX = (safe.right - position.width).coerceAtLeast(safe.left)
                        val maxY = (safe.bottom - position.height).coerceAtLeast(safe.top)
                        val midX = (safe.left + maxX) / 2f
                        val projectedX = position.x + vx * 0.12f
                        val targetX = if (projectedX < midX) safe.left else maxX
                        val targetY = (position.y + vy * 0.06f).roundToInt().coerceIn(safe.top, maxY)
                        val spanY = (maxY - safe.top).coerceAtLeast(1)
                        prefs.edit {
                            putBoolean("right", targetX >= midX)
                            putFloat("y", ((targetY - safe.top).toFloat() / spanY).coerceIn(0f, 1f))
                        }
                        if (reduceMotion()) {
                            position.x = targetX
                            position.y = targetY
                            updatePosition()
                        } else {
                            springDockTo(targetX.toFloat(), targetY.toFloat(), vx * 0.45f, vy * 0.35f)
                        }
                        view.isPressed = false
                    }
                    if (released && !dragged && !longPressed) view.performClick()
                    view.isPressed = false
                    resetFade()
                    true
                }
                else -> false
            }
        }
        button = view
        manager.addView(view, position)
        ContextCompat.registerReceiver(
            this,
            screen,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registered = true
        updateVisibility()
        resetFade()
    }

    /** Velocity-adaptive damped harmonic spring (ColorOS 17: F = -kx - cv, zeta = 0.72 flick / 0.94 drag). */
    private fun springDockTo(targetX: Float, targetY: Float, initVx: Float, initVy: Float) {
        cancelSpringDock()
        val flickSpeed = hypot(initVx.toDouble(), initVy.toDouble()).toFloat()
        val stiffness = 360f
        val zeta = if (flickSpeed > 600f) 0.72f else 0.94f
        val damping = 2f * zeta * sqrt(stiffness)
        var x = position.x.toFloat()
        var y = position.y.toFloat()
        var vx = initVx
        var vy = initVy
        var lastNs = 0L

        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (button == null) return
                val dt = if (lastNs == 0L) 1f / 60f else ((frameTimeNanos - lastNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
                lastNs = frameTimeNanos
                val ax = -stiffness * (x - targetX) - damping * vx
                val ay = -stiffness * (y - targetY) - damping * vy
                vx += ax * dt
                vy += ay * dt
                x += vx * dt
                y += vy * dt
                val safe = safeBounds()
                val maxX = (safe.right - position.width).coerceAtLeast(safe.left)
                val maxY = (safe.bottom - position.height).coerceAtLeast(safe.top)
                position.x = x.roundToInt().coerceIn(safe.left, maxX)
                position.y = y.roundToInt().coerceIn(safe.top, maxY)
                updatePosition()
                if (abs(x - targetX) < 1f && abs(y - targetY) < 1f && hypot(vx.toDouble(), vy.toDouble()) < 12.0) {
                    position.x = targetX.roundToInt().coerceIn(safe.left, maxX)
                    position.y = targetY.roundToInt().coerceIn(safe.top, maxY)
                    updatePosition()
                    dockCallback = null
                } else {
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }
        dockCallback = frame
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun cancelSpringDock() {
        dockCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        dockCallback = null
    }

    private fun handleTap() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTap < TAP_INTERVAL_MS || getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        lastTap = now
        if (prefs.getBoolean("haptic", true)) {
            button?.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
        }
        if (prefs.getBoolean(CurrentPostRules.MODE, false)) {
            if (!CurrentPostAccessibilityService.startCapture()) {
                val message = "Enable SnapTok — Save current post in Android Accessibility settings, or select Save copied link."
                FloatingFeedback.latest.value = SaveFeedback(message, SaveOutcome.NEEDS_ACTION)
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
            return
        }
        try {
            startActivity(
                Intent(this, SaveClipboardActivity::class.java)
                    .putExtra(SaveClipboardActivity.EXTRA_FLOATING_SESSION, FloatingPlaylistReads.session)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
        } catch (_: Exception) {
            Toast.makeText(this, "Open SnapTok to save the copied link.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun actionLabel() = if (prefs.getBoolean(CurrentPostRules.MODE, false)) "Save current post" else "Save copied video link"

    private fun rebuildContentDescription() {
        val view = button ?: return
        view.contentDescription = actionLabel()
        val state = buildList {
            if (view.count > 0) {
                add(if (view.count == 1) "1 active download" else "${view.count} active downloads")
                if (view.progress > 0) add("${view.progress}% on current download")
            }
            activeFeedbackText?.takeIf { it.isNotBlank() }?.let(::add)
        }
        ViewCompat.setStateDescription(view, state.takeIf { it.isNotEmpty() }?.joinToString(", "))
    }

    private fun openQuickActions() {
        runCatching {
            startActivity(Intent(this, FloatingControlActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun switchDockedEdge() {
        cancelSpringDock()
        val nextRight = !prefs.getBoolean("right", true)
        prefs.edit { putBoolean("right", nextRight) }
        restorePosition()
        updatePosition()
    }

    @android.annotation.SuppressLint("RtlHardcoded")
    private fun showDismissTarget() {
        if (dismissTarget != null) return
        val density = resources.displayMetrics.density
        val safe = safeBounds()
        val label = TextView(overlayContext).apply {
            setText(R.string.hide_floating_save)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            val hPad = (18 * density).roundToInt()
            val vPad = (10 * density).roundToInt()
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f * density
                setColor(Color.argb(232, 20, 20, 24))
                setStroke((1.5f * density).roundToInt(), Color.argb(210, 248, 113, 113))
            }
            elevation = 6f * density
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        label.measure(unspecified, unspecified)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            useOverlayInsets()
            x = safe.left + ((safe.width() - label.measuredWidth) / 2).coerceAtLeast(0)
            y = (safe.bottom - maxOf((56 * density).roundToInt(), label.measuredHeight)).coerceAtLeast(safe.top)
        }
        if (runCatching { manager.addView(label, params) }.isSuccess) {
            dismissTarget = label
            dismissTargetParams = params
        }
    }

    private fun updateDismissTargetHighlight(active: Boolean) {
        val target = dismissTarget ?: return
        val density = resources.displayMetrics.density
        (target.background as? GradientDrawable)?.apply {
            setColor(if (active) Color.rgb(185, 28, 28) else Color.argb(232, 20, 20, 24))
            setStroke((1.5f * density).roundToInt(), if (active) Color.WHITE else Color.argb(210, 248, 113, 113))
        }
        if (!reduceMotion()) {
            target.animate().scaleX(if (active) 1.08f else 1f).scaleY(if (active) 1.08f else 1f).setDuration(100).start()
        }
    }

    private fun isOverDismissTarget(centerX: Float, centerY: Float): Boolean {
        val params = dismissTargetParams ?: return false
        val target = dismissTarget ?: return false
        val density = resources.displayMetrics.density
        val targetCenterX = params.x + target.measuredWidth / 2f
        val targetCenterY = params.y + target.measuredHeight / 2f
        return hypot((centerX - targetCenterX).toDouble(), (centerY - targetCenterY).toDouble()) <= 68f * density
    }

    private fun hideDismissTarget() {
        dismissTarget?.let { runCatching { manager.removeView(it) } }
        dismissTarget = null
        dismissTargetParams = null
    }

    private fun WindowManager.LayoutParams.useOverlayInsets() {
        if (Build.VERSION.SDK_INT >= 30) {
            // Keep LayoutParams coordinates in the full window frame. safeBounds applies the insets once.
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    @Suppress("DEPRECATION")
    @android.annotation.SuppressLint("DiscouragedApi")
    private fun safeBounds(): Rect {
        val density = resources.displayMetrics.density
        val edgeMargin = (8 * density).roundToInt()
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = manager.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            val liveIme = maxOf(imeInsetBottomPx, metrics.windowInsets.getInsets(WindowInsets.Type.ime()).bottom)
            return insetOverlayBounds(bounds.width(), bounds.height(), insets.left, insets.top, insets.right,
                maxOf(insets.bottom, liveIme), edgeMargin)
        }
        val size = Point().also { display.getSize(it) }
        val insets = button?.let(ViewCompat::getRootWindowInsets)?.getInsetsIgnoringVisibility(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val statusBar = insets?.top ?: (28 * density).roundToInt()
        val navBar = maxOf(imeInsetBottomPx, insets?.bottom ?: (56 * density).roundToInt())
        return insetOverlayBounds(size.x, size.y, insets?.left ?: 0, statusBar, insets?.right ?: 0, navBar, edgeMargin)
    }

    private fun clampPosition() {
        val safe = safeBounds()
        val maxX = (safe.right - position.width).coerceAtLeast(safe.left)
        val maxY = (safe.bottom - position.height).coerceAtLeast(safe.top)
        position.x = position.x.coerceIn(safe.left, maxX)
        position.y = position.y.coerceIn(safe.top, maxY)
    }

    private fun restorePosition() {
        val safe = safeBounds()
        val maxX = (safe.right - position.width).coerceAtLeast(safe.left)
        val maxY = (safe.bottom - position.height).coerceAtLeast(safe.top)
        position.x = if (prefs.getBoolean("right", true)) maxX else safe.left
        val savedY = prefs.getFloat("y", .5f).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: .5f
        position.y = safe.top + (savedY * (maxY - safe.top)).roundToInt()
    }

    private fun updatePosition() {
        button?.let { if (runCatching { manager.updateViewLayout(it, position) }.isFailure) stopSelf() }
    }

    private fun updateVisibility() {
        val visible = getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        button?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Build.VERSION.SDK_INT < 30) scheduleReposition()
    }

    private fun scheduleReposition() {
        if (!handler.hasCallbacks(repositionAfterConfiguration)) handler.post(repositionAfterConfiguration)
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 31) overlayContext.unregisterComponentCallbacks(overlayConfiguration)
        cancelSpringDock()
        hideDismissTarget()
        activeTracker?.recycle()
        activeTracker = null
        if (CurrentPostCapture.busy.value) CurrentPostAccessibilityService.stopCapture()
        FloatingPlaylistReads.end()
        val wasAttached = button?.isAttachedToWindow == true
        button?.let { runCatching { manager.removeView(it) } }
        button = null
        if (registered) unregisterReceiver(screen)
        prefs.unregisterOnSharedPreferenceChangeListener(changed)
        mutableActive.value = false
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (wasAttached && prefs.getBoolean("restoreNotice", true)) runCatching {
            val intent = Intent(this, FloatingControlActivity::class.java)
                .setAction(FloatingControlActivity.ACTION_RESTORE_FLOATING)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            val restore = PendingIntent.getActivity(this, 802, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            getSystemService(NotificationManager::class.java).notify(
                80102,
                NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_download)
                    .setContentTitle("Floating Save is hidden")
                    .setContentText("Tap to restore the button.")
                    .setContentIntent(restore)
                    .setAutoCancel(true)
                    .addAction(0, "Restore", restore)
                    .build(),
            )
        }
        super.onDestroy()
    }

    companion object {
        const val PREFS = "floating-save"
        const val HIDE = "app.snaptok.HIDE_FLOATING_SAVE"
        private const val CHANNEL = "floating-save"
        private const val TAP_INTERVAL_MS = 800L
        private val mutableActive = MutableStateFlow(false)
        val active = mutableActive.asStateFlow()
        fun buttonSize(value: Int) = value.coerceIn(48, 80)
        fun opacity(value: Float) = if (value.isFinite()) value.coerceIn(.25f, 1f) else .45f
        fun idleOpacity(value: Float) = maxOf(0.45f, opacity(value) * 0.65f)
    }
}

internal fun insetOverlayBounds(width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int, margin: Int): Rect {
    val safeLeft = (left + margin).coerceAtMost(width)
    val safeTop = (top + margin).coerceAtMost(height)
    return Rect(safeLeft, safeTop, (width - right - margin).coerceAtLeast(safeLeft),
        (height - bottom - margin).coerceAtLeast(safeTop))
}

private object ViewCompatActions {
    fun addOverlayActions(
        view: View,
        hide: () -> Unit,
        openMenu: () -> Unit,
        switchSide: () -> Unit,
    ) {
        ViewCompat.addAccessibilityAction(view, "Hide floating Save button") { _, _ -> hide(); true }
        ViewCompat.addAccessibilityAction(view, "Open quick actions") { _, _ -> openMenu(); true }
        ViewCompat.addAccessibilityAction(view, "Move to opposite edge") { _, _ -> switchSide(); true }
    }
}
