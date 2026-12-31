package app.snaptok.ui

import android.app.Activity
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

enum class WindowWidthClass { Compact, Medium, Expanded }

data class WindowLayoutInfo(
    val widthClass: WindowWidthClass,
    val isCompactHeight: Boolean,
    val widthDp: Dp,
    val heightDp: Dp,
) {
    val useRail: Boolean get() = widthClass != WindowWidthClass.Compact
    val isExpanded: Boolean get() = widthClass == WindowWidthClass.Expanded
}

fun windowLayoutInfo(maxWidth: Dp, maxHeight: Dp): WindowLayoutInfo {
    val widthClass = when {
        maxWidth >= 840.dp -> WindowWidthClass.Expanded
        maxWidth >= 600.dp -> WindowWidthClass.Medium
        else -> WindowWidthClass.Compact
    }
    return WindowLayoutInfo(
        widthClass = widthClass,
        isCompactHeight = maxHeight < 480.dp,
        widthDp = maxWidth,
        heightDp = maxHeight,
    )
}

internal object SnapTokLayout {
    val PagePadding = 20.dp
    val SectionGap = 20.dp
    val GroupGap = 12.dp
    val ItemGap = 8.dp
    val TouchTarget = 48.dp
    val BottomClearance = 56.dp
    val FloatingNavHeight = 58.dp
    val FloatingNavBottomMargin = 12.dp
    val FloatingNavClearance = 96.dp
    val MaxContentWidth = 640.dp
    val ReadingWidth = 680.dp
    val InspectorWidth = 392.dp
    val SettingsRailWidth = 288.dp
    val GridMinTileWidth = 164.dp
    val CardBorder = 0.75.dp
}

/** Semantic status accents kept strictly out of primary chrome (Titanium Monochrome). */
data class SnapTokSemanticColors(
    val success: Color,
    val warning: Color,
    val hairline: Color,
    val capsule: Color,
    val dock: Color,
    val glassTint: Color = dock,
    val glassFallback: Color = capsule,
    val glassHighlight: Color = hairline,
    val glassBorder: Color = hairline,
    val glassActivePill: Color = hairline,
    val glassActiveBorder: Color = hairline,
)

private val DarkSemantic = SnapTokSemanticColors(
    success = Color(0xFF34D399),
    warning = Color(0xFFF59E0B),
    hairline = Color(0x17FFFFFF),
    capsule = Color(0xEB16161C),
    dock = Color(0xDB121216),
    glassTint = Color(0x9E16161C),
    glassFallback = Color(0xE016161C),
    glassHighlight = Color(0x38FFFFFF),
    glassBorder = Color(0x14FFFFFF),
    glassActivePill = Color(0x24FFFFFF),
    glassActiveBorder = Color(0x36FFFFFF),
)

private val AmoledSemantic = SnapTokSemanticColors(
    success = Color(0xFF34D399),
    warning = Color(0xFFF59E0B),
    hairline = Color(0x1AFFFFFF),
    capsule = Color(0xF2101014),
    dock = Color(0xE60C0C0F),
    glassTint = Color(0xA80E0E12),
    glassFallback = Color(0xE80E0E12),
    glassHighlight = Color(0x33FFFFFF),
    glassBorder = Color(0x14FFFFFF),
    glassActivePill = Color(0x22FFFFFF),
    glassActiveBorder = Color(0x33FFFFFF),
)

private val LightSemantic = SnapTokSemanticColors(
    success = Color(0xFF065F46),
    warning = Color(0xFF92400E),
    hairline = Color(0x170B0B0D),
    capsule = Color(0xF0FFFFFF),
    dock = Color(0xE6FFFFFF),
    glassTint = Color(0xADFFFFFF),
    glassFallback = Color(0xEBFFFFFF),
    glassHighlight = Color(0xEBFFFFFF),
    glassBorder = Color(0x1F0B0B0D),
    glassActivePill = Color(0x170B0B0D),
    glassActiveBorder = Color(0x170B0B0D),
)

internal fun snapTokSemanticColors(dark: Boolean, amoled: Boolean = false): SnapTokSemanticColors = when {
    !dark -> LightSemantic
    amoled -> AmoledSemantic
    else -> DarkSemantic
}

internal val LocalSnapTokSemanticColors = staticCompositionLocalOf { DarkSemantic }
internal val LocalEffectiveReduceMotion = staticCompositionLocalOf { false }

@Composable
internal fun rememberSystemReduceMotion(): Boolean {
    val context = LocalContext.current
    fun read(): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)
    var reduced by remember(context) { mutableStateOf(read()) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = read()
            }
        }
        runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer,
            )
        }
        onDispose { runCatching { resolver.unregisterContentObserver(observer) } }
    }
    return reduced
}

