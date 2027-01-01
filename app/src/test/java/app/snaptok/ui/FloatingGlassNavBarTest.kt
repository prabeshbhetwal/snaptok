package app.snaptok.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingGlassNavBarTest {
    @Test fun downwardScrollTucksOnlyAfterPassingThreshold() {
        val state = FloatingNavScrollState(tuckThresholdPx = 56f, revealThresholdPx = 32f)

        assertFalse(state.isHidden)
        state.onVerticalScroll(consumedY = -20f)
        assertFalse("Small downward nudge should not tuck", state.isHidden)

        state.onVerticalScroll(consumedY = -35f)
        assertFalse("Cumulative 55px is still below 56px threshold", state.isHidden)

        state.onVerticalScroll(consumedY = -1f)
        assertTrue("Reaching 56px downward scroll should tuck", state.isHidden)
    }

    @Test fun upwardScrollRevealsAfterPassingRevealThreshold() {
        val state = FloatingNavScrollState(tuckThresholdPx = 56f, revealThresholdPx = 32f)
        state.onVerticalScroll(consumedY = -80f)
        assertTrue(state.isHidden)

        state.onVerticalScroll(consumedY = 20f)
        assertTrue("Small upward jitter should not reveal", state.isHidden)

        state.onVerticalScroll(consumedY = 12f)
        assertFalse("Reaching 32px upward scroll should reveal", state.isHidden)
    }

    @Test fun directionReversalResetsOppositeAccumulation() {
        val state = FloatingNavScrollState(tuckThresholdPx = 56f, revealThresholdPx = 32f)

        state.onVerticalScroll(consumedY = -40f)
        state.onVerticalScroll(consumedY = 5f)
        state.onVerticalScroll(consumedY = -40f)
        assertFalse("Direction reversal should have reset the earlier 40px downward delta", state.isHidden)

        state.onVerticalScroll(consumedY = -16f)
        assertTrue(state.isHidden)
    }

    @Test fun unscrollableContentNeverTucksAndTopPullReveals() {
        val state = FloatingNavScrollState(tuckThresholdPx = 56f, revealThresholdPx = 32f)

        state.onVerticalScroll(consumedY = 0f, availableY = -200f)
        assertFalse("Unconsumed downward drag on a short screen must not tuck", state.isHidden)

        state.onVerticalScroll(consumedY = -80f)
        assertTrue(state.isHidden)

        state.onVerticalScroll(consumedY = 0f, availableY = 12f)
        assertFalse("Pulling at the top edge should reveal immediately", state.isHidden)
    }

    @Test fun explicitShowRestoresVisibilityAndClearsAccumulatedDelta() {
        val state = FloatingNavScrollState(tuckThresholdPx = 56f, revealThresholdPx = 32f)
        state.onVerticalScroll(consumedY = -80f)
        assertTrue(state.isHidden)

        state.show()
        assertFalse(state.isHidden)

        state.onVerticalScroll(consumedY = -30f)
        assertFalse("Fresh downward delta after show() should start from zero", state.isHidden)
    }

    @Test fun glassMaterialTokensStayTranslucentWithOpaqueFallbackAcrossThemes() {
        val modes = listOf(
            snapTokSemanticColors(dark = false, amoled = false),
            snapTokSemanticColors(dark = true, amoled = false),
            snapTokSemanticColors(dark = true, amoled = true),
        )
        modes.forEach { semantics ->
            assertTrue("Live glass tint should be translucent", semantics.glassTint.alpha in 0.5f..0.75f)
            assertTrue("Fallback tint should be more opaque than live blur tint", semantics.glassFallback.alpha > semantics.glassTint.alpha)
            assertTrue("Active pill tint should be subtle glass highlight", semantics.glassActivePill.alpha in 0.05f..0.3f)
            assertTrue("Specular top rim should be visible", semantics.glassHighlight.alpha > 0.15f)
        }
    }
}
