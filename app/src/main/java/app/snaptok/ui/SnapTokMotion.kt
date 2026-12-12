package app.snaptok.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.delay
import kotlin.math.abs
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Apple + ColorOS 17 Living Flow motion physics tokens and tactile controls.
 *
 * - Micro-interactions: 120 ms, 0 ms start delay, stiffness = 800f, zero everyday bounce.
 * - Screen / sheet transitions: 320 ms enter, 240 ms exit (20% faster), overlapping optical flow.
 * - Calibrated bounce (zeta ~ 0.72) reserved strictly for Peak-End confirmations and edge-dock flicks.
 */
object SnapTokMotion {
    const val MICRO_MS = 120
    const val ENTER_MS = 320
    const val EXIT_MS = 240
    const val STAGGER_MS = 30
    const val TOUCH_SQUASH_BUTTON = 0.955f
    const val TOUCH_SQUASH_SHUTTER = 0.90f
    const val PEAK_PULSE_SCALE = 1.045f

    val AppleEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val ExitEase = CubicBezierEasing(0.4f, 0f, 1f, 1f)

    val TouchSpring = spring<Float>(dampingRatio = 0.85f, stiffness = 800f)
    val SettleSpring = spring<Float>(dampingRatio = 0.86f, stiffness = 480f)
    val PeakSpring = spring<Float>(dampingRatio = 0.72f, stiffness = 520f)
    val SliderExpandSpring = spring<Dp>(dampingRatio = 0.78f, stiffness = 620f)

    /** ColorOS 17 / Apple asymptotic over-drag resistance (10 px finger -> ~2-3 px visual). */
    fun rubberBand(over: Float): Float = if (over <= 0f) 0f else 64f * (over / (over + 150f))

    fun pageTransition(forward: Boolean, reduceMotion: Boolean): ContentTransform {
        if (reduceMotion) return fadeIn(tween(0)) togetherWith fadeOut(tween(0))
        val enterOffset = if (forward) 1 else -1
        val exitOffset = -enterOffset
        return (
            slideInHorizontally(tween(ENTER_MS, easing = AppleEase)) { width -> (width * 0.06f * enterOffset).roundToInt() } +
                fadeIn(tween(ENTER_MS - 40, easing = AppleEase)) +
                scaleIn(tween(ENTER_MS, easing = AppleEase), initialScale = 0.985f)
            ) togetherWith (
            slideOutHorizontally(tween(EXIT_MS, easing = ExitEase)) { width -> (width * 0.04f * exitOffset).roundToInt() } +
                fadeOut(tween(EXIT_MS, easing = ExitEase)) +
                scaleOut(tween(EXIT_MS, easing = ExitEase), targetScale = 0.99f)
            )
    }
}

/** 0 ms press-on-land tactile squash that never consumes click/scroll gestures. */
internal fun Modifier.titaniumPressScale(
    enabled: Boolean = true,
    reduceMotion: Boolean = false,
    pressedScale: Float = SnapTokMotion.TOUCH_SQUASH_BUTTON,
): Modifier = composed {
    val effectiveReduce = reduceMotion || LocalEffectiveReduceMotion.current
    if (!enabled || effectiveReduce) return@composed this
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = SnapTokMotion.TouchSpring,
        label = "PressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .pointerInput(enabled) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                waitForUpOrCancellation()
                pressed = false
            }
        }
}

/** Living Flow subtle staggered entrance capped to the first 8 visible items. */
internal fun Modifier.titaniumStaggerEnter(
    index: Int,
    reduceMotion: Boolean = false,
): Modifier = composed {
    if (reduceMotion || LocalEffectiveReduceMotion.current) return@composed this
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        val delayMs = (index.coerceIn(0, 8) * SnapTokMotion.STAGGER_MS).toLong()
        if (delayMs > 0L) delay(delayMs)
        progress.animateTo(1f, SnapTokMotion.SettleSpring)
    }
    this.graphicsLayer {
        val p = progress.value.coerceIn(0f, 1f)
        alpha = p
        translationY = (1f - p) * 14f
    }
}

/** Charles Chen Rule 18: Blur-crossfade icon swap eliminating ghost overlap mid-transition. */
@Composable
internal fun TitaniumBlurIconSwap(
    showAlternate: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    primary: @Composable () -> Unit,
    alternate: @Composable () -> Unit,
) {
    val effectiveReduce = reduceMotion || LocalEffectiveReduceMotion.current
    val progress by animateFloatAsState(
        targetValue = if (showAlternate) 1f else 0f,
        animationSpec = if (effectiveReduce) tween(0) else tween(SnapTokMotion.MICRO_MS + 80, easing = SnapTokMotion.AppleEase),
        label = "IconSwap",
    )
    val supportsBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !effectiveReduce
    Box(modifier, contentAlignment = Alignment.Center) {
        val primaryAlpha = (1f - progress).coerceIn(0f, 1f)
        if (primaryAlpha > 0.01f) {
            val blurDp = if (supportsBlur) (progress * 4f).dp else 0.dp
            Box(
                Modifier
                    .graphicsLayer {
                        val s = 1f - 0.24f * progress
                        scaleX = s
                        scaleY = s
                        alpha = primaryAlpha
                    }
                    .then(if (blurDp > 0.dp) Modifier.blur(blurDp) else Modifier),
            ) { primary() }
        }
        if (progress > 0.01f) {
            val inv = 1f - progress
            val blurDp = if (supportsBlur) (inv * 4f).dp else 0.dp
            Box(
                Modifier
                    .graphicsLayer {
                        val s = 0.76f + 0.24f * progress
                        scaleX = s
                        scaleY = s
                        alpha = progress
                    }
                    .then(if (blurDp > 0.dp) Modifier.blur(blurDp) else Modifier),
            ) { alternate() }
        }
    }
}

