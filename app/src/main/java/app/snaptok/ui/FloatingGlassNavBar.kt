package app.snaptok.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

internal data class FloatingNavItem(
    val index: Int,
    val label: String,
    val icon: ImageVector,
)

/** Extra bottom padding for scrollable lists so the last item clears the floating glass capsule. */
internal val LocalFloatingNavBottomPadding = staticCompositionLocalOf { 0.dp }

/** Live vertical inset currently occupied by the floating glass bar (plus system navigation bar). */
internal val LocalFloatingNavVisibleInset = compositionLocalOf { 0.dp }

/**
 * Hysteresis scroll tracker that tucks the floating navigation capsule on downward scroll
 * and restores it on upward scroll, top-edge pull, or tab/route changes.
 */
@Stable
internal class FloatingNavScrollState(
    private val tuckThresholdPx: Float,
    private val revealThresholdPx: Float,
) {
    var isHidden by mutableStateOf(false)
        private set

    private var accumulatedDeltaPx = 0f

    val connection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            onVerticalScroll(consumedY = consumed.y, availableY = available.y)
            return Offset.Zero
        }
    }

    internal fun onVerticalScroll(consumedY: Float, availableY: Float = 0f) {
        when {
            consumedY < 0f -> {
                if (accumulatedDeltaPx > 0f) accumulatedDeltaPx = 0f
                accumulatedDeltaPx += consumedY
                if (-accumulatedDeltaPx >= tuckThresholdPx) {
                    isHidden = true
                    accumulatedDeltaPx = 0f
                }
            }
            consumedY > 0f -> {
                if (accumulatedDeltaPx < 0f) accumulatedDeltaPx = 0f
                accumulatedDeltaPx += consumedY
                if (accumulatedDeltaPx >= revealThresholdPx) {
                    isHidden = false
                    accumulatedDeltaPx = 0f
                }
            }
            availableY > 0f -> show()
        }
    }

    fun show() {
        isHidden = false
        accumulatedDeltaPx = 0f
    }
}

@Composable
internal fun rememberFloatingNavScrollState(): FloatingNavScrollState {
    val density = LocalDensity.current
    return remember(density) {
        FloatingNavScrollState(
            tuckThresholdPx = with(density) { 28.dp.toPx() },
            revealThresholdPx = with(density) { 16.dp.toPx() },
        )
    }
}

/** Soft bottom edge gradient behind the floating glass capsule; fades cleanly when tucked. */
@Composable
internal fun FloatingNavEdgeScrim(
    visible: Boolean,
    reduceMotion: Boolean,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    val effectiveReduce = reduceMotion || LocalEffectiveReduceMotion.current
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (effectiveReduce) tween(0) else tween(SnapTokMotion.EXIT_MS, easing = SnapTokMotion.AppleEase),
        label = "FloatingNavScrimAlpha",
    )
    if (alpha <= 0.01f) return
    val background = MaterialTheme.colorScheme.background
    val scrimBrush = remember(background) {
        Brush.verticalGradient(
            0f to Color.Transparent,
            0.55f to background.copy(alpha = 0.36f),
            1f to background.copy(alpha = 0.80f),
        )
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp + bottomInset)
            .alpha(alpha)
            .background(scrimBrush),
    )
}

/**
 * Morphing floating glass navigation capsule (Option C):
 * compact centered frosted pill using live Haze backdrop blur (API 31+ with frosted fallback),
 * expanding the active tab to reveal its label beside the icon while inactive tabs stay icon-only.
 */
@Composable
internal fun FloatingGlassNavBar(
    items: List<FloatingNavItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    hazeState: HazeState,
    visible: Boolean,
    reduceMotion: Boolean,
    badgeCountFor: (Int) -> Int,
    badgeDotFor: (Int) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val semantics = LocalSnapTokSemanticColors.current
    val effectiveReduce = reduceMotion || LocalEffectiveReduceMotion.current
    val surfaceColor = MaterialTheme.colorScheme.background

    val glassStyle = remember(surfaceColor, semantics) {
        HazeStyle(
            backgroundColor = surfaceColor,
            tint = HazeTint(semantics.glassTint),
            blurRadius = 24.dp,
            noiseFactor = 0.08f,
            fallbackTint = HazeTint(semantics.glassFallback),
        )
    }
    val rimBrush = remember(semantics) {
        Brush.verticalGradient(
            0f to semantics.glassHighlight,
            0.35f to semantics.glassBorder,
            1f to semantics.glassBorder.copy(alpha = semantics.glassBorder.alpha * 0.65f),
        )
    }
    val sheenBrush = remember(semantics) {
        Brush.verticalGradient(
            0f to semantics.glassHighlight.copy(alpha = semantics.glassHighlight.alpha * 0.32f),
            0.48f to Color.Transparent,
        )
    }

    val enterTransition = if (effectiveReduce) {
        fadeIn(tween(0))
    } else {
        slideInVertically(
            animationSpec = tween(SnapTokMotion.ENTER_MS, easing = SnapTokMotion.AppleEase),
            initialOffsetY = { fullHeight -> fullHeight + (fullHeight / 2) },
        ) + fadeIn(tween(SnapTokMotion.ENTER_MS - 60, easing = SnapTokMotion.AppleEase)) +
            scaleIn(tween(SnapTokMotion.ENTER_MS, easing = SnapTokMotion.AppleEase), initialScale = 0.94f)
    }
    val exitTransition = if (effectiveReduce) {
        fadeOut(tween(0))
    } else {
        slideOutVertically(
            animationSpec = tween(SnapTokMotion.EXIT_MS, easing = SnapTokMotion.ExitEase),
            targetOffsetY = { fullHeight -> fullHeight + (fullHeight / 2) },
        ) + fadeOut(tween(SnapTokMotion.EXIT_MS - 40, easing = SnapTokMotion.ExitEase)) +
            scaleOut(tween(SnapTokMotion.EXIT_MS, easing = SnapTokMotion.ExitEase), targetScale = 0.94f)
    }

    AnimatedVisibility(
        visible = visible,
        enter = enterTransition,
        exit = exitTransition,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = SnapTokLayout.FloatingNavBottomMargin,
                )
                .heightIn(min = SnapTokLayout.FloatingNavHeight)
                .clip(CircleShape)
                .hazeEffect(state = hazeState, style = glassStyle)
                .background(sheenBrush)
                .border(width = 1.dp, brush = rimBrush, shape = CircleShape)
                .padding(5.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                val isSelected = item.index == selectedIndex
                val badgeCount = badgeCountFor(item.index)
                val badgeDot = badgeDotFor(item.index)
                FloatingGlassTabItem(
                    item = item,
                    selected = isSelected,
                    badgeCount = badgeCount,
                    badgeDot = badgeDot,
                    reduceMotion = effectiveReduce,
                    onClick = { onSelect(item.index) },
                )
            }
        }
    }
}

