package app.snaptok.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotificationPermissionCard(enabled: Boolean, reduceMotion: Boolean = false) {
    val context = LocalContext.current
    val semantics = LocalSnapTokSemanticColors.current
    fun allowed() = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LifecycleResumeEffect(Unit) { granted = allowed(); onPauseOrDispose { } }
    if (enabled && !granted) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(20.dp)),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Know when saves finish", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                Text(
                    "Allow notifications for download progress, completed saves, and errors.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { if (Build.VERSION.SDK_INT >= 33) request.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.titaniumPressScale(reduceMotion = reduceMotion),
                    ) { Text("Enable notifications") }
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                            )
                        }.onFailure {
                            android.widget.Toast.makeText(context, "Open Android Settings to manage SnapTok notifications.", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }) { Text("Android settings") }
                }
            }
        }
    }
}
