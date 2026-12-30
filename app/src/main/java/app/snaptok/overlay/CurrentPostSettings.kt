package app.snaptok.overlay

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.ui.LocalSnapTokSemanticColors
import app.snaptok.ui.SnapTokLayout

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CurrentPostSettings() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(FloatingSaveService.PREFS, Context.MODE_PRIVATE) }
    var enabled by remember { mutableStateOf(prefs.getBoolean(CurrentPostRules.MODE, false)) }
    var expanded by remember { mutableStateOf(prefs.getBoolean(CurrentPostRules.EXPANDED_CONSENT, false)) }
    var disclosure by remember { mutableStateOf(false) }
    val connected by CurrentPostAccessibilityService.connected.collectAsStateWithLifecycle()
    val diagnostic by CurrentPostCapture.lastDiagnostic.collectAsStateWithLifecycle()
    val semantics = LocalSnapTokSemanticColors.current

    fun isServiceEnabledInSystem(): Boolean {
        val am = context.getSystemService(AccessibilityManager::class.java) ?: return false
        return runCatching {
            am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { info ->
                info.resolveInfo?.serviceInfo?.let { si ->
                    si.packageName == context.packageName && si.name == CurrentPostAccessibilityService::class.java.name
                } == true
            }
        }.getOrDefault(false)
    }

    var enabledInSystem by remember { mutableStateOf(isServiceEnabledInSystem()) }
    LifecycleResumeEffect(Unit) {
        enabled = prefs.getBoolean(CurrentPostRules.MODE, false)
        expanded = prefs.getBoolean(CurrentPostRules.EXPANDED_CONSENT, false)
        enabledInSystem = isServiceEnabledInSystem()
        onPauseOrDispose { }
    }

    fun openSettings() {
        if (runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }.isFailure) {
            Toast.makeText(context, "Open Android Settings → Accessibility → Installed apps → SnapTok — Save current post.", Toast.LENGTH_LONG).show()
        }
    }

    fun openAppInfo() {
        if (runCatching {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
            }.isFailure
        ) {
            Toast.makeText(context, "Open Android Settings → Apps → SnapTok → ⋮ → Allow restricted settings.", Toast.LENGTH_LONG).show()
        }
    }

    Row(
        Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
            .toggleable(enabled, role = Role.Switch) { value ->
                if (value) disclosure = true
                else {
                    enabled = false
                    expanded = false
                    prefs.edit {
                        putBoolean(CurrentPostRules.MODE, false)
                        remove(CurrentPostRules.EXPANDED_CONSENT)
                    }
                    if (CurrentPostCapture.busy.value) CurrentPostAccessibilityService.stopCapture()
                    CurrentPostAccessibilityService.refreshConsent()
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("1-tap current-post capture", style = MaterialTheme.typography.titleSmall)
            Text(
                when {
                    !enabled -> "Tap Floating Save on a post to save it without copying a link first."
                    !expanded -> "TikTok and TikTok Lite only"
                    else -> "Supported browsers, TikTok, YouTube, Instagram, X, Reddit, Facebook, Twitch, Pinterest, Threads and Bluesky"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = enabled, onCheckedChange = null)
    }

    if (enabled) {
        if (!expanded) {
            TextButton(onClick = { disclosure = true }) { Text("Enable more apps") }
        }
        val statusText = when {
            connected -> "Accessibility service connected"
            enabledInSystem -> "Enabled in Android Settings, but currently stopped. Toggle it off and back on to reconnect."
            else -> "Setup required: enable SnapTok — Save current post in Android Accessibility settings."
        }
        Text(
            statusText,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = if (connected) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = ::openSettings) { Text("Android Accessibility settings") }
            if (!connected) {
                TextButton(onClick = ::openAppInfo) { Text("Open App info (Restricted settings)") }
            }
        }
        Text(
            "If Android shows Restricted settings, open App info → ⋮ → Allow restricted settings. You can keep using Save copied link or the Quick Settings tile without enabling Accessibility.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        diagnostic?.let { diag ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, semantics.hairline, RoundedCornerShape(14.dp)),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Last capture issue${diag.appName?.let { " · $it" }.orEmpty()}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        diag.guidance,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { CurrentPostCapture.clearDiagnostic() }) { Text("Dismiss") }
                }
            }
        }
    }

    if (disclosure) AlertDialog(
        onDismissRequest = { disclosure = false },
        title = { Text("Enable 1-tap capture across apps?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Only when you tap Floating Save, SnapTok uses Android Accessibility to find the current post. It never takes screenshots or reads password fields.")
                Text("In TikTok, YouTube (including Music and ReVanced), Instagram, X, Reddit, Facebook, Twitch, Pinterest, Threads and Bluesky, it presses a recognised Copy link button or opens Share first. This can include Android’s share sheet. Copying replaces your clipboard. If it fails, SnapTok never uses an older link.")
                Text("To find those buttons it checks visible labels and text, which can include comments or messages. In supported browsers it reads a visible address bar only when you are not editing it.")
                Text("Supported browsers include Chrome, Samsung Internet, Firefox, Firefox Focus, Brave, Edge, Opera, Vivaldi, DuckDuckGo, Arc and Kiwi.")
                Text("Android keeps the service connected while enabled. SnapTok saves only the link from the screen and contacts the site to download it. A short failure hint may stay in memory. You can turn capture off here at any time.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                prefs.edit {
                    putBoolean(CurrentPostRules.CONSENT, true)
                    putBoolean(CurrentPostRules.EXPANDED_CONSENT, true)
                    putBoolean(CurrentPostRules.MODE, true)
                }
                enabled = true
                expanded = true
                disclosure = false
                CurrentPostCapture.clearDiagnostic()
                CurrentPostAccessibilityService.refreshConsent()
                if (!connected) openSettings()
            }) { Text(if (connected) "Agree and enable" else "Agree and open settings") }
        },
        dismissButton = { TextButton(onClick = { disclosure = false }) { Text("Not now") } },
    )
}
