package app.snaptok.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradient
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.VectorPath
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadSettings
import app.snaptok.data.StorageSummary
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPolishTest {
    @Test fun settingsRootOpensOneFocusedGroupAtATime() {
        assertEquals(SettingsFocus.MEDIA, SettingsFocus.toggle(SettingsFocus.LOCATION, SettingsFocus.MEDIA))
        assertNull(SettingsFocus.toggle(SettingsFocus.MEDIA, SettingsFocus.MEDIA))
        assertEquals(SettingsFocus.ALERTS, SettingsFocus.toggle(null, SettingsFocus.ALERTS))
    }

    @Test fun collapsedSummaryRowsShowTheCurrentValues() {
        val options = DownloadOptions(destinationLabel = "Folder · Clips", subfolderMode = "platform", qualityHeight = 1080, photoMode = "slideshow")
        assertEquals("Folder · Clips · By platform", saveLocationSummary(options))
        assertEquals("1080p · Photos as slideshow", mediaDefaultsSummary(options))
        assertEquals("Best available · Photos as images", mediaDefaultsSummary(DownloadOptions()))
        assertEquals("Quick options sheet", shareModeSummary("sheet"))
        assertEquals("Instant background save", shareModeSummary("unknown"))

        val settings = DownloadSettings(theme = "amoled", dynamicColor = true, reduceMotion = true)
        assertEquals("AMOLED theme · Wallpaper tint · Reduced motion", appearanceSummary(settings, wallpaperTintAvailable = true))
        assertEquals("AMOLED theme · Reduced motion", appearanceSummary(settings, wallpaperTintAvailable = false))

        assertEquals("On · Progress, completed, failed", notificationSummary(DownloadSettings()))
        assertEquals("On · Failed", notificationSummary(DownloadSettings(showProgress = false, showCompletion = false)))
        assertEquals("Off", notificationSummary(DownloadSettings(notificationsEnabled = false)))

        assertEquals("Checking storage…", storageSummary(null) { "$it B" })
        assertEquals("Saved 10 B · Temporary 2 B · Free 99 B", storageSummary(StorageSummary(10, 2, 99)) { "$it B" })
    }

    @Test fun selectedChoicesInvertToBrandInkWithStrongContrast() {
        val modes = listOf(false to false, true to false, true to true)
        for ((dark, amoled) in modes) {
            val scheme = snapTokColours(dark = dark, amoled = amoled)
            val tokens = selectionTokens(scheme)
            assertTrue("selected label dark=$dark amoled=$amoled", contrast(tokens.selectedContent, tokens.selectedContainer) >= 7f)
            // The selected fill must stand apart from the card it sits on, not just tint it.
            assertTrue("selected fill vs card dark=$dark amoled=$amoled", contrast(tokens.selectedContainer, scheme.surfaceContainer) >= 4.5f)
            assertTrue("unselected outline dark=$dark amoled=$amoled", contrast(tokens.unselectedBorder, scheme.surfaceContainer) >= 3f)
        }
    }

    @Test fun typographyRolesStepDownInMeaningfulSizes() {
        val t = SnapTokTypography
        val headings = listOf(t.headlineLarge, t.headlineMedium, t.headlineSmall, t.titleLarge, t.titleMedium, t.titleSmall).map { it.fontSize.value }
        assertEquals(headings.sortedDescending(), headings)
        assertEquals(headings.size, headings.distinct().size)
        val body = listOf(t.bodyLarge, t.bodyMedium, t.bodySmall).map { it.fontSize.value }
        assertEquals(body.size, body.distinct().size)
        assertEquals(body.sortedDescending(), body)
        val labels = listOf(t.labelLarge, t.labelMedium, t.labelSmall).map { it.fontSize.value }
        assertEquals(labels.sortedDescending(), labels)
        assertTrue("Page titles must clearly outrank group titles", t.headlineLarge.fontSize.value >= t.titleMedium.fontSize.value * 1.5f)
        assertTrue("Detail text stays readable", t.bodySmall.fontSize.value >= 12f)
    }

    @Test fun settingsAndFiltersUseDifferentSymbols() {
        assertNotEquals(SnapIcons.Settings.name, SnapIcons.Tune.name)
        assertEquals("Filters", SnapIcons.Tune.name)
        val gear = (SnapIcons.Settings.root.first() as VectorPath).pathData
        val sliders = (SnapIcons.Tune.root.first() as VectorPath).pathData
        assertNotEquals(sliders, gear)
        assertTrue("Gear outline plus hub ring", gear.size > 30)
        assertTrue(gearPath().startsWith("M") && "NaN" !in gearPath())
    }

    @Test fun progressChaseIsStaticWhenMotionIsReduced() {
        assertEquals(Color.White, (chaseBrush(null, Color.White, Color.Gray, spread = 0.25f) as SolidColor).value)
        assertTrue(chaseBrush(0.5f, Color.White, Color.Gray, spread = 0.25f) is LinearGradient)
        // Stops stay ordered and inside the bar even when the highlight is off either edge.
        chaseBrush(-0.35f, Color.White, Color.Gray, spread = 0.25f)
        chaseBrush(1.35f, Color.White, Color.Gray, spread = 0.25f)
    }

    @Test fun nestedFullScreenThemeKeepsSystemBarsUntilItCloses() {
        val applied = mutableListOf<Boolean>()
        val owner = SystemBarsOwner { applied += it }
        owner.root(dark = false)
        val player = owner.push(dark = true)
        owner.root(dark = false) // Root recomposes while the player is open.
        assertEquals(listOf(false, true), applied)
        val album = owner.push(dark = true)
        owner.pop(player) // Closing the lower layer leaves the top one in charge.
        owner.pop(album)
        assertEquals(false, applied.last())
        owner.pop(album) // A repeated dispose is ignored.
        assertEquals(5, applied.size)
    }

    private fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
    }
}
