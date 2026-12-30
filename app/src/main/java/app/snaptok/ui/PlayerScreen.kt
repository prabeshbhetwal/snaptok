package app.snaptok.ui

import android.content.Context
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.util.Rational
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import app.snaptok.data.DownloadJob
import app.snaptok.data.MediaOutput
import java.io.IOException
import kotlinx.coroutines.delay

/** Plays the file that [DownloadJob.mediaUri] names. The other files of [job] supply its subtitles. */
@Composable
fun PlayerScreen(job: DownloadJob, close: () -> Unit) {
    val output = remember(job) { job.playingOutput() }
    if (output == null) {
        LaunchedEffect(job.id) { close() }
        return
    }
    if (!job.audioOnly && output.isVideo) {
        val context = LocalContext.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(job.id, output.uri) {
            lifecycle.withResumed {
                context.startActivity(PlayerActivity.intent(context, job, output.uri))
                close()
            }
        }
    } else {
        // Another file gets a new player and a new view, so no frame, error or position of the last one can remain.
        key(job.id, output.uri) { PlayerPlayback(job, output, close) }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun buildPlayer(context: Context, audioOnly: Boolean): ExoPlayer = ExoPlayer.Builder(context)
    // A phone's preferred decoder may refuse a large video that its second one can play.
    .setRenderersFactory(DefaultRenderersFactory(context).setEnableDecoderFallback(true))
    .setAudioAttributes(
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(if (audioOnly) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE)
            .build(),
        /* handleAudioFocus = */ true,
    )
    .setHandleAudioBecomingNoisy(true)
    .setSeekBackIncrementMs(SEEK_STEP_MS)
    .setSeekForwardIncrementMs(SEEK_STEP_MS)
    .build()

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun PlayerPlayback(
    job: DownloadJob,
    output: MediaOutput,
    close: () -> Unit,
    videoActivity: PlayerActivity? = null,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reduceMotion = LocalEffectiveReduceMotion.current
    val audioOnly = job.audioOnly || output.mimeType.startsWith("audio/")
    val positions = remember { PlaybackPositions(context.getSharedPreferences("playback", Context.MODE_PRIVATE)) }
    var problem by remember { mutableStateOf<PlayerProblem?>(null) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var playWhenReady by rememberSaveable { mutableStateOf(true) }
    var trackChoice by rememberSaveable { mutableStateOf<Bundle?>(null) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var hasCaptions by remember { mutableStateOf(false) }
    var tall by remember { mutableStateOf<Boolean?>(null) }
    var controlsVisible by remember { mutableStateOf(true) }
    var speedMenu by remember { mutableStateOf(false) }
    var lastSeek by remember { mutableStateOf<SeekHint?>(null) }
    var lastLevel by remember { mutableStateOf<PlayerLevelHint?>(null) }
    var levelMenu by remember { mutableStateOf(false) }
    var volume by rememberSaveable { mutableFloatStateOf(1f) }
    var brightness by rememberSaveable { mutableStateOf<Float?>(null) }
    var renderedVideo by remember { mutableStateOf(false) }
    var videoAspect by remember { mutableStateOf<Rational?>(null) }
    val requestedPip = videoActivity?.requestedPip
    val pictureOnly = requestedPip != null || videoActivity?.inPip == true
    val player = remember { buildPlayer(context, audioOnly) }

    DisposableEffect(player, lifecycle) {
        var sidecars = job.sidecarsOf(output)
        fun load(position: Long) {
            renderedVideo = false
            player.setMediaItem(job.mediaItem(output, sidecars), position)
            player.prepare()
        }
        fun savePosition() =
            positions.save(job, output, if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition)

        videoActivity?.beforeReplacement = {
            savePosition()
            player.pause()
            player.stop()
        }
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
            override fun onPlaybackParametersChanged(parameters: PlaybackParameters) { speed = parameters.speed }
            override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) { trackChoice = parameters.toBundle() }
            override fun onPlayWhenReadyChanged(value: Boolean, reason: Int) {
                // Pausing because the screen went away is not the user's choice; ON_STOP decides what to remember then.
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) playWhenReady = value
            }
            override fun onVideoSizeChanged(size: VideoSize) {
                videoAspect = pipAspectRatio(size.width, size.height, size.pixelWidthHeightRatio)
                if (size.width > 0 && size.height > 0) tall = size.height > size.width * size.pixelWidthHeightRatio
            }
            override fun onRenderedFirstFrame() { renderedVideo = true }
            override fun onTracksChanged(tracks: Tracks) {
                hasCaptions = tracks.containsType(C.TRACK_TYPE_TEXT)
                if (tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                    problem = PlayerProblem("This phone cannot show this video's format. Only its sound can play.", canRetry = false)
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && problem?.canRetry == true) problem = null
            }
            override fun onPlayerError(error: PlaybackException) {
                problem = playbackProblem(error.errorCode)
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: IOException,
                wasCanceled: Boolean,
            ) {
                // Media3 says "cancelled" once it gives up on a file, and reports each earlier attempt without it.
                if (!wasCanceled || player.playerError != null) return
                // Only the file that failed is dropped. This arrives before the player error it would cause.
                sidecars = sidecars.withoutFailed(loadEventInfo.dataSpec.uri.toString()) ?: return
                problem = PlayerProblem("A subtitle file could not be read. The video and any other subtitles still play.", canRetry = false)
                load(player.currentPosition)
            }
        })
        trackChoice?.let { player.trackSelectionParameters = TrackSelectionParameters.fromBundle(it) }
        player.setPlaybackSpeed(speed)
        load(positions.load(job, output))

        if (videoActivity?.inPip == true && playWhenReady) player.play()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && playWhenReady) player.play()
            if (event == Lifecycle.Event.ON_STOP) {
                savePosition()
                // Turning the screen continues playback. Leaving the app does not.
                playWhenReady = activity?.isChangingConfigurations == true && player.playWhenReady &&
                    player.playbackState != Player.STATE_ENDED
                player.pause()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            videoActivity?.beforeReplacement = null
            savePosition()
            lifecycle.removeObserver(observer)
            player.release()
        }
    }
    LaunchedEffect(lastSeek, lastLevel) {
        if (lastSeek != null || lastLevel != null) {
            delay(800)
            lastSeek = null
            lastLevel = null
        }
    }
    FullscreenOrientation(fullscreen && !pictureOnly, tall)
    val dismiss = { if (fullscreen) fullscreen = false else close() }

    val content: @Composable () -> Unit = {
        // Player background is always black; keep dark-theme tokens so controls and errors meet WCAG AA contrast.
        SnapTokTheme("dark", reduceMotion = reduceMotion) {
            BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
                val compact = maxHeight < if (audioOnly) 560.dp else 480.dp
                val immersive = pictureOnly || (!audioOnly && (fullscreen || compact))
                val stageBeside = audioOnly && compact && maxWidth >= 480.dp
                if (videoActivity == null) DialogSystemBars(hidden = immersive)
                else WindowSystemBars(videoActivity.window, hidden = immersive)

                val header: @Composable (Modifier) -> Unit = { modifier ->
                    PlayerHeader(
                        title = job.title.takeIf { compact || immersive },
                        speed = speed,
                        speedMenu = speedMenu,
                        onSpeedMenu = { speedMenu = it },
                        onSpeed = player::setPlaybackSpeed,
                        onShare = { shareSaved(context, job.only(output)) },
                        onLevels = if (videoActivity != null) ({ levelMenu = true }) else null,
                        close = close,
                        modifier = modifier,
                    )
                }
                val surface: @Composable (Modifier) -> Unit = { modifier ->
                    PlayerSurface(
                        player = player,
                        audioOnly = audioOnly,
                        fullscreen = fullscreen,
                        keepScreenOn = !audioOnly && isPlaying,
                        showCaptionsButton = hasCaptions,
                        reduceMotion = reduceMotion,
                        pictureOnly = pictureOnly,
                        readLevel = { level ->
                            when (level) {
                                PlayerLevel.Brightness -> brightness ?: systemBrightness(context)
                                PlayerLevel.Volume -> volume
                            }
                        },
                        onLevel = { level, value ->
                            when (level) {
                                PlayerLevel.Brightness -> brightness = value
                                PlayerLevel.Volume -> volume = value
                            }
                            lastSeek = null
                            lastLevel = PlayerLevelHint(level, value)
                        },
                        onFullscreen = { fullscreen = it },
                        onControlsVisible = { controlsVisible = it },
                        onSeek = { forward ->
                            if (forward) player.seekForward() else player.seekBack()
                            lastLevel = null
                            lastSeek = SeekHint(forward)
                        },
                        modifier = modifier,
                    )
                }

                Column(if (immersive) Modifier.fillMaxSize() else Modifier.fillMaxSize().safeDrawingPadding()) {
                    if (!immersive) header(Modifier)
                    if (stageBeside) {
                        Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            AudioStage(job, isPlaying, Modifier.weight(1f))
                            surface(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        if (audioOnly && !compact) AudioStage(job, isPlaying, Modifier.weight(1f))
                        // Media3 drops its seek buttons and time bar below about 180 dp.
                        Box(if (audioOnly && !compact) Modifier.fillMaxWidth().height(220.dp) else Modifier.fillMaxWidth().weight(1f)) {
                            surface(Modifier.fillMaxSize())
                            if (!pictureOnly) {
                                SeekHintOverlay(lastSeek)
                                PlayerLevelOverlay(lastLevel)
                            }
                        }
                    }
                    if (!compact && !immersive && !audioOnly) {
                        Text(
                            job.title,
                            Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            color = Color.White,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                // An open menu or a message keeps the way out on screen.
                if (!pictureOnly && immersive && (controlsVisible || speedMenu || levelMenu || problem != null)) {
                    header(Modifier.align(Alignment.TopCenter).background(Color.Black.copy(alpha = .7f)).safeDrawingPadding())
                }
                if (!pictureOnly) {
                    PlayerProblemPanel(
                        problem = problem,
                        onRetry = { problem = null; renderedVideo = false; player.prepare(); player.play() },
                        onDismiss = { problem = null },
                        modifier = Modifier.align(Alignment.Center),
                    )
                    if (levelMenu && videoActivity != null) {
                        PlayerLevelDialog(
                            brightness = brightness,
                            volume = volume,
                            onBrightness = { brightness = it },
                            onVolume = { volume = it },
                            showPip = videoActivity.supportsPip,
                            openPip = videoAspect?.takeIf {
                                renderedVideo && player.playerError == null &&
                                    player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
                            }?.let { aspect ->
                                {
                                    levelMenu = false
                                    videoActivity.requestPip(aspect)
                                }
                            },
                            dismiss = { levelMenu = false },
                        )
                    }
                }
            }
        }
    }
    if (videoActivity == null) {
        Dialog(onDismissRequest = dismiss, properties = EdgeToEdgeDialog, content = content)
    } else {
        LaunchedEffect(player, volume) { player.volume = volume }
        if (videoActivity.inPip) PipControls(player, isPlaying)
        if (!pictureOnly) ApplyPlayerBrightness(videoActivity.window, brightness)
        BackHandler(enabled = !pictureOnly, onBack = dismiss)
        content()
        if (requestedPip != null) {
            val view = LocalView.current
            DisposableEffect(view, requestedPip) {
                val enter = Runnable { videoActivity.enterRequestedPip(requestedPip) }
                val listener = view.doOnPreDraw { view.postOnAnimation(enter) }
                onDispose {
                    listener.removeListener()
                    view.removeCallbacks(enter)
                }
            }
        }
    }
}

/** Let Android draw its own play and pause buttons without publishing titles or album artwork. */
@Composable
private fun PipControls(player: Player, playing: Boolean) {
    val context = LocalContext.current
    val session = remember(player) { MediaSession(context, "SnapTok player") }
    DisposableEffect(session) {
        session.setCallback(object : MediaSession.Callback() {
            override fun onPause() = player.pause()
            override fun onPlay() {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                player.play()
            }
        })
        session.isActive = true
        onDispose { session.release() }
    }
    LaunchedEffect(session, playing) {
        val state = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val action = if (playing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY
        session.setPlaybackState(PlaybackState.Builder().setActions(action or PlaybackState.ACTION_PLAY_PAUSE)
            .setState(state, player.currentPosition, if (playing) player.playbackParameters.speed else 0f).build())
    }
}
