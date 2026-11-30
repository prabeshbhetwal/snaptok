package app.snaptok.ui

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.activity.compose.LocalActivity
import androidx.core.view.WindowCompat
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal object SnapTokLayout {
    val PagePadding = 24.dp
    val SectionGap = 16.dp
    val ItemGap = 8.dp
    val TouchTarget = 48.dp
}

private val colours = darkColorScheme(
    primary = Color(0xFFB9F6CA), onPrimary = Color(0xFF10291B),
    secondary = Color(0xFFC3D5BE), onSecondary = Color(0xFF263727),
    secondaryContainer = Color(0xFF234333), onSecondaryContainer = Color(0xFFD5FADF),
    primaryContainer = Color(0xFF234333), onPrimaryContainer = Color(0xFFD5FADF),
    tertiary = Color(0xFFE9C497), onTertiary = Color(0xFF392509),
    tertiaryContainer = Color(0xFF48351B), onTertiaryContainer = Color(0xFFF3D0A5),
    background = Color(0xFF101A18), onBackground = Color(0xFFF1F3E9),
    surface = Color(0xFF101A18), onSurface = Color(0xFFF1F3E9),
    surfaceVariant = Color(0xFF21302B), onSurfaceVariant = Color(0xFFBAC9BF),
    surfaceContainer = Color(0xFF1B2822), surfaceContainerHigh = Color(0xFF21302B),
    surfaceContainerHighest = Color(0xFF293A32), surfaceContainerLow = Color(0xFF17221E),
    outline = Color(0xFF6F8377), outlineVariant = Color(0xFF46584C),
    error = Color(0xFFFFB4A9), onError = Color(0xFF561E17),
    errorContainer = Color(0xFF63312B), onErrorContainer = Color(0xFFFFDAD4),
    inverseSurface = Color(0xFFE1ECE3), inverseOnSurface = Color(0xFF2C352F), inversePrimary = Color(0xFF226344)
)
private val lightColours = lightColorScheme(
    primary = Color(0xFF226344), onPrimary = Color.White,
    secondary = Color(0xFF4C624F), onSecondary = Color.White,
    primaryContainer = Color(0xFFCDEED7), onPrimaryContainer = Color(0xFF10291B),
    secondaryContainer = Color(0xFFE5EDCB), onSecondaryContainer = Color(0xFF23301B),
    tertiary = Color(0xFF785A36), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF6E4C9), onTertiaryContainer = Color(0xFF4E3518),
    background = Color(0xFFF7F8F3), onBackground = Color(0xFF19221D),
    surface = Color(0xFFF7F8F3), onSurface = Color(0xFF19221D),
    surfaceContainer = Color(0xFFEEF1E9), surfaceContainerLow = Color(0xFFF2F5EF),
    surfaceContainerHigh = Color(0xFFE6ECE2), surfaceContainerHighest = Color(0xFFDDE5D9),
    surfaceVariant = Color(0xFFE0E9DD), onSurfaceVariant = Color(0xFF49584B),
    outline = Color(0xFF6C7D6C), outlineVariant = Color(0xFFB7C5B7),
    error = Color(0xFFA3362A), onError = Color.White,
    errorContainer = Color(0xFFFFDBD3), onErrorContainer = Color(0xFF651B16),
    inverseSurface = Color(0xFF2C352F), inverseOnSurface = Color(0xFFEFF4EA), inversePrimary = Color(0xFFB9F6CA)
)
internal fun snapTokColours(dark: Boolean): ColorScheme = if (dark) colours else lightColours

@Composable fun SnapTokTheme(mode: String = "system", content: @Composable () -> Unit) {
    val dark = mode == "dark" || (mode == "system" && isSystemInDarkTheme())
    val activity = LocalActivity.current
    SideEffect { activity?.window?.let { window -> WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark
    } } }
    MaterialTheme(colorScheme = snapTokColours(dark), content = content)
}
