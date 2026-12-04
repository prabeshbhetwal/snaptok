package app.snaptok.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.snaptok.security.CookieVaultSummary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CookieVaultSheet(
    summary: CookieVaultSummary?,
    enabled: Boolean,
    reduceMotion: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onImportUri: (android.net.Uri) -> Unit,
    onImportText: (String) -> Unit,
    onClear: () -> Unit,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val semantics = LocalSnapTokSemanticColors.current
    var showPaste by rememberSaveable { mutableStateOf(false) }
    var pasteText by rememberSaveable { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportUri(uri)
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "Wipe Cookies Vault?",
            body = "Overwrites and deletes the encrypted cookies stored on this device. Signed-in downloads will be turned off.",
            action = "Wipe vault",
            dismiss = { confirmClear = false },
        ) {
            confirmClear = false
            onClear()
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets.navigationBars },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(SnapIcons.Shield, null, Modifier.size(22.dp), tint = if (summary != null) semantics.success else MaterialTheme.colorScheme.primary)
                Text("Cookies Vault", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, semantics.hairline, RoundedCornerShape(18.dp)),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (summary != null) "AES-256-GCM encrypted · ${summary.cookieCount} cookies"
                        else "Vault is empty",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (summary != null) semantics.success else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        if (summary != null) "${summary.domainCount} domains stored locally in Android Keystore. Excluded from cloud backup."
                        else "Import a Netscape cookies.txt file if you need to download age-restricted or member-accessible videos you are signed into.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (summary != null) {
                SettingsToggle(
                    title = "Send cookies with downloads",
                    detail = "Materialises an owner-only temporary file for yt-dlp, then zero-wipes it immediately after each job.",
                    checked = enabled,
                    change = onToggleEnabled,
                )
            }

            Button(
                onClick = {
                    try {
                        filePicker.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
                    } catch (_: ActivityNotFoundException) {
                        onError("Android could not open the file picker.")
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .titaniumPressScale(reduceMotion = reduceMotion),
                shape = RoundedCornerShape(18.dp),
            ) {
                Text(if (summary != null) "Replace cookies.txt file" else "Import cookies.txt file")
            }

            OutlinedButton(
                onClick = { showPaste = !showPaste },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(if (showPaste) "Hide paste box" else "Paste Netscape cookies text")
            }

            if (showPaste) {
                OutlinedTextField(
                    value = pasteText,
                    onValueChange = { pasteText = it.take(100_000) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Netscape cookies.txt") },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(16.dp),
                )
                FilledTonalButton(
                    onClick = {
                        onImportText(pasteText)
                        pasteText = ""
                        showPaste = false
                    },
                    enabled = pasteText.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("Encrypt and store") }
            }

            if (summary != null) {
                TextButton(
                    onClick = { confirmClear = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Wipe Cookies Vault") }
            }

            Text(
                "Privacy: SnapTok never uploads cookies anywhere except to the media host you explicitly download from. Use cookies only for accounts you own.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