/**
 * ColorOS 17 Acquisition-Expanding Pill Slider:
 * - Unified slop-gated gesture disambiguates horizontal drag from parent LazyColumn vertical scroll.
 * - Supports RTL, TalkBack quantized setProgress, hardware keyboard arrows, and WCAG 1.4.11 track border.
 */
@Composable
internal fun TitaniumPillSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    reduceMotion: Boolean,
    contentDescriptionText: String,
    stateDescriptionText: String,
    modifier: Modifier = Modifier,
    steps: Int = 0,
) {
    val view = LocalView.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val effectiveReduce = reduceMotion || LocalEffectiveReduceMotion.current
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    var active by remember { mutableStateOf(false) }
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    var hitBoundary by remember { mutableStateOf<Int?>(null) }

    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val trackHeight by animateDpAsState(
        targetValue = if (active) 22.dp else 14.dp,
        animationSpec = if (effectiveReduce) tween(0) else SnapTokMotion.SliderExpandSpring,
        label = "SliderHeight",
    )
    val wallScaleX by animateFloatAsState(
        targetValue = if (hitBoundary != null && active) 0.975f else 1f,
        animationSpec = if (effectiveReduce) tween(0) else SnapTokMotion.TouchSpring,
        label = "WallScale",
    )

    fun quantise(rawFraction: Float): Float {
        val clamped = rawFraction.coerceIn(0f, 1f)
        val snapped = if (steps > 0) (clamped * (steps + 1)).roundToInt().toFloat() / (steps + 1) else clamped
        return valueRange.start + snapped * span
    }

    fun updateAt(x: Float) {
        val linear = x / trackWidthPx.coerceAtLeast(1f)
        val raw = if (isRtl) 1f - linear else linear
        val boundary = when {
            raw <= 0f -> -1
            raw >= 1f -> 1
            else -> null
        }
        if (boundary != null && boundary != hitBoundary) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        hitBoundary = boundary
        currentOnValueChange(quantise(raw))
    }

    fun stepBy(direction: Int): Boolean {
        val delta = if (steps > 0) 1f / (steps + 1) else 0.05f
        val signed = if (isRtl) -direction else direction
        val next = quantise(fraction + signed * delta)
        currentOnValueChange(next)
        currentOnValueChangeFinished()
        return true
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(SnapTokLayout.TouchTarget)
            .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (keyEvent.key) {
                    Key.DirectionRight, Key.Plus -> stepBy(1)
                    Key.DirectionLeft, Key.Minus -> stepBy(-1)
                    else -> false
                }
            }
            .semantics(mergeDescendants = true) {
                contentDescription = contentDescriptionText
                stateDescription = stateDescriptionText
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, steps)
                setProgress { target ->
                    val rawFrac = (target - valueRange.start) / span
                    currentOnValueChange(quantise(rawFrac))
                    currentOnValueChangeFinished()
                    true
                }
            }
            .pointerInput(valueRange, steps, isRtl) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var dragging = false
                    var yieldedToScroll = false
                    var releasedCleanly = false
                    var lastX = down.position.x
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                releasedCleanly = !change.isConsumed
                                lastX = change.position.x
                                break
                            }
                            if (change.isConsumed) {
                                yieldedToScroll = true
                                break
                            }
                            val dx = change.position.x - down.position.x
                            val dy = change.position.y - down.position.y
                            if (!dragging) {
                                if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                                    // Yield cleanly to vertical LazyColumn scroll with zero accidental mutation.
                                    yieldedToScroll = true
                                    break
                                }
                                if (abs(dx) > touchSlop && abs(dx) >= abs(dy)) {
                                    dragging = true
                                    active = true
                                    change.consume()
                                    updateAt(change.position.x)
                                }
                            } else {
                                change.consume()
                                updateAt(change.position.x)
                            }
                            lastX = change.position.x
                        }
                        if (!dragging && !yieldedToScroll && releasedCleanly) {
                            updateAt(lastX)
                            currentOnValueChangeFinished()
                        } else if (dragging) {
                            currentOnValueChangeFinished()
                        }
                    } finally {
                        active = false
                        hitBoundary = null
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val fillFraction = fraction.coerceAtLeast(0.08f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .graphicsLayer { scaleX = wallScaleX }
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fillFraction)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .size(width = if (active) 10.dp else 7.dp, height = 7.dp)
                        .alpha(0.75f)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onPrimary),
                )
            }
        }
    }
}

