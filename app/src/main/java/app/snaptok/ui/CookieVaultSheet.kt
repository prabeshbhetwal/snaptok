package app.snaptok.ui

import android.content.ActivityNotFoundException
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.snaptok.security.CookieDomainStatus
import app.snaptok.security.CookieVaultSummary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CookieVaultSheet(
    summary: CookieVaultSummary?,
    hasStoredCookies: Boolean,
    enabled: Boolean,
    reduceMotion: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleDomain: (String, Boolean) -> Unit = { _, _ -> },
    onToggleGenericSites: (Boolean) -> Unit = {},
    onImportUri: (android.net.Uri) -> Unit,
    onImportText: (String) -> Unit,
    onClear: () -> Unit,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val semantics = LocalSnapTokSemanticColors.current
    val activity = LocalActivity.current
    // Keep pasted cookies strictly in volatile memory (never rememberSaveable) and protect screenshots.
    var showPaste by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var revealPaste by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    DisposableEffect(activity) {
        val window = activity?.window
        val hadSecure = window != null && (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (window != null && !hadSecure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            pasteText = ""
            if (window != null && !hadSecure) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportUri(uri)
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "Clear Cookies Vault?",
            body = "Removes all saved sign-in cookies, rotates the device encryption key, and turns off signed-in downloads.",
            action = "Clear vault",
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
                    .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(18.dp)),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (summary != null) "Encrypted on this device · ${summary.cookieCount} cookies"
                        else if (hasStoredCookies) "Vault needs attention" else "Vault is empty",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (summary != null) semantics.success else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        if (summary != null) {
                            buildString {
                                append("${summary.domainCount} sites · domain-scoped per download and excluded from backup.")
                                if (summary.expiredCount > 0) append(" ${summary.expiredCount} expired skipped.")
                                else if (summary.expiringSoonCount > 0) append(" ${summary.expiringSoonCount} expiring within 7 days.")
                            }
                        } else if (hasStoredCookies) {
                            "The vault cannot be read. Pause it to keep downloading, or clear it and import a fresh file."
                        } else {
                            "Import a cookies.txt file if you need to save age-restricted or member-only videos you’re signed into."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            summary != null && summary.expiredCount > 0 -> MaterialTheme.colorScheme.error
                            summary != null && summary.expiringSoonCount > 0 -> semantics.warning
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            if (hasStoredCookies || enabled) {
                SettingsToggle(
                    title = "Use cookies with downloads",
                    detail = "Mounts only cookies matching the target site during a download, then wipes temporary access immediately.",
                    checked = enabled,
                    change = onToggleEnabled,
                )

                if (summary != null && summary.domains.isNotEmpty()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, semantics.hairline, RoundedCornerShape(18.dp)),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Allowed sites", style = MaterialTheme.typography.titleSmall)
                            summary.domains.forEachIndexed { index, domain ->
                                if (index > 0) TitaniumHairline()
                                DomainScopeRow(
                                    status = domain,
                                    vaultEnabled = enabled,
                                    onToggle = { onToggleDomain(domain.domain, it) },
                                )
                            }
                            TitaniumHairline()
                            SettingsToggle(
                                title = "Allow cookies on other public websites",
                                detail = "Off by default so core social cookies are never mounted for third-party sites.",
                                checked = summary.allowGenericSites,
                                change = onToggleGenericSites,
                            )
                        }
                    }
                }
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
                onClick = {
                    showPaste = !showPaste
                    if (!showPaste) {
                        pasteText = ""
                        revealPaste = false
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(if (showPaste) "Hide paste box" else "Paste cookies.txt text")
            }

            if (showPaste) {
                OutlinedTextField(
                    value = pasteText,
                    onValueChange = { pasteText = it.take(100_000) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("cookies.txt contents (protected)") },
                    visualTransformation = if (revealPaste) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                    ),
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(16.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { revealPaste = !revealPaste }) {
                        Text(if (revealPaste) "Mask text" else "Show text")
                    }
                    FilledTonalButton(
                        onClick = {
                            val raw = pasteText
                            pasteText = ""
                            revealPaste = false
                            showPaste = false
                            onImportText(raw)
                        },
                        enabled = pasteText.isNotBlank(),
                        shape = RoundedCornerShape(14.dp),
                    ) { Text("Save encrypted cookies") }
                }
            }

            if (hasStoredCookies) {
                TextButton(
                    onClick = { confirmClear = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Clear Cookies Vault") }
            }

            Text(
                "Privacy: SnapTok isolates cookies by target site and never sends social session cookies to unrelated hosts. Screenshots are blocked while this vault is open.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DomainScopeRow(
    status: CookieDomainStatus,
    vaultEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val semantics = LocalSnapTokSemanticColors.current
    val nowSec = remember { System.currentTimeMillis() / 1000L }
    val expiryHint = when {
        status.isFullyExpired -> "All ${status.expiredCount} cookies expired · Re-import"
        status.isExpiringSoon(nowSec) -> {
            val days = (((status.earliestExpiryEpochSec ?: nowSec) - nowSec) / 86_400L).coerceAtLeast(1L)
            "${status.activeCount} active · Expiring in ${days}d"
        }
        status.expiredCount > 0 -> "${status.activeCount} active · ${status.expiredCount} expired skipped"
        else -> "${status.activeCount} active"
    }
    val detailColor = when {
        status.isFullyExpired -> MaterialTheme.colorScheme.error
        status.isExpiringSoon(nowSec) -> semantics.warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(status.domain, style = MaterialTheme.typography.titleSmall)
            Text(expiryHint, style = MaterialTheme.typography.bodySmall, color = detailColor)
        }
        Switch(
            checked = status.enabled && !status.isFullyExpired,
            onCheckedChange = onToggle,
            enabled = vaultEnabled && !status.isFullyExpired,
        )
    }
}