/** Titanium Monochrome Dark (Default flagship identity). */
private val titaniumDark = darkColorScheme(
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF060608),
    primaryContainer = Color(0xFF1F1F26),
    onPrimaryContainer = Color(0xFFF5F5F7),
    secondary = Color(0xFFD6D8E0),
    onSecondary = Color(0xFF0D0D11),
    secondaryContainer = Color(0xFF1C1C23),
    onSecondaryContainer = Color(0xFFE8E9EE),
    tertiary = Color(0xFF34D399),
    onTertiary = Color(0xFF042016),
    tertiaryContainer = Color(0xFF0F2D22),
    onTertiaryContainer = Color(0xFFA7F3D0),
    background = Color(0xFF060608),
    onBackground = Color(0xFFF5F5F7),
    surface = Color(0xFF060608),
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF1A1A20),
    onSurfaceVariant = Color(0xFFA4A6B0),
    surfaceContainerLowest = Color(0xFF060608),
    surfaceContainerLow = Color(0xFF0D0D10),
    surfaceContainer = Color(0xFF111115),
    surfaceContainerHigh = Color(0xFF1A1A20),
    surfaceContainerHighest = Color(0xFF23232B),
    outline = Color(0xFF6E707D),
    outlineVariant = Color(0xFF343540),
    error = Color(0xFFF87171),
    onError = Color(0xFF2B0707),
    errorContainer = Color(0xFF3B1315),
    onErrorContainer = Color(0xFFFECACA),
    inverseSurface = Color(0xFFF5F5F7),
    inverseOnSurface = Color(0xFF0B0B0D),
    inversePrimary = Color(0xFF0B0B0D),
)

/** Titanium Monochrome AMOLED (True OLED #000000 canvas). */
private val titaniumAmoled = titaniumDark.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    onPrimary = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF070709),
    surfaceContainer = Color(0xFF0C0C0F),
    surfaceContainerHigh = Color(0xFF16161B),
    surfaceContainerHighest = Color(0xFF202027),
    surfaceVariant = Color(0xFF16161B),
    outlineVariant = Color(0xFF22222B),
)

/** Titanium Monochrome Light (Cool gallery alabaster + carbon ink CTA). */
private val titaniumLight = lightColorScheme(
    primary = Color(0xFF0B0B0D),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE9E9EF),
    onPrimaryContainer = Color(0xFF0B0B0D),
    secondary = Color(0xFF3C3E46),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEAEAEF),
    onSecondaryContainer = Color(0xFF1A1B1F),
    tertiary = Color(0xFF065F46),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD1FAE5),
    onTertiaryContainer = Color(0xFF064E3B),
    background = Color(0xFFF8F8FA),
    onBackground = Color(0xFF0B0B0D),
    surface = Color(0xFFF8F8FA),
    onSurface = Color(0xFF0B0B0D),
    surfaceVariant = Color(0xFFEFEFF3),
    onSurfaceVariant = Color(0xFF53555F),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F3F7),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEFEFF3),
    surfaceContainerHighest = Color(0xFFE5E5EB),
    outline = Color(0xFF70727E),
    outlineVariant = Color(0xFFDFDFE7),
    error = Color(0xFFB91C1C),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    inverseSurface = Color(0xFF141418),
    inverseOnSurface = Color(0xFFF5F5F7),
    inversePrimary = Color(0xFFFFFFFF),
)

/** One sans family with distinct steps per role: page title 28, section 20, group 16, row 14, body 16/14/13, labels 14/12/11. Em line heights keep 200% scaling readable. */
private fun role(size: Float, weight: FontWeight, lineHeight: Float, tracking: Float = 0f) = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = lineHeight.em,
    letterSpacing = tracking.sp,
    fontFeatureSettings = "tnum",
)

internal val SnapTokTypography = Typography(
    displayLarge = role(36f, FontWeight.SemiBold, 1.15f, -0.9f),
    displayMedium = role(32f, FontWeight.SemiBold, 1.15f, -0.8f),
    displaySmall = role(30f, FontWeight.SemiBold, 1.18f, -0.7f),
    headlineLarge = role(28f, FontWeight.SemiBold, 1.2f, -0.6f),
    headlineMedium = role(24f, FontWeight.SemiBold, 1.22f, -0.4f),
    headlineSmall = role(20f, FontWeight.SemiBold, 1.28f, -0.2f),
    titleLarge = role(18f, FontWeight.SemiBold, 1.33f, -0.1f),
    titleMedium = role(16f, FontWeight.SemiBold, 1.38f, -0.1f),
    titleSmall = role(14f, FontWeight.SemiBold, 1.42f),
    bodyLarge = role(16f, FontWeight.Normal, 1.45f),
    bodyMedium = role(14f, FontWeight.Normal, 1.45f),
    bodySmall = role(13f, FontWeight.Normal, 1.42f, 0.1f),
    labelLarge = role(14f, FontWeight.SemiBold, 1.3f),
    labelMedium = role(12f, FontWeight.SemiBold, 1.35f, 0.15f),
    labelSmall = role(11f, FontWeight.Medium, 1.35f, 0.2f),
)

