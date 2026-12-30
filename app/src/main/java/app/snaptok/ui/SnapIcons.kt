package app.snaptok.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Small, consistent outline set; avoids shipping a catalogue of unused icons. */
object SnapIcons {
    private fun icon(name: String, data: String, filled: Boolean = false) = ImageVector.Builder(name,24.dp,24.dp,24f,24f)
        .addPath(PathParser().parsePathString(data).toNodes(), fill = if (filled) SolidColor(Color.Black) else null,
            stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()
    val AddCircleOutline = icon("Save", "M12 3 A9 9 0 1 1 11.99 3 M12 8 V16 M8 12 H16")
    val VideoLibrary = icon("Library", "M5 6 H21 V21 H5 Z M2 3 H18 M10 10 L16 13.5 L10 17 Z")
    /** Sliders: filters and per-item options. App settings use [Settings] so the two never look alike. */
    val Tune = icon("Filters", "M4 6 H20 M4 12 H20 M4 18 H20 M8 3 V9 M16 9 V15 M10 15 V21")
    val Settings = icon("Settings", gearPath())
    val CloudDownload = icon("Cloud", "M6 17 A5 5 0 0 1 5 7 A7 7 0 0 1 18 7 A5 5 0 0 1 19 17 M12 10 V21 M8 17 L12 21 L16 17")
    val ContentPaste = icon("Paste", "M8 5 H5 V21 H19 V5 H16 M8 3 H16 V7 H8 Z M8 11 H16 M8 15 H14")
    val HighQuality = icon("Quality", "M3 5 H21 V19 H3 Z M7 9 V15 M11 9 V15 M7 12 H11 M15 9 H18 V15 H15 Z")
    val FolderOpen = icon("Folder", "M3 7 V4 H10 L12 7 H21 V10 M3 10 H22 L19 20 H2 Z")
    val Download = icon("Download", "M12 3 V16 M7 11 L12 16 L17 11 M4 18 V21 H20 V18")
    val ArrowForward = icon("Forward", "M4 12 H20 M14 6 L20 12 L14 18")
    val Search = icon("Search", "M10 3 A7 7 0 1 1 9.99 3 M15 15 L21 21")
    val Close = icon("Close", "M6 6 L18 18 M18 6 L6 18")
    val ArrowDropDown = icon("Expand", "M7 10 L12 15 L17 10")
    val ViewList = icon("List", "M4 5 H7 V8 H4 Z M10 6 H20 M4 11 H7 V14 H4 Z M10 12 H20 M4 17 H7 V20 H4 Z M10 18 H20")
    val GridView = icon("Grid", "M3 3 H10 V10 H3 Z M14 3 H21 V10 H14 Z M3 14 H10 V21 H3 Z M14 14 H21 V21 H14 Z")
    private const val heart = "M12 21 L3.5 12.5 C-2 6 6 0 12 7 C18 0 26 6 20.5 12.5 Z"
    val Favorite = icon("Favourite",heart,true)
    val FavoriteBorder = icon("Favourite",heart)
    val PlayArrow = icon("Play", "M7 4 L20 12 L7 20 Z",true)
    val MoreVert = icon("More", "M12 4 V5 M12 11 V12 M12 18 V19")
    val MusicNote = icon("Audio", "M9 18 V5 L20 3 V16 M9 17 C2 14 2 23 9 20 M20 15 C13 12 13 21 20 18 M9 9 L20 7")
    val VideoFile = icon("Video", "M4 3 H15 L20 8 V21 H4 Z M15 3 V8 H20 M9 11 L16 15 L9 19 Z")
    val Check = icon("Done", "M5 12.5 L9.5 17 L19 7.5")
    val ChevronRight = icon("Next", "M9 6 L15 12 L9 18")
    val ChevronLeft = icon("Back", "M15 6 L9 12 L15 18")
    val Shield = icon("Privacy", "M12 3 L19 6 V11 C19 15.5 16 19.5 12 21 C8 19.5 5 15.5 5 11 V6 Z")
    val Link = icon("Link", "M10 14 A4 4 0 0 0 15.66 14 L18.49 11.17 A4 4 0 0 0 12.83 5.51 L11.5 6.84 M14 10 A4 4 0 0 0 8.34 10 L5.51 12.83 A4 4 0 0 0 11.17 18.49 L12.5 17.16")
    val Share = icon("Share", "M15 8 L19 12 L15 16 M19 12 H9 A4 4 0 0 0 5 16 V18")
    val Info = icon("Info", "M12 3 A9 9 0 1 1 11.99 3 M12 10 V16 M12 7 H12.01")
    val Playlist = icon("Playlist", "M4 6 H16 M4 11 H16 M4 16 H11 M16 13 L21 16 L16 19 Z")
    val Delete = icon("Delete", "M4 7 H20 M9 7 V4 H15 V7 M6 7 L7 20 H17 L18 7 M10 11 V16 M14 11 V16")
    val Edit = icon("Edit", "M4 20 H8 L19 9 L15 5 L4 16 Z M13 7 L17 11")
    val CheckCircle = icon("Selected", "M12 3 A9 9 0 1 1 11.99 3 M8.5 12.2 L11 14.7 L16 9.5")
    val RadioUnchecked = icon("Unselected", "M12 3 A9 9 0 1 1 11.99 3")
    val SelectAll = icon("Select", "M4 5 H9 V10 H4 Z M15 5 H20 V10 H15 Z M4 14 H9 V19 H4 Z M15 16.5 L17 18.5 L20.5 14.5")
    val Sort = icon("Sort", "M4 7 H20 M4 12 H15 M4 17 H10")
    val PhotoLibrary = icon("Photos", "M4 6 H20 V19 H4 Z M8.5 10 A1.5 1.5 0 1 1 8.49 10 M5 17 L10 12.5 L13.5 15.5 L16 13 L19 17")
    val Collections = icon("Collections", "M4 6 H16 V20 L10 16.5 L4 20 Z M8 3 H20 V16")
}

/** Eight-tooth gear outline around a hub ring, generated so it stays on the shared 24-unit stroke grid. */
internal fun gearPath(teeth: Int = 8, outer: Double = 9.6, inner: Double = 7.4, hub: Double = 3.0): String {
    val points = teeth * 4
    val outline = (0 until points).joinToString(" ") { i ->
        val radius = if (i % 4 == 1 || i % 4 == 2) outer else inner
        val angle = 2 * Math.PI * i / points
        val x = 12 + radius * kotlin.math.cos(angle)
        val y = 12 + radius * kotlin.math.sin(angle)
        (if (i == 0) "M" else "L") + String.format(java.util.Locale.US, "%.2f %.2f", x, y)
    }
    val top = String.format(java.util.Locale.US, "%.2f", 12 - hub)
    return "$outline Z M12 $top A$hub $hub 0 1 1 11.99 $top"
}
