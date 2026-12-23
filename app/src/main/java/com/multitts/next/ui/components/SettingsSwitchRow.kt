package com.multitts.next.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.LocalFintechColors

@Composable
internal fun SettingsSwitchRow(title: String, subtitle: String, checked: Boolean, onToggle: () -> Unit, enabled: Boolean = true) {
    val colors = LocalFintechColors.current
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = { onToggle() })
            .padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = FintechSpacing.Md)) {
            Text(title, style = FintechTypography.Body, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            Text(subtitle, style = FintechTypography.Caption, color = colors.textSecondary)
        }
        IosSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