/** ColorOS Fluid Cloud / Dynamic Capsule status strip with chasing-light progress highlight. */
@Composable
internal fun TitaniumFluidCapsule(
    title: String,
    subtitle: String,
    progress: Float?,
    completed: Boolean,
    error: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    indeterminate: Boolean = false,
    queueBadge: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val semantics = LocalSnapTokSemanticColors.current
    val effectiveReduce = reduceMotion || LocalEffectiveReduceMotion.current
    val largeFont = LocalDensity.current.fontScale >= 1.35f
    val statusText = if (queueBadge != null) "$subtitle · $queueBadge" else subtitle
    val pulseScale = remember { Animatable(1f) }
    LaunchedEffect(completed, effectiveReduce) {
        if (completed && !effectiveReduce) {
            pulseScale.animateTo(SnapTokMotion.PEAK_PULSE_SCALE, tween(SnapTokMotion.MICRO_MS, easing = SnapTokMotion.AppleEase))
            pulseScale.animateTo(1f, SnapTokMotion.PeakSpring)
        } else {
            pulseScale.snapTo(1f)
        }
    }
    val animatingBar = !effectiveReduce && !completed && !error && (progress != null || indeterminate)
    val shimmer = if (animatingBar) {
        val inf = rememberInfiniteTransition(label = "LightChase")
        inf.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.35f,
            animationSpec = infiniteRepeatable(tween(1150, easing = LinearEasing), RepeatMode.Restart),
            label = "ShimmerX",
        ).value
    } else -1f

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pulseScale.value
                scaleY = pulseScale.value
            }
            .border(
                width = SnapTokLayout.CardBorder,
                color = if (error) MaterialTheme.colorScheme.error else semantics.hairline,
                shape = RoundedCornerShape(20.dp),
            ),
        shape = RoundedCornerShape(20.dp),
        color = semantics.capsule,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TitaniumBlurIconSwap(
                showAlternate = completed,
                reduceMotion = effectiveReduce,
                modifier = Modifier.size(20.dp),
                primary = {
                    if (error) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.error),
                        )
                    } else {
                        Icon(
                            SnapIcons.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
                alternate = {
                    Icon(
                        SnapIcons.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = semantics.success,
                    )
                },
            )
            Column(
                Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                        if (!error && progress != null) {
                            progressBarRangeInfo = ProgressBarRangeInfo(progress.coerceIn(0f, 1f), 0f..1f)
                        } else if (!error && indeterminate) {
                            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val statusColor = when {
                    error -> MaterialTheme.colorScheme.error
                    completed -> semantics.success
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                if (largeFont) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = statusColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = title,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!error && (progress != null || indeterminate)) {
                    val barColor = if (completed) semantics.success else MaterialTheme.colorScheme.primary
                    val isBrightBar = barColor.luminance() > 0.5f
                    val shimmerHighlight = if (isBrightBar) Color.White.copy(alpha = 0.92f) else Color(0xFF53555F)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    ) {
                        if (indeterminate && !completed) {
                            val sweepBrush = if (!effectiveReduce) {
                                Brush.horizontalGradient(
                                    colorStops = arrayOf(
                                        (shimmer - 0.30f).coerceIn(0f, 1f) to Color.Transparent,
                                        shimmer.coerceIn(0f, 1f) to barColor,
                                        (shimmer + 0.30f).coerceIn(0f, 1f) to Color.Transparent,
                                    ),
                                )
                            } else {
                                Brush.horizontalGradient(listOf(barColor.copy(alpha = 0.55f), barColor.copy(alpha = 0.55f)))
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight()
                                    .clip(CircleShape)
                                    .background(sweepBrush),
                            )
                        } else if (progress != null) {
                            val animatedProgress by animateFloatAsState(
                                targetValue = progress.coerceIn(0f, 1f),
                                animationSpec = if (effectiveReduce) tween(0) else tween(360, easing = SnapTokMotion.AppleEase),
                                label = "CapsuleProgress",
                            )
                            val brush = if (shimmer >= -0.35f) {
                                Brush.horizontalGradient(
                                    colorStops = arrayOf(
                                        (shimmer - 0.25f).coerceIn(0f, 1f) to barColor,
                                        shimmer.coerceIn(0f, 1f) to shimmerHighlight,
                                        (shimmer + 0.25f).coerceIn(0f, 1f) to barColor,
                                    ),
                                )
                            } else {
                                Brush.horizontalGradient(listOf(barColor, barColor))
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth(animatedProgress.coerceAtLeast(0.04f))
                                    .fillMaxHeight()
                                    .clip(CircleShape)
                                    .background(brush),
                            )
                        }
                    }
                }
            }
            trailing?.invoke()
        }
    }
}

@Composable
internal fun TitaniumHairline(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 0.75.dp,
        color = LocalSnapTokSemanticColors.current.hairline,
    )
}
