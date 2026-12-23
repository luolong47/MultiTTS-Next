package com.multitts.next.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechElevation

@Composable
fun CircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color = LocalFintechColors.current.textPrimary,
    compact: Boolean = false,
    onClick: () -> Unit
) {
    val colors = LocalFintechColors.current
    val size = if (compact) ControlSize.Compact else ControlSize.Standard
    Box(
        modifier = Modifier.requiredSize(size.iconButton)
            .shadow(FintechElevation.Control, CircleShape, ambientColor = colors.shadowAmbient)
            .clip(CircleShape)
            .background(colors.surfaceWhite)
            .springBounce(shape = CircleShape, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription, Modifier.size(size.icon), tint = tint)
    }
}
