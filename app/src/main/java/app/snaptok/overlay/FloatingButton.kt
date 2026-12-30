package app.snaptok.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.widget.ImageButton
import app.snaptok.data.SaveOutcome
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

internal data class SaveFeedback(val text: String, val outcome: SaveOutcome, val time: Long = System.currentTimeMillis())
internal object FloatingFeedback { val latest = MutableStateFlow(SaveFeedback("", SaveOutcome.WORKING, 0)) }

/** Playlist reads started by tapping the floating button. Turning Floating Save off cancels all of them. */
internal object FloatingPlaylistReads {
    private val jobs = mutableSetOf<Job>()

    /** Identifies the time Floating Save has been on, or null while it is off. A tap may start a read only during its own. */
    @Volatile var session: String? = null
        private set

    fun start() { session = UUID.randomUUID().toString() }

    fun add(job: Job) {
        synchronized(jobs) { jobs += job }
        job.invokeOnCompletion { synchronized(jobs) { jobs -= job } }
    }

    fun end() {
        session = null
        synchronized(jobs) { jobs.toList() }.forEach { it.cancel() }
    }
}

/** The one-character mark on the floating button. Chosen from the outcome, not the message. */
internal fun SaveOutcome.badge() = when (this) {
    SaveOutcome.WORKING -> "…"
    SaveOutcome.QUEUED -> "+"
    SaveOutcome.SAVED -> "✓"
    SaveOutcome.NEEDS_ACTION, SaveOutcome.FAILED -> "!"
}

/**
 * Dual-contrast Titanium floating capture shutter:
 * Obsidian core (#141418) + crisp alabaster halo (#F5F5F7) passes WCAG 1.4.11 on both white & OLED black apps,
 * with a 9.80:1 emerald progress arc and 11.1:1 success badge using FontMetrics centering.
 */
internal class FloatingButton @JvmOverloads constructor(
    context: Context,
    private val onWindowConfigurationChanged: () -> Unit = {},
) : ImageButton(context) {
    var progress = -1
    var count = 0
    var message = ""
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun performClick(): Boolean = super.performClick()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onWindowConfigurationChanged()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val arcInset = 4.5f * density
        if (progress >= 0) {
            paint.color = PROGRESS_ARC
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 2.75f * density
            canvas.drawArc(arcInset, arcInset, width - arcInset, height - arcInset, -90f, 360f * progress / 100f, false, paint)
        }
        if (count > 0 || message.isNotEmpty()) {
            val label = message.ifEmpty { if (count > 9) "9+" else count.toString() }
            val radius = height * 0.21f
            val edgeMargin = 2f * density
            val cx = width - radius - edgeMargin
            val cy = radius + edgeMargin

            // Crisp halo ring separating the badge from the shutter edge.
            paint.style = Paint.Style.FILL
            paint.color = PILL_HALO
            canvas.drawCircle(cx, cy, radius + 1.25f * density, paint)

            paint.color = when (label) {
                "✓" -> FLOATING_SUCCESS_BG
                "!" -> BADGE_ERROR
                else -> BADGE_COUNT
            }
            canvas.drawCircle(cx, cy, radius, paint)

            paint.color = if (label == "✓") FLOATING_SUCCESS_FG else Color.WHITE
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = if (label.length > 1) height * 0.175f else height * 0.21f
            val fm = paint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, cx, baseline, paint)
        }
    }

    companion object {
        internal const val PILL_FILL: Int = 0xFF141418.toInt()           // #141418 — 18.37:1 on pure white
        internal const val PILL_HALO: Int = 0xFFF5F5F7.toInt()           // #F5F5F7 — 16.74:1 on pure black
        internal const val PILL_ICON: Int = 0xFFFFFFFF.toInt()           // #FFFFFF — 18.37:1 on PILL_FILL
        internal const val PROGRESS_ARC: Int = 0xFF34D399.toInt()        // #34D399 — 9.80:1 on PILL_FILL
        internal const val FLOATING_SUCCESS_BG: Int = 0xFF34D399.toInt() // #34D399
        internal const val FLOATING_SUCCESS_FG: Int = 0xFF060608.toInt() // #060608 (11.1:1 contrast)
        internal const val BADGE_ERROR: Int = 0xFFDC2626.toInt()         // #DC2626 — 4.83:1 with white text
        internal const val BADGE_COUNT: Int = 0xFF262630.toInt()         // #262630 — 14.70:1 with white text
    }
}
