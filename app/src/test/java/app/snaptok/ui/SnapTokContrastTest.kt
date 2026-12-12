package app.snaptok.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import app.snaptok.overlay.FloatingButton
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapTokContrastTest {
    @Test fun normalTextRolesMeetMinimumContrastAcrossLightDarkAndAmoled() {
        val modes = listOf(
            Triple("light", false, false),
            Triple("dark", true, false),
            Triple("amoled", true, true),
        )
        for ((mode, dark, amoled) in modes) {
            val palette = snapTokColours(dark = dark, amoled = amoled)
            val semantics = snapTokSemanticColors(dark = dark, amoled = amoled)
            val roles = mapOf(
                "background" to (palette.onBackground to palette.background),
                "surface" to (palette.onSurface to palette.surface),
                "surface variant" to (palette.onSurfaceVariant to palette.surfaceVariant),
                "surface container" to (palette.onSurfaceVariant to palette.surfaceContainer),
                "surface container low" to (palette.onSurfaceVariant to palette.surfaceContainerLow),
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
                "inverse surface" to (palette.inverseOnSurface to palette.inverseSurface),
                "semantic success on surface" to (semantics.success to palette.surface),
                "semantic success on card" to (semantics.success to palette.surfaceContainerHighest),
                "semantic warning on surface" to (semantics.warning to palette.surface),
                "semantic warning on card" to (semantics.warning to palette.surfaceContainerHighest),
            )
            for ((role, colors) in roles) {
                val contrast = contrast(colors.first, colors.second)
                assertTrue("mode=$mode, $role contrast=$contrast", contrast >= 4.5f)
            }
            // WCAG 1.4.11 Non-text UI control contrast >= 3.0:1 for outlines & borders.
            assertTrue(
                "mode=$mode, outline on background contrast=${contrast(palette.outline, palette.background)}",
                contrast(palette.outline, palette.background) >= 3.0f,
            )
            assertTrue(
                "mode=$mode, outline on surfaceContainer contrast=${contrast(palette.outline, palette.surfaceContainer)}",
                contrast(palette.outline, palette.surfaceContainer) >= 3.0f,
            )
            assertTrue(
                "mode=$mode, outline on surfaceContainerHighest contrast=${contrast(palette.outline, palette.surfaceContainerHighest)}",
                contrast(palette.outline, palette.surfaceContainerHighest) >= 3.0f,
            )
        }
        val amoledScheme = snapTokColours(dark = true, amoled = true)
        assertTrue(contrast(amoledScheme.primary, Color.Black) >= 4.5f)
        assertTrue(contrast(amoledScheme.error, Color.Black) >= 4.5f)
        assertTrue(contrast(amoledScheme.tertiary, Color.Black) >= 4.5f)

        // Dual-contrast FloatingButton shutter tokens meet WCAG 1.4.11 & AA on both pure white and pure black apps.
        assertTrue(contrast(Color(FloatingButton.PILL_FILL), Color.White) >= 3.0f)
        assertTrue(contrast(Color(FloatingButton.PILL_HALO), Color.Black) >= 3.0f)
        assertTrue(contrast(Color(FloatingButton.PILL_ICON), Color(FloatingButton.PILL_FILL)) >= 4.5f)
        assertTrue(contrast(Color(FloatingButton.PROGRESS_ARC), Color(FloatingButton.PILL_FILL)) >= 3.0f)
        assertTrue(contrast(Color(FloatingButton.FLOATING_SUCCESS_FG), Color(FloatingButton.FLOATING_SUCCESS_BG)) >= 4.5f)
        assertTrue(contrast(Color.White, Color(FloatingButton.BADGE_ERROR)) >= 4.5f)
        assertTrue(contrast(Color.White, Color(FloatingButton.BADGE_COUNT)) >= 4.5f)
    }

    @Test fun typographyEnforcesTabularNumeralsAndWindowBreakpointsClassifyCleanly() {
        val styles = listOf(
            SnapTokTypography.displayLarge,
            SnapTokTypography.displayMedium,
            SnapTokTypography.displaySmall,
            SnapTokTypography.headlineLarge,
            SnapTokTypography.headlineMedium,
            SnapTokTypography.headlineSmall,
            SnapTokTypography.titleLarge,
            SnapTokTypography.titleMedium,
            SnapTokTypography.titleSmall,
            SnapTokTypography.bodyLarge,
            SnapTokTypography.bodyMedium,
            SnapTokTypography.bodySmall,
            SnapTokTypography.labelLarge,
            SnapTokTypography.labelMedium,
            SnapTokTypography.labelSmall,
        )
        styles.forEach { style ->
            assertEquals("tnum", style.fontFeatureSettings)
            assertTrue("Expected proportional em lineHeight for 200% font scaling", style.lineHeight.isEm)
        }

        val phonePortrait = windowLayoutInfo(390.dp, 844.dp)
        assertEquals(WindowWidthClass.Compact, phonePortrait.widthClass)
        assertFalse(phonePortrait.useRail)
        assertFalse(phonePortrait.isCompactHeight)

        val phoneLandscape = windowLayoutInfo(800.dp, 360.dp)
        assertEquals(WindowWidthClass.Medium, phoneLandscape.widthClass)
        assertTrue(phoneLandscape.useRail)
        assertTrue(phoneLandscape.isCompactHeight)

        val tabletLandscape = windowLayoutInfo(1280.dp, 800.dp)
        assertEquals(WindowWidthClass.Expanded, tabletLandscape.widthClass)
        assertTrue(tabletLandscape.isExpanded)
        assertFalse(tabletLandscape.isCompactHeight)
    }

    private fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
    }
}
