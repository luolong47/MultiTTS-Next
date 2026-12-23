package com.multitts.next.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechStroke
import com.multitts.next.ui.theme.FintechDimensions

private val CheckboxSize = 22.dp

@Composable
internal fun FintechTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation =
        androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions =
        androidx.compose.foundation.text.KeyboardOptions.Default
) {
    val colors = LocalFintechColors.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        textStyle = FintechTypography.Body,
        label = label,
        placeholder = placeholder,
        trailingIcon = trailingIcon,
        supportingText = supportingText,
        isError = isError,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        shape = RoundedCornerShape(FintechRadii.Control),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.textPrimary,
            unfocusedTextColor = colors.textPrimary,
            disabledTextColor = colors.textTertiary,
            errorTextColor = colors.textPrimary,
            focusedContainerColor = colors.surfaceSubtle,
            unfocusedContainerColor = colors.surfaceSubtle,
            disabledContainerColor = colors.surfaceSubtle,
            errorContainerColor = colors.surfaceSubtle,
            cursorColor = colors.brandAccent,
            errorCursorColor = colors.accentRed,
            focusedBorderColor = colors.brandAccent,
            unfocusedBorderColor = colors.hairline,
            disabledBorderColor = Color.Transparent,
            errorBorderColor = colors.accentRed,
            focusedLabelColor = colors.brandAccent,
            unfocusedLabelColor = colors.textSecondary,
            focusedPlaceholderColor = colors.textTertiary,
            unfocusedPlaceholderColor = colors.textTertiary,
            errorLabelColor = colors.accentRed,
            errorSupportingTextColor = colors.accentRed
        )
    )
}

@Composable
internal fun FintechSlider(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    onValueChange: (Float) -> Unit
) {
    val colors = LocalFintechColors.current
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, Modifier.weight(1f), style = FintechTypography.BodySemiBold, color = colors.textPrimary)
            Text(valueLabel, style = FintechTypography.CaptionSemiBold,
                color = if (enabled) colors.brandAccent else colors.textTertiary)
        }
        if (description != null) {
            Text(description, style = FintechTypography.Caption, color = colors.textSecondary)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            colors = SliderDefaults.colors(
                thumbColor = colors.brandAccent,
                activeTrackColor = colors.brandAccent,
                inactiveTrackColor = colors.surfaceSubtle,
                disabledThumbColor = colors.textTertiary,
                disabledActiveTrackColor = colors.hairline,
                disabledInactiveTrackColor = colors.surfaceSubtle
            )
        )
    }
}

@Composable
internal fun FintechCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = LocalFintechColors.current
    val shape = RoundedCornerShape(FintechRadii.Tag)
    val fill by animateColorAsState(
        if (checked) colors.brandSolid else colors.surfaceSubtle, label = "checkboxFill"
    )
    val outline by animateColorAsState(
        if (checked) Color.Transparent else colors.textTertiary, label = "checkboxOutline"
    )
    val checkProgress by animateFloatAsState(
        if (checked) 1f else 0f, FintechMotion.Snappy(), label = "checkboxCheck"
    )
    val interaction = remember { MutableInteractionSource() }
    val input = if (onCheckedChange == null) Modifier else Modifier.sizeIn(minWidth = FintechDimensions.TouchTarget, minHeight = FintechDimensions.TouchTarget)
        .toggleable(checked, interaction, indication = null, enabled = enabled, role = Role.Checkbox,
            onValueChange = onCheckedChange)
    Box(modifier.then(input), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(CheckboxSize).alpha(if (enabled) 1f else 0.5f)
                .springPressEffect(interaction, enabled, FintechMotion.PressScale, shape, colors.pressOverlay)
                .graphicsLayer {
                    val scale = FintechMotion.CheckboxEnterScale +
                        (1f - FintechMotion.CheckboxEnterScale) * checkProgress.coerceIn(0f, 1f)
                    scaleX = scale
                    scaleY = scale
                }
                .background(fill, shape)
                .border(FintechStroke.Outline, outline, shape),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Check, null, Modifier.size(FintechDimensions.IconSmall).graphicsLayer {
                alpha = checkProgress.coerceIn(0f, 1f)
                scaleX = checkProgress.coerceIn(0f, 1f)
                scaleY = scaleX
            }, tint = colors.onBrand)
        }
    }
}

internal enum class FintechButtonStyle {
    Primary, Secondary, Text, Pill, Hero, Completed
}

@Composable
internal fun FintechButton(
    label: String,
    modifier: Modifier = Modifier,
    style: FintechButtonStyle = FintechButtonStyle.Primary,
    size: ControlSize = ControlSize.Standard,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    FintechButton(modifier, style, size, enabled, onClick) {
        Text(label, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun FintechButton(
    modifier: Modifier = Modifier,
    style: FintechButtonStyle = FintechButtonStyle.Primary,
    size: ControlSize = ControlSize.Standard,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit
) {
    val colors = LocalFintechColors.current
    val shape = RoundedCornerShape(if (style == FintechButtonStyle.Pill) FintechRadii.Pill else FintechRadii.Control)
    val compact = size == ControlSize.Compact
    val background = when (style) {
        FintechButtonStyle.Primary -> colors.brandSolid
        FintechButtonStyle.Secondary -> colors.surfaceSubtle
        FintechButtonStyle.Text -> Color.Transparent
        FintechButtonStyle.Pill -> colors.onlineLabelBg
        FintechButtonStyle.Hero -> colors.onBrand.copy(alpha = 0.17f)
        FintechButtonStyle.Completed -> colors.readyBg
    }
    val foreground = when (style) {
        FintechButtonStyle.Primary, FintechButtonStyle.Hero -> colors.onBrand
        FintechButtonStyle.Secondary -> colors.textPrimary
        FintechButtonStyle.Text -> colors.brandAccent
        FintechButtonStyle.Pill -> colors.onlineLabelFg
        FintechButtonStyle.Completed -> colors.readyFg
    }
    Row(
        modifier.heightIn(min = size.buttonHeight)
            .clip(shape).background(if (enabled) background else colors.surfaceSubtle)
            .springBounce(
                enabled = enabled,
                shape = shape,
                pressOverlayColor = if (style == FintechButtonStyle.Primary || style == FintechButtonStyle.Hero) {
                    colors.lightPressOverlay
                } else {
                    colors.pressOverlay
                },
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = FintechSpacing.Md, vertical = FintechSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) foreground else colors.textTertiary) {
            ProvideTextStyle(if (compact) FintechTypography.CaptionSemiBold else FintechTypography.BodySemiBold) {
                content()
            }
        }
    }
}