internal val SnapTokShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

internal fun snapTokColours(dark: Boolean, amoled: Boolean = false): ColorScheme = when {
    !dark -> titaniumLight
    amoled -> titaniumAmoled
    else -> titaniumDark
}

/**
 * Decides who styles the system bar icons. The activity's root theme owns them unless a nested
 * full-screen theme (player, album) is showing; then the nested theme wins until it leaves, even if
 * the root recomposes underneath it.
 */
internal class SystemBarsOwner(private val apply: (dark: Boolean) -> Unit) {
    class Entry(var dark: Boolean)

    private var rootDark: Boolean? = null
    private val nested = ArrayList<Entry>()

    fun root(dark: Boolean) {
        rootDark = dark
        if (nested.isEmpty()) apply(dark)
    }

    fun push(dark: Boolean): Entry = Entry(dark).also {
        nested += it
        apply(dark)
    }

    fun update(entry: Entry, dark: Boolean) {
        entry.dark = dark
        if (nested.lastOrNull() === entry) apply(dark)
    }

    fun pop(entry: Entry) {
        if (!nested.remove(entry)) return
        (nested.lastOrNull()?.dark ?: rootDark)?.let(apply)
    }
}

private val LocalSystemBarsOwner = staticCompositionLocalOf<SystemBarsOwner?> { null }

private fun Activity.applySystemBars(dark: Boolean) {
    WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = !dark
        isAppearanceLightNavigationBars = !dark
    }
}

@Composable
private fun rememberSystemBars(dark: Boolean): SystemBarsOwner? {
    val activity = LocalActivity.current ?: return null
    val outer = LocalSystemBarsOwner.current
    if (outer == null) {
        val owner = remember(activity) { SystemBarsOwner { activity.applySystemBars(it) } }
        SideEffect { owner.root(dark) }
        return owner
    }
    val latestDark by rememberUpdatedState(dark)
    val entry = remember(outer) { arrayOfNulls<SystemBarsOwner.Entry>(1) }
    DisposableEffect(outer) {
        entry[0] = outer.push(latestDark)
        onDispose {
            entry[0]?.let(outer::pop)
            entry[0] = null
        }
    }
    SideEffect { entry[0]?.let { outer.update(it, dark) } }
    return outer
}

@Composable
fun SnapTokTheme(
    mode: String = "dark",
    dynamicColor: Boolean = false,
    reduceMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val amoled = mode == "amoled"
    val dark = amoled || mode == "dark" || (mode == "system" && isSystemInDarkTheme())
    val context = LocalContext.current
    val scheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val dynamic = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        if (amoled) dynamic.copy(background = Color.Black, surface = Color.Black) else dynamic
    } else {
        snapTokColours(dark = dark, amoled = amoled)
    }
    val baseSemantics = snapTokSemanticColors(dark = dark, amoled = amoled)
    val semantics = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        baseSemantics.copy(
            hairline = scheme.outlineVariant.copy(alpha = 0.55f),
            capsule = scheme.surfaceContainerHigh.copy(alpha = 0.94f),
            dock = scheme.surfaceContainer.copy(alpha = 0.92f),
            glassTint = scheme.surfaceContainer.copy(alpha = if (dark) 0.64f else 0.70f),
            glassFallback = scheme.surfaceContainerHigh.copy(alpha = 0.92f),
            glassHighlight = if (dark) scheme.onSurface.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.90f),
            glassBorder = scheme.outlineVariant.copy(alpha = 0.45f),
            glassActivePill = scheme.primary.copy(alpha = if (dark) 0.18f else 0.12f),
            glassActiveBorder = scheme.primary.copy(alpha = if (dark) 0.28f else 0.18f),
        )
    } else {
        baseSemantics
    }
    val systemReduceMotion = rememberSystemReduceMotion()
    val systemBars = rememberSystemBars(dark)
    CompositionLocalProvider(
        LocalSystemBarsOwner provides systemBars,
        LocalSnapTokSemanticColors provides semantics,
        LocalEffectiveReduceMotion provides (reduceMotion || systemReduceMotion),
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = SnapTokTypography,
            shapes = SnapTokShapes,
            content = content,
        )
    }
}
