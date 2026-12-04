package app.snaptok.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapTokContrastTest {
    @Test fun normalTextRolesMeetMinimumContrastInBothThemes() {
        for (dark in listOf(false, true)) {
            val palette = snapTokColours(dark)
            val roles = mapOf(
                "background" to (palette.onBackground to palette.background),
                "surface" to (palette.onSurface to palette.surface),
                "surface variant" to (palette.onSurfaceVariant to palette.surfaceVariant),
                "surface container" to (palette.onSurfaceVariant to palette.surfaceContainer),
                "primary" to (palette.onPrimary to palette.primary),
                "primary container" to (palette.onPrimaryContainer to palette.primaryContainer),
                "secondary" to (palette.onSecondary to palette.secondary),
                "secondary container" to (palette.onSecondaryContainer to palette.secondaryContainer),
                "tertiary" to (palette.onTertiary to palette.tertiary),
                "tertiary container" to (palette.onTertiaryContainer to palette.tertiaryContainer),
                "error" to (palette.onError to palette.error),
                "error on surface" to (palette.error to palette.surface),
                "error on card" to (palette.error to palette.surfaceContainerHighest),
                "primary on card" to (palette.primary to palette.surfaceContainerHighest),
                "tertiary on card" to (palette.tertiary to palette.surfaceContainerHighest),
                "onSurfaceVariant on card" to (palette.onSurfaceVariant to palette.surfaceContainerHighest),
                "error container" to (palette.onErrorContainer to palette.errorContainer),
                "inverse surface" to (palette.inverseOnSurface to palette.inverseSurface)
            )
            for ((role, colors) in roles) {
                val contrast = contrast(colors.first, colors.second)
                assertTrue("dark=$dark, $role contrast=$contrast", contrast >= 4.5f)
            }
        }
        val darkScheme = snapTokColours(true)
        assertTrue(contrast(darkScheme.primary, Color.Black) >= 4.5f)
        assertTrue(contrast(darkScheme.error, Color.Black) >= 4.5f)
        assertTrue(contrast(Color(0xFFB9F6CA), Color(0xFF21302B)) >= 4.5f)
    }

    private fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
    }
}
