package app.snaptok.overlay

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
import app.snaptok.ui.SnapTokLayout
import app.snaptok.ui.TitaniumHairline
import app.snaptok.ui.TitaniumPillSlider
import kotlin.math.roundToInt

@Composable
fun FloatingSaveSettings(reduceMotion: Boolean = false, openNotificationSettings: (() -> Unit)? = null) {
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
            Toast.makeText(context, "Could not start the floating button. Please try again.", Toast.LENGTH_LONG).show()
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(context)) start()
        else Toast.makeText(context, "Allow Appear on top to use the floating Save button.", Toast.LENGTH_LONG).show()
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.download_use_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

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
                .toggleable(active, role = Role.Switch, onValueChange = toggleFloating)
                .semantics { contentDescription = "Floating Save button" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(if (active) "Button is on" else "Button is off", style = MaterialTheme.typography.titleSmall)
                Text("1-tap floating shutter over any app", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = active, onCheckedChange = null)
        }

        TitaniumHairline()
        CurrentPostSettings()
        TitaniumHairline()

        // Live Titanium Monochrome preview shutter + ColorOS Acquisition-Expanding Pill Sliders
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Live shutter preview", style = MaterialTheme.typography.titleSmall)
                Text("${size.roundToInt()} dp · ${(opacity * 100).roundToInt()}% visibility", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(
                Modifier.size(88.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(20.dp))
                    .border(0.75.dp, semantics.hairline, RoundedCornerShape(20.dp))
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Floating Save preview, ${size.roundToInt()} dp, ${(opacity * 100).roundToInt()} percent visible"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(size.dp).alpha(opacity)
                        .background(Color(0xFFF8F8FA), CircleShape)
                        .border(1.dp, Color(0x40060608), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_download), null, Modifier.size((size * 0.48f).dp), tint = Color(0xFF060608))
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Button size", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${size.roundToInt()} dp", style = MaterialTheme.typography.labelMedium)
        }
        TitaniumPillSlider(
            value = size,
            valueRange = 48f..80f,
            steps = 7,
            onValueChange = { size = it },
            onValueChangeFinished = { prefs.edit { putInt("size", size.roundToInt()) } },
            reduceMotion = reduceMotion,
            contentDescriptionText = "Floating button size",
            stateDescriptionText = "${size.roundToInt()} dp",
        )

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Visibility", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

        Text("Drag to move; flick to edge-dock smoothly. Hold for the action menu or to hide.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        listOf(
            "fade" to "Fade when idle",
            "haptic" to "Vibrate on tap",
            "holdMenu" to "Hold to show an action menu",
            "restoreNotice" to "Show a restore notification when hidden",
        ).forEach { (key, label) ->
            var enabled by remember(key) { mutableStateOf(prefs.getBoolean(key, key == "fade" || key == "haptic" || key == "restoreNotice")) }
            TitaniumHairline()
            Row(
                Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                    .toggleable(enabled, role = Role.Switch) { value ->
                        enabled = value
                        prefs.edit { putBoolean(key, value) }
                    }
                    .semantics { contentDescription = label },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(enabled, onCheckedChange = null)
            }
        }

        Text(
            "The emerald ring shows live download progress; the badge counts active requests. Hidden on the lock screen.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (openNotificationSettings != null) {
            TextButton(onClick = openNotificationSettings) { Text("Android notification settings") }
        }
    }
}
