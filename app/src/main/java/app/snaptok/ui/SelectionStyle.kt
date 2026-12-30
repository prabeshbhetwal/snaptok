package app.snaptok.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Selected choices invert to the brand ink so the current value reads at a glance in every theme. */
internal data class SelectionTokens(
    val selectedContainer: Color,
    val selectedContent: Color,
    val unselectedContent: Color,
    val unselectedBorder: Color,
)

internal fun selectionTokens(scheme: ColorScheme) = SelectionTokens(
    selectedContainer = scheme.primary,
    selectedContent = scheme.onPrimary,
    unselectedContent = scheme.onSurface,
    unselectedBorder = scheme.outline,
)

@Composable
internal fun snapTokChipColors(): SelectableChipColors {
    val tokens = selectionTokens(MaterialTheme.colorScheme)
    return FilterChipDefaults.filterChipColors(
        labelColor = tokens.unselectedContent,
        selectedContainerColor = tokens.selectedContainer,
        selectedLabelColor = tokens.selectedContent,
        selectedLeadingIconColor = tokens.selectedContent,
        selectedTrailingIconColor = tokens.selectedContent,
    )
}

@Composable
internal fun snapTokChipBorder(selected: Boolean, enabled: Boolean = true): BorderStroke {
    val tokens = selectionTokens(MaterialTheme.colorScheme)
    return FilterChipDefaults.filterChipBorder(
        enabled = enabled,
        selected = selected,
        borderColor = tokens.unselectedBorder,
        selectedBorderColor = tokens.selectedContainer,
    )
}

/** Leading tick for a selected chip; shape as well as colour marks the selection. */
@Composable
internal fun SelectedChipIcon() {
    Icon(SnapIcons.Check, contentDescription = null, modifier = Modifier.size(16.dp))
}

/** Dropdown entry that marks the current value with a tick and selected semantics. */
@Composable
internal fun CheckedMenuItem(label: String, checked: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, style = if (checked) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium) },
        onClick = onClick,
        trailingIcon = if (checked) {
            { Icon(SnapIcons.Check, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary) }
        } else {
            null
        },
        modifier = Modifier.semantics {
            role = Role.RadioButton
            selected = checked
        },
    )
}
