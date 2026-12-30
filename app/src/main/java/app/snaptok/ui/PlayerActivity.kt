package app.snaptok.ui

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import androidx.core.graphics.drawable.toDrawable
import android.os.Bundle
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.snaptok.SnapTokApplication
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.data.outputs
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/** A video has its own window so the system can never put Library, Save or an album into PiP. */
internal class PlayerActivity : ComponentActivity() {
    internal var beforeReplacement: (() -> Unit)? = null
    internal val supportsPip by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    internal var requestedPip by mutableStateOf<Rational?>(null)
        private set
    internal var inPip by mutableStateOf(false)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        // Android may keep an earlier video alive in a separate PiP task.
        current?.get()?.takeUnless { it === this || it.isDestroyed }?.let {
            it.beforeReplacement?.invoke()
            it.finish()
        }
        current = WeakReference(this)
        window.setBackgroundDrawable(Color.BLACK.toDrawable())
        inPip = isInPictureInPictureMode
        val container = (application as SnapTokApplication).container
        lifecycleScope.launch {
            val id = intent.getStringExtra(JOB_ID)
            val uri = intent.getStringExtra(VIDEO_URI)
            val job = if (id != null && uri != null) container.dao.get(id)?.forVideoPlayback(uri) else null
            val output = job?.playingOutput()
            if (isFinishing || isDestroyed) return@launch
            if (job == null || output == null) {
                Toast.makeText(this@PlayerActivity, "Saved video unavailable. Check this download in Library.", Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }
            setContent {
                val settings by container.preferences.state.collectAsStateWithLifecycle()
                SnapTokTheme("dark", reduceMotion = settings.reduceMotion) {
                    PlayerPlayback(job, output, ::finish, videoActivity = this@PlayerActivity)
                }
            }
        }
    }

    internal fun requestPip(aspectRatio: Rational) {
        if (supportsPip && !inPip && lifecycle.currentState == Lifecycle.State.RESUMED) requestedPip = aspectRatio
    }

    /** Called after the window has laid out the video alone, before Android captures its transition. */
    internal fun enterRequestedPip(aspectRatio: Rational) {
        if (requestedPip != aspectRatio) return
        if (lifecycle.currentState != Lifecycle.State.RESUMED || isFinishing) {
            requestedPip = null
            return
        }
        val params = PictureInPictureParams.Builder().setAspectRatio(aspectRatio).apply {
            val videoBounds = Rect()
            if (window.decorView.getGlobalVisibleRect(videoBounds)) setSourceRectHint(videoBounds)
            if (android.os.Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(false)
        }.build()
        val entered = try {
            enterPictureInPictureMode(params)
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!entered) {
            requestedPip = null
            Toast.makeText(this, "Picture-in-picture is unavailable. Check Android's app settings.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        requestedPip = null
        if (!inPip && lifecycle.currentState == Lifecycle.State.CREATED && !isChangingConfigurations) finish()
    }

    override fun onStop() {
        super.onStop()
        requestedPip = null
    }

    internal companion object {
        private var current: WeakReference<PlayerActivity>? = null
        private const val JOB_ID = "jobId"
        private const val VIDEO_URI = "videoUri"

        fun intent(context: Context, job: DownloadJob, uri: String) = Intent(context, PlayerActivity::class.java)
            .putExtra(JOB_ID, job.id)
            .putExtra(VIDEO_URI, uri)
    }
}

/** An album can name any of its saved videos. Never substitute the primary file if that video is gone. */
internal fun DownloadJob.forVideoPlayback(uri: String): DownloadJob? {
    val retained = (status == JobStatus.FAILED || status == JobStatus.CANCELLED) && mediaUri == null
    if ((!retained && status != JobStatus.SAVED) || audioOnly) return null
    if (uri != mediaUri && outputs().none { it.uri == uri && it.isVideo && !it.unfinished }) return null
    val selected = copy(mediaUri = uri)
    val output = selected.playingOutput() ?: return null
    return selected.takeIf { output.uri == uri && output.isVideo && !output.unfinished }
}

internal fun pipAspectRatio(width: Int, height: Int, pixelRatio: Float): Rational? {
    if (width <= 0 || height <= 0 || pixelRatio <= 0f || !pixelRatio.isFinite()) return null
    // PiP accepts [1/2.39, 2.39]. The player letterboxes clips outside that interval.
    return Rational((10_000.0 * width * pixelRatio / height).roundToInt().coerceIn(4_185, 23_900), 10_000)
}
