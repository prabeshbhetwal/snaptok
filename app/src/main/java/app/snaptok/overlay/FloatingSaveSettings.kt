package app.snaptok.overlay

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.Icon as AndroidIcon
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.R
import app.snaptok.ui.LocalSnapTokSemanticColors
import app.snaptok.ui.SnapIcons
import app.snaptok.ui.SnapTokLayout
import app.snaptok.ui.TitaniumHairline
import app.snaptok.ui.TitaniumPillSlider
import kotlin.math.roundToInt

internal fun floatingButtonSizeLabel(size: Int): String = when {
    size <= 50 -> "Compact"
    size <= 54 -> "Small"
    size <= 60 -> "Medium"
    size <= 68 -> "Large"
    else -> "Extra large"
}

internal fun requestAddQuickSaveTile(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val statusBar = context.getSystemService(StatusBarManager::class.java)
        if (statusBar != null) {
            runCatching {
                statusBar.requestAddTileService(
                    ComponentName(context, SnapTokQuickSaveTileService::class.java),
                    context.getString(R.string.qs_tile_save_link_label),
                    AndroidIcon.createWithResource(context, R.drawable.ic_download),
                    context.mainExecutor,
                ) { result ->
                    val message = when (result) {
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Added “Save link” to Quick Settings."
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "“Save link” is already in Quick Settings."
                        else -> null
                    }
                    if (message != null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
                return
            }
        }
    }
    Toast.makeText(
        context,
        "Swipe down Quick Settings, tap Edit, and drag “Save link” into your active tiles.",
        Toast.LENGTH_LONG,
    ).show()
}

@Composable
fun FloatingSaveSummarySection(onCustomise: () -> Unit) {
    val context = LocalContext.current
    val serviceIntent = remember { Intent(context, FloatingSaveService::class.java) }
    val prefs = remember { context.getSharedPreferences(FloatingSaveService.PREFS, Context.MODE_PRIVATE) }
    val active by FloatingSaveService.active.collectAsStateWithLifecycle()
    var size by remember { mutableIntStateOf(FloatingSaveService.buttonSize(prefs.getInt("size", 56))) }
    var opacity by remember { mutableFloatStateOf(FloatingSaveService.opacity(prefs.getFloat("opacity", .75f))) }
    var oneTapEnabled by remember { mutableStateOf(prefs.getBoolean(CurrentPostRules.MODE, false)) }

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            size = FloatingSaveService.buttonSize(prefs.getInt("size", 56))
            opacity = FloatingSaveService.opacity(prefs.getFloat("opacity", .75f))
            oneTapEnabled = prefs.getBoolean(CurrentPostRules.MODE, false)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun start() {
        try {
            ContextCompat.startForegroundService(context, Intent(context, FloatingSaveService::class.java))
        } catch (_: Exception) {
            Toast.makeText(context, "Could not start the Floating Save button. Please try again.", Toast.LENGTH_LONG).show()
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(context)) start()
        else Toast.makeText(context, "Allow Appear on top to use the Floating Save button.", Toast.LENGTH_LONG).show()
    }

    val toggleFloating: (Boolean) -> Unit = { enabled ->
        if (!enabled) context.stopService(serviceIntent)
        else if (Settings.canDrawOverlays(context)) start()
        else try {
            permission.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri()))
        } catch (_: Exception) {
            Toast.makeText(context, "Open Android Settings and allow SnapTok to appear on top.", Toast.LENGTH_LONG).show()
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                .toggleable(active, role = Role.Switch, onValueChange = toggleFloating),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Floating Save button", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (active) "On · Floating over other apps" else "Off · Tap once over other apps to save",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = active, onCheckedChange = null)
        }

        TitaniumHairline()

        Row(
            Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                .clickable(role = Role.Button, onClick = onCustomise),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Customise button & 1-tap capture", style = MaterialTheme.typography.titleSmall)
                Text(
                    buildString {
                        append("${floatingButtonSizeLabel(size)} · ${(opacity * 100).roundToInt()}% visibility")
                        if (oneTapEnabled) append(" · 1-tap capture on")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(SnapIcons.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        TitaniumHairline()

        Row(
            Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                .clickable(role = Role.Button) { requestAddQuickSaveTile(context) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Quick Settings tile (no overlay)", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Add a “Save link” tile to Android Quick Settings — zero battery or overlay permission.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(SnapIcons.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun FloatingSaveSettings(reduceMotion: Boolean = false) {
    val context = LocalContext.current
    val serviceIntent = remember { Intent(context, FloatingSaveService::class.java) }
    val prefs = remember { context.getSharedPreferences(FloatingSaveService.PREFS, Context.MODE_PRIVATE) }
    val active by FloatingSaveService.active.collectAsStateWithLifecycle()
    var opacity by remember { mutableFloatStateOf(FloatingSaveService.opacity(prefs.getFloat("opacity", .75f))) }
    var size by remember { mutableFloatStateOf(FloatingSaveService.buttonSize(prefs.getInt("size", 56)).toFloat()) }
    val semantics = LocalSnapTokSemanticColors.current

    fun start() {
        try {
            ContextCompat.startForegroundService(context, Intent(context, FloatingSaveService::class.java))
        } catch (_: Exception) {
            Toast.makeText(context, "Could not start the Floating Save button. Please try again.", Toast.LENGTH_LONG).show()
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(context)) start()
        else Toast.makeText(context, "Allow Appear on top to use the Floating Save button.", Toast.LENGTH_LONG).show()
    }

    val sizeLabel = floatingButtonSizeLabel(size.roundToInt())

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val toggleFloating: (Boolean) -> Unit = { enabled ->
            if (!enabled) context.stopService(serviceIntent)
            else if (Settings.canDrawOverlays(context)) start()
            else try {
                permission.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri()))
            } catch (_: Exception) {
                Toast.makeText(context, "Open Android Settings and allow SnapTok to appear on top.", Toast.LENGTH_LONG).show()
            }
        }

        Row(
            Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                .toggleable(active, role = Role.Switch, onValueChange = toggleFloating),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Show Floating Save button", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (active) "Visible over other apps" else "Turn on to save with one tap while browsing",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = active, onCheckedChange = null)
        }

        OutlinedButton(
            onClick = { requestAddQuickSaveTile(context) },
            shape = RoundedCornerShape(14.dp),
        ) {
            Text("Add Quick Settings tile (no overlay)")
        }

        TitaniumHairline()
        CurrentPostSettings()
        TitaniumHairline()

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Button preview", style = MaterialTheme.typography.titleSmall)
                Text(
                    "$sizeLabel · ${(opacity * 100).roundToInt()}% visibility",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box(
                Modifier.size(88.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(20.dp))
                    .border(0.75.dp, semantics.hairline, RoundedCornerShape(20.dp))
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Floating Save preview, $sizeLabel, ${(opacity * 100).roundToInt()} percent visible"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(size.dp).alpha(opacity)
                        .background(Color(0xFF141418), CircleShape)
                        .border(2.dp, Color(0xFFF5F5F7), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_download), null, Modifier.size((size * 0.48f).dp), tint = Color.White)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Button size", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(sizeLabel, style = MaterialTheme.typography.labelMedium)
        }
        TitaniumPillSlider(
            value = size,
            valueRange = 48f..80f,
            steps = 7,
            onValueChange = { size = it },
            onValueChangeFinished = { prefs.edit { putInt("size", size.roundToInt()) } },
            reduceMotion = reduceMotion,
            contentDescriptionText = "Floating button size",
            stateDescriptionText = sizeLabel,
        )

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Visibility", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${(opacity * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
        }
        TitaniumPillSlider(
            value = opacity,
            valueRange = .25f..1f,
            onValueChange = { opacity = it },
            onValueChangeFinished = { prefs.edit { putFloat("opacity", opacity) } },
            reduceMotion = reduceMotion,
            contentDescriptionText = "Floating button visibility",
            stateDescriptionText = "${(opacity * 100).roundToInt()} percent",
        )

        Text(
            "Drag to move, flick to dock safely away from notches and the keyboard, or drop onto “✕ Hide” at the bottom. Hold to open quick actions or hide.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        listOf(
            "fade" to "Fade when idle",
            "haptic" to "Vibrate on tap",
            "holdMenu" to "Hold to show quick actions",
            "restoreNotice" to "Show a restore notification when hidden",
        ).forEach { (key, label) ->
            var enabled by remember(key) { mutableStateOf(prefs.getBoolean(key, key == "fade" || key == "haptic" || key == "restoreNotice")) }
            TitaniumHairline()
            Row(
                Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                    .toggleable(enabled, role = Role.Switch) { value ->
                        enabled = value
                        prefs.edit { putBoolean(key, value) }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(enabled, onCheckedChange = null)
            }
        }

        Text(
            "A green ring shows download progress; the badge counts active downloads. Hidden automatically on the lock screen.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
