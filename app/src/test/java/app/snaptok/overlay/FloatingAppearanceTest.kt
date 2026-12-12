package app.snaptok.overlay
import org.junit.Assert.*
import org.junit.Test
class FloatingAppearanceTest {
    @Test fun invalidPreferencesRemainVisibleAndTappable() {
        assertEquals(48, FloatingSaveService.buttonSize(0))
        assertEquals(80, FloatingSaveService.buttonSize(999))
        assertEquals(.25f, FloatingSaveService.opacity(-1f), 0f)
        assertEquals(1f, FloatingSaveService.opacity(2f), 0f)
        assertEquals(.45f, FloatingSaveService.opacity(Float.NaN), 0f)
    }

    @Test fun buttonSizeLabelsUsePlainLanguageWithoutDpUnits() {
        assertEquals("Compact", floatingButtonSizeLabel(48))
        assertEquals("Small", floatingButtonSizeLabel(52))
        assertEquals("Medium", floatingButtonSizeLabel(56))
        assertEquals("Large", floatingButtonSizeLabel(64))
        assertEquals("Extra large", floatingButtonSizeLabel(80))
        listOf(48, 52, 56, 64, 80).forEach { size ->
            assertFalse(floatingButtonSizeLabel(size).contains("dp", ignoreCase = true))
        }
    }

    @Test fun idleOpacityEnforcesVisibilityFloorForLightAndDarkContrast() {
        assertEquals(.45f, FloatingSaveService.idleOpacity(.25f), 0.001f)
        assertEquals(.45f, FloatingSaveService.idleOpacity(-1f), 0.001f)
        assertEquals(.45f, FloatingSaveService.idleOpacity(Float.NaN), 0.001f)
        assertEquals(.65f, FloatingSaveService.idleOpacity(1f), 0.001f)
    }
}