@Composable
private fun FloatingGlassTabItem(
    item: FloatingNavItem,
    selected: Boolean,
    badgeCount: Int,
    badgeDot: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
) {
    val semantics = LocalSnapTokSemanticColors.current
    val colorAnimSpec = if (reduceMotion) tween<Color>(0) else tween(SnapTokMotion.MICRO_MS + 60, easing = SnapTokMotion.AppleEase)
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = colorAnimSpec,
        label = "FloatingNavContentColor",
    )
    val pillColor by animateColorAsState(
        targetValue = if (selected) semantics.glassActivePill else Color.Transparent,
        animationSpec = colorAnimSpec,
        label = "FloatingNavPillColor",
    )
    val pillBorderColor by animateColorAsState(
        targetValue = if (selected) semantics.glassActiveBorder else Color.Transparent,
        animationSpec = colorAnimSpec,
        label = "FloatingNavPillBorder",
    )
    val horizontalPadding by animateDpAsState(
        targetValue = if (selected) 16.dp else 13.dp,
        animationSpec = if (reduceMotion) tween(0) else tween(SnapTokMotion.ENTER_MS - 60, easing = SnapTokMotion.AppleEase),
        label = "FloatingNavItemPad",
    )
    val badgeSummary = when {
        badgeCount > 0 -> if (badgeCount == 1) "1 active download" else "$badgeCount active downloads"
        badgeDot -> "Update available"
        else -> null
    }
    val labelEnter = if (reduceMotion) {
        fadeIn(tween(0))
    } else {
        fadeIn(tween(SnapTokMotion.ENTER_MS - 80, easing = SnapTokMotion.AppleEase)) +
            expandHorizontally(
                animationSpec = tween(SnapTokMotion.ENTER_MS - 40, easing = SnapTokMotion.AppleEase),
                expandFrom = Alignment.Start,
            )
    }
    val labelExit = if (reduceMotion) {
        fadeOut(tween(0))
    } else {
        fadeOut(tween(SnapTokMotion.MICRO_MS, easing = SnapTokMotion.ExitEase)) +
            shrinkHorizontally(
                animationSpec = tween(SnapTokMotion.EXIT_MS - 40, easing = SnapTokMotion.ExitEase),
                shrinkTowards = Alignment.Start,
            )
    }

    Row(
        modifier = Modifier
            .heightIn(min = SnapTokLayout.TouchTarget)
            .widthIn(min = SnapTokLayout.TouchTarget)
            .titaniumPressScale(reduceMotion = reduceMotion)
            .clip(CircleShape)
            .background(pillColor)
            .border(width = 1.dp, color = pillBorderColor, shape = CircleShape)
            .selectable(
                selected = selected,
                onClick = onClick,
                role = Role.Tab,
            )
            .semantics(mergeDescendants = true) {
                if (!selected) {
                    text = AnnotatedString(item.label)
                }
                badgeSummary?.let { stateDescription = it }
            }
            .padding(horizontal = horizontalPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        FloatingNavTabIcon(
            icon = item.icon,
            tint = contentColor,
            badgeCount = badgeCount,
            badgeDot = badgeDot,
            warningColor = semantics.warning,
        )
        AnimatedVisibility(
            visible = selected,
            enter = labelEnter,
            exit = labelExit,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(7.dp))
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FloatingNavTabIcon(
    icon: ImageVector,
    tint: Color,
    badgeCount: Int,
    badgeDot: Boolean,
    warningColor: Color,
) {
    val iconContent: @Composable () -> Unit = {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(21.dp),
            tint = tint,
        )
    }
    when {
        badgeCount > 0 -> BadgedBox(
            badge = {
                Badge(
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary,
                ) {
                    Text(
                        text = badgeCount.coerceAtMost(99).toString(),
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            },
            content = { iconContent() },
        )
        badgeDot -> BadgedBox(
            badge = { Badge(containerColor = warningColor) },
            content = { iconContent() },
        )
        else -> iconContent()
    }
}
