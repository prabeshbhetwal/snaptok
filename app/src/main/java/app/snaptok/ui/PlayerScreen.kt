package app.snaptok.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.snaptok.data.DownloadJob
import app.snaptok.data.outputs

@OptIn(ExperimentalLayoutApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun PlayerScreen(job: DownloadJob, close: () -> Unit) {
    val context = LocalContext.current
    val resume = remember { context.getSharedPreferences("playback", Context.MODE_PRIVATE) }
    var error by remember { mutableStateOf<String?>(null) }
    var speed by rememberSaveable(job.id) { mutableFloatStateOf(1f) }
    var resumePlayWhenReady by rememberSaveable(job.id) { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(false) }
    var speedMenu by remember { mutableStateOf(false) }
    val outputs = remember(job.outputsJson, job.mediaUri, job.audioOnly, job.container, job.audioFormat) { job.outputs() }
    val canShare = outputs.isNotEmpty()
    val isAudioOnly = remember(job.audioOnly, outputs) {
        job.audioOnly || outputs.firstOrNull()?.mimeType?.startsWith("audio/") == true
    }
    val player = remember(job.mediaUri, isAudioOnly) {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(if (isAudioOnly) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                setMediaItem(MediaItem.fromUri(requireNotNull(job.mediaUri)))
                seekTo(resume.getLong(job.id, 0L))
                prepare()
                playWhenReady = resumePlayWhenReady
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(playing: Boolean) {
                        isPlaying = playing
                    }
                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        resumePlayWhenReady = playWhenReady
                    }
                    override fun onPlayerError(value: PlaybackException) {
                        error = "This file cannot be played. Check that it still exists in its folder."
                    }
                })
            }
    }
    LaunchedEffect(player, speed) { player.setPlaybackSpeed(speed) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, lifecycle) {
        fun savePosition() {
            val position = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition
            resume.edit { putLong(job.id, position) }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                savePosition()
                player.pause()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { savePosition(); lifecycle.removeObserver(observer); player.release() }
    }
    val speedLabel = if (speed == 1f) "1×" else "${speed}×"
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Player background is always black; keep dark-theme tokens so controls and errors meet WCAG AA contrast.
        SnapTokTheme("dark") {
            BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
                val compactLandscape = maxHeight < 480.dp
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = if (compactLandscape) 4.dp else 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Now playing",
                                Modifier.semantics { heading() },
                                color = if (compactLandscape) Color(0xFFA4A6B0) else Color.White,
                                style = if (compactLandscape) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleMedium,
                            )
                            if (compactLandscape) {
                                Text(
                                    job.title,
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (compactLandscape) {
                            Box {
                                OutlinedButton(
                                    onClick = { speedMenu = true },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget).semantics {
                                        contentDescription = "Playback speed"
                                        stateDescription = speedLabel
                                    },
                                ) { Text(speedLabel) }
                                DropdownMenu(speedMenu, { speedMenu = false }) {
                                    listOf(.5f, 1f, 1.5f, 2f).forEach { rate ->
                                        val label = if (rate == 1f) "1×" else "${rate}×"
                                        DropdownMenuItem(text = { Text(label) }, onClick = { speed = rate; speedMenu = false })
                                    }
                                }
                            }
                        }
                        if (canShare) {
                            IconButton(onClick = { shareSaved(context, job) }) {
                                Icon(SnapIcons.Share, "Share saved file", tint = Color.White)
                            }
                        }
                        TextButton(onClick = close, modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget)) { Text("Done") }
                    }
                    if (isAudioOnly && !compactLandscape) {
                        Box(
                            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AudioOnlyStage(job = job, isPlaying = isPlaying)
                        }
                    }
                    AndroidView(
                        factory = {
                            PlayerView(it).apply {
                                this.player = player
                                setShowNextButton(false)
                                setShowPreviousButton(false)
                                setShowFastForwardButton(true)
                                setShowRewindButton(true)
                                if (isAudioOnly) {
                                    controllerShowTimeoutMs = 0
                                    controllerHideOnTouch = false
                                    showController()
                                }
                            }
                        },
                        update = { view ->
                            view.keepScreenOn = !isAudioOnly && isPlaying
                            if (isAudioOnly) {
                                view.controllerShowTimeoutMs = 0
                                view.controllerHideOnTouch = false
                            }
                        },
                        modifier = if (isAudioOnly && !compactLandscape) {
                            Modifier.fillMaxWidth().height(116.dp)
                        } else {
                            Modifier.fillMaxWidth().weight(1f)
                        },
                    )
                    error?.let {
                        Text(
                            it,
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (!compactLandscape) {
                        Text(
                            job.title,
                            Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        FlowRow(
                            Modifier.fillMaxWidth().padding(12.dp).selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        ) {
                            listOf(.5f, 1f, 1.5f, 2f).forEach { rate ->
                                val label = if (rate == 1f) "1×" else "${rate}×"
                                FilterChip(
                                    selected = speed == rate,
                                    onClick = { speed = rate },
                                    label = { Text(label) },
                                    modifier = Modifier.semantics {
                                        role = Role.RadioButton
                                        contentDescription = "Playback speed $label"
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioOnlyStage(job: DownloadJob, isPlaying: Boolean) {
    val semantics = LocalSnapTokSemanticColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 360.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF111115))
            .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(24.dp))
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(Color(0xFF1D1D24))
                .border(SnapTokLayout.CardBorder, semantics.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(SnapIcons.MusicNote, null, Modifier.size(34.dp), tint = Color.White)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.height(20.dp),
        ) {
            val heights = if (isPlaying) listOf(8, 18, 12, 20, 14, 17, 9) else listOf(6, 9, 7, 10, 8, 9, 6)
            heights.forEach { h ->
                Box(
                    Modifier
                        .width(3.dp)
                        .height(h.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isPlaying) semantics.success else Color(0xFF6E707D)),
                )
            }
        }
        Text(
            if (isPlaying) "Playing audio" else "Audio paused",
            style = MaterialTheme.typography.labelMedium,
            color = if (isPlaying) semantics.success else Color(0xFFA4A6B0),
        )
        if (job.creator.isNotBlank()) {
            Text(
                job.creator,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFA4A6B0),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}
