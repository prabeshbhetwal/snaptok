package app.snaptok.overlay

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.snaptok.SnapTokApplication
import app.snaptok.ui.LocalSnapTokSemanticColors
import app.snaptok.ui.MainActivity
import app.snaptok.ui.SnapIcons
import app.snaptok.ui.SnapTokLayout
import app.snaptok.ui.SnapTokTheme
import app.snaptok.ui.TitaniumHairline

class FloatingControlActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == ACTION_RESTORE_FLOATING) return
        val hideIntent = Intent(this, FloatingSaveService::class.java)
        val snapshot = (application as SnapTokApplication).container.preferences.snapshot()
        val oneTapMode = getSharedPreferences(FloatingSaveService.PREFS, MODE_PRIVATE)
            .getBoolean(CurrentPostRules.MODE, false)
        setContent {
            SnapTokTheme(snapshot.theme, snapshot.dynamicColor) {
                val semantics = LocalSnapTokSemanticColors.current
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) { detectTapGestures { finish() } }
                        .systemBarsPadding()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier
                            .widthIn(max = 360.dp)
                            .fillMaxWidth()
                            .border(1.dp, semantics.hairline, RoundedCornerShape(24.dp))
                            .pointerInput(Unit) { detectTapGestures {} },
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Column(
                            Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("SnapTok", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                            Text(
                                if (oneTapMode) "1-tap current-post capture active" else "Save copied link mode",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TitaniumHairline(Modifier.padding(vertical = 6.dp))
                            QuickActionRow(SnapIcons.ContentPaste, "Save copied link") {
                                startActivity(
                                    Intent(this@FloatingControlActivity, SaveClipboardActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION),
                                )
                                finish()
                            }
                            QuickActionRow(SnapIcons.VideoLibrary, "Open library") {
                                startActivity(
                                    Intent(this@FloatingControlActivity, MainActivity::class.java)
                                        .putExtra("showLibrary", true)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                                )
                                finish()
                            }
                            QuickActionRow(SnapIcons.Settings, "Floating Save settings") {
                                startActivity(
                                    Intent(this@FloatingControlActivity, MainActivity::class.java)
                                        .putExtra("openFloatingSettings", true)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                                )
                                finish()
                            }
                            QuickActionRow(SnapIcons.Close, "Hide floating button") {
                                stopService(hideIntent)
                                finish()
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { finish() }) { Text("Close") }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        if (intent.action != ACTION_RESTORE_FLOATING) return
        val started = Settings.canDrawOverlays(this) && runCatching {
            ContextCompat.startForegroundService(this, Intent(this, FloatingSaveService::class.java))
        }.isSuccess
        if (!started) Toast.makeText(this, "Open SnapTok Settings to restore the floating button.", Toast.LENGTH_LONG).show()
        finish()
    }

    companion object {
        internal const val ACTION_RESTORE_FLOATING = "app.snaptok.RESTORE_FLOATING"
    }
}

@Composable
private fun QuickActionRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = SnapTokLayout.TouchTarget)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
    }
}
