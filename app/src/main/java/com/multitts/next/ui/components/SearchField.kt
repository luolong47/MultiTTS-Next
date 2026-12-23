package com.multitts.next.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.FintechElevation
import com.multitts.next.ui.theme.FintechTypography

@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    textFieldModifier: Modifier = Modifier,
    onExpand: (() -> Unit)? = null,
    clearDescription: String = "清除搜索",
    size: ControlSize = ControlSize.Standard,
    onClear: (() -> Unit)? = null
) {
    val colors = LocalFintechColors.current
    val compact = size == ControlSize.Compact
    val height = size.searchHeight
    val shape = RoundedCornerShape(height / 2)
    val textStyle = if (compact) FintechTypography.Body else FintechTypography.Caption
    Surface(
        modifier = modifier.height(height).shadow(FintechElevation.Control, shape, ambientColor = colors.shadowAmbient),
        shape = shape,
        color = colors.surfaceWhite
    ) {
        if (onExpand != null) {
            Box(
                modifier = Modifier.fillMaxSize().clip(CircleShape)
                    .springBounce(shape = CircleShape, onClick = onExpand),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Search, "搜索", Modifier.size(FintechDimensions.Icon), tint = colors.textPrimary)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = FintechSpacing.Md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Search, null, Modifier.size(size.icon), tint = colors.textTertiary)
                Spacer(Modifier.width(FintechSpacing.Sm))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            style = textStyle,
                            color = colors.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        singleLine = true,
                        textStyle = textStyle.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.brandAccent),
                        modifier = Modifier.fillMaxWidth().then(textFieldModifier)
                    )
                }
                if (onClear != null) {
                    Box(
                        modifier = Modifier.requiredSize(FintechDimensions.RowMenuVisual).clip(CircleShape)
                            .springBounce(shape = CircleShape, onClick = onClear),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Close, clearDescription, Modifier.size(size.icon), tint = colors.textSecondary)
                    }
                }
            }
        }
    }
}
