package app.snaptok.overlay

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.ui.SnapTokLayout

@Composable
internal fun CurrentPostSettings() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(FloatingSaveService.PREFS, Context.MODE_PRIVATE) }
    var enabled by remember { mutableStateOf(prefs.getBoolean(CurrentPostRules.MODE, false)) }
    var disclosure by remember { mutableStateOf(false) }
    val connected by CurrentPostAccessibilityService.connected.collectAsStateWithLifecycle()

    fun openSettings() {
        if (runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }.isFailure) {
            Toast.makeText(context, "Open Android Settings → Accessibility → Installed apps → SnapTok — Save current post.", Toast.LENGTH_LONG).show()
        }
    }

    Row(
        Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
            .toggleable(enabled, role = Role.Switch) { value ->
                if (value) disclosure = true
                else {
                    enabled = false
                    prefs.edit { putBoolean(CurrentPostRules.MODE, false) }
                    if (CurrentPostCapture.busy.value) CurrentPostAccessibilityService.stopCapture()
                }
            }
            .semantics { contentDescription = "Save current post across apps" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Save current post · All platforms", style = MaterialTheme.typography.titleSmall)
            Text(
                if (enabled) "Browsers + TikTok, YouTube, Instagram, X, Reddit, Facebook, Twitch, Pinterest, Threads, Bluesky"
                else "Tap once while watching to capture automatically instead of copying first.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = enabled, onCheckedChange = null)
    }

    if (enabled) {
        Text(
            if (connected) "Accessibility service connected" else "Setup required: enable SnapTok — Save current post in Android Accessibility settings.",
            style = MaterialTheme.typography.bodySmall,
            color = if (connected) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = ::openSettings) { Text("Android Accessibility settings") }
        Text(
            "If Android shows Restricted settings, allow restricted settings in SnapTok’s App info. You can keep using Save copied link without enabling Accessibility.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (disclosure) AlertDialog(
        onDismissRequest = { disclosure = false },
        title = { Text("Enable 1-Tap Save across apps?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Only after you tap SnapTok’s floating shutter, SnapTok uses Android Accessibility to read the active browser address bar or tap Share and Copy link in supported apps (TikTok, YouTube, Instagram, X, Reddit, Facebook, Twitch, Pinterest, Threads, and Bluesky).")
                Text("Everything is processed strictly on your device. SnapTok never runs in the background while idle, never takes screenshots, and never inspects password fields or messages.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                prefs.edit { putBoolean(CurrentPostRules.CONSENT, true); putBoolean(CurrentPostRules.MODE, true) }
                enabled = true
                disclosure = false
                openSettings()
            }) { Text("Agree and open settings") }
        },
        dismissButton = { TextButton(onClick = { disclosure = false }) { Text("Not now") } },
    )
}
