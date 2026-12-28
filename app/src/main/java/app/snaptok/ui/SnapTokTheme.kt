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
)

private val DarkSemantic = SnapTokSemanticColors(
    success = Color(0xFF34D399),
    warning = Color(0xFFF59E0B),
    hairline = Color(0x17FFFFFF),
    capsule = Color(0xEB16161C),
    dock = Color(0xDB121216),
)

private val AmoledSemantic = SnapTokSemanticColors(
    success = Color(0xFF34D399),
    warning = Color(0xFFF59E0B),
    hairline = Color(0x1AFFFFFF),
    capsule = Color(0xF2101014),
    dock = Color(0xE60C0C0F),
)

private val LightSemantic = SnapTokSemanticColors(
    success = Color(0xFF065F46),
    warning = Color(0xFF92400E),
    hairline = Color(0x170B0B0D),
    capsule = Color(0xF0FFFFFF),
    dock = Color(0xE6FFFFFF),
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

/** Tim Gabe Level-4 Typography: single clean sans family, 4 sizes (26, 16, 14, 12), proportional em line heights for 200% scaling. */
internal val SnapTokTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 1.2.em,
        letterSpacing = (-0.65).sp,
        fontFeatureSettings = "tnum",
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 1.2.em,
        letterSpacing = (-0.65).sp,
        fontFeatureSettings = "tnum",
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 1.2.em,
        letterSpacing = (-0.65).sp,
        fontFeatureSettings = "tnum",
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 1.2.em,
        letterSpacing = (-0.65).sp,
        fontFeatureSettings = "tnum",
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 1.2.em,
        letterSpacing = (-0.65).sp,
        fontFeatureSettings = "tnum",
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 1.38.em,
        letterSpacing = (-0.16).sp,
        fontFeatureSettings = "tnum",
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 1.38.em,
        letterSpacing = (-0.16).sp,
        fontFeatureSettings = "tnum",
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 1.38.em,
        letterSpacing = (-0.16).sp,
        fontFeatureSettings = "tnum",
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 1.42.em,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 1.42.em,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 1.42.em,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 1.42.em,
        letterSpacing = 0.1.sp,
        fontFeatureSettings = "tnum",
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 1.3.em,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 1.35.em,
        letterSpacing = 0.15.sp,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 1.35.em,
        letterSpacing = 0.15.sp,
        fontFeatureSettings = "tnum",
    ),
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

private val LocalSystemBarsDark = staticCompositionLocalOf<Boolean?> { null }

private fun Activity.applySystemBars(dark: Boolean) {
    WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = !dark
        isAppearanceLightNavigationBars = !dark
    }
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
        )
    } else {
        baseSemantics
    }
    val systemReduceMotion = rememberSystemReduceMotion()
    val activity = LocalActivity.current
    // The player and album nest a dark theme over the app's own; hand the bars back when they close.
    val outerDark by rememberUpdatedState(LocalSystemBarsDark.current)
    SideEffect { activity?.applySystemBars(dark) }
    DisposableEffect(activity) {
        onDispose { outerDark?.let { activity?.applySystemBars(it) } }
    }
    CompositionLocalProvider(
        LocalSystemBarsDark provides dark,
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
