package app.snaptok.overlay

import android.app.Application
import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FloatingAppearanceTest {
    @Test fun overlayBoundsHonorSideAndBottomInsets() {
        assertEquals(Rect(64, 32, 768, 320), insetOverlayBounds(800, 480, 56, 24, 24, 152, 8))
        assertEquals(Rect(8, 32, 792, 448), insetOverlayBounds(800, 480, 0, 24, 0, 24, 8))
    }

    @Test fun overlayBoundsRemainOrderedWhenInsetsExhaustTheAvailableHeight() {
        assertEquals(Rect(8, 32, 112, 32), insetOverlayBounds(120, 48, 0, 24, 0, 48, 8))
    }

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
