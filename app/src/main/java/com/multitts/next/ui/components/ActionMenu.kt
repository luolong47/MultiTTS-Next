package com.multitts.next.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechStroke
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.FintechElevation

private val MenuWidth = 142.dp

private object ActionMenuPositionProvider : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val end = if (layoutDirection == LayoutDirection.Ltr) {
            anchorBounds.right - popupContentSize.width
        } else {
            anchorBounds.left
        }
        val above = anchorBounds.top - popupContentSize.height
        val below = anchorBounds.bottom
        val y = when {
            below <= maxY -> below
            above >= 0 -> above
            else -> maxY
        }
        return IntOffset(end.coerceIn(0, maxX), y.coerceIn(0, maxY))
    }
}

@Composable
fun RowActionMenu(
    visibility: MutableTransitionState<Boolean>,
    contentDescription: String,
    content: @Composable () -> Unit
) {
    val colors = LocalFintechColors.current
    val interaction = remember { MutableInteractionSource() }
    Box {
        Box(
            modifier = Modifier.size(FintechDimensions.CompactTouchTarget)
                .semantics { this.contentDescription = contentDescription }
                .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                    visibility.targetState = !visibility.targetState
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier.size(FintechDimensions.RowMenuVisual)
                    .springPressEffect(interaction, true, FintechMotion.PressScale, CircleShape, colors.pressOverlay),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.MoreVert, null, Modifier.size(FintechDimensions.Icon), tint = colors.textSecondary)
            }
        }
        ActionMenu(visibility, content = content)
    }
}

@Composable
fun ActionMenu(
    visibility: MutableTransitionState<Boolean>,
    width: Dp = MenuWidth,
    content: @Composable () -> Unit
) {
    val colors = LocalFintechColors.current
    if (visibility.currentState || visibility.targetState) {
        Popup(
            popupPositionProvider = ActionMenuPositionProvider,
            onDismissRequest = { visibility.targetState = false },
            properties = PopupProperties(focusable = true)
        ) {
            AnimatedVisibility(
                visibleState = visibility,
                enter = fadeIn(FintechMotion.FadeOut()) +
                    scaleIn(
                        initialScale = FintechMotion.MenuEnterScale,
                        transformOrigin = TransformOrigin(1f, 0f),
                        animationSpec = FintechMotion.Gentle()
                    ) +
                    expandVertically(expandFrom = Alignment.Top),
                exit = fadeOut(FintechMotion.QuickFade()) +
                    scaleOut(
                        targetScale = FintechMotion.MenuExitScale,
                        transformOrigin = TransformOrigin(1f, 0f),
                        animationSpec = FintechMotion.QuickFade()
                    ) +
                    shrinkVertically(shrinkTowards = Alignment.Top)
            ) {
                Box(
                    modifier = Modifier
                        .pointerInput(visibility) {
                            detectTapGestures { visibility.targetState = false }
                        }
                        .padding(FintechSpacing.Sm)
                ) {
                    Surface(
                        modifier = Modifier
                            .width(width)
                            .shadow(
                                elevation = FintechElevation.Popup,
                                shape = RoundedCornerShape(FintechRadii.Row),
                                ambientColor = colors.shadowAmbient,
                                spotColor = colors.shadowSpot
                            )
                            .border(FintechStroke.Hairline, colors.cardBorder, RoundedCornerShape(FintechRadii.Row))
                            .clip(RoundedCornerShape(FintechRadii.Row))
                            // Keep taps on the card's empty space from reaching the shadow padding.
                            .pointerInput(Unit) { detectTapGestures {} },
                        shape = RoundedCornerShape(FintechRadii.Row),
                        color = colors.surfaceWhite
                    ) {
                        Column(modifier = Modifier.padding(vertical = FintechSpacing.Xs)) {
                            content()
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ActionMenuItem(
    icon: ImageVector,
    label: String,
    selected: Boolean = false,
    accentColor: Color = LocalFintechColors.current.brandAccent,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val colors = LocalFintechColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FintechSpacing.Xs, vertical = FintechSpacing.Xs)
            .clip(RoundedCornerShape(FintechRadii.Control))
            .alpha(if (enabled) 1f else 0.38f)
            .springBounce(
                enabled = enabled,
                pressedScale = FintechMotion.PressScale,
                shape = RoundedCornerShape(FintechRadii.Control),
                onClick = onClick
            )
            .padding(horizontal = FintechSpacing.Sm, vertical = FintechSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) accentColor else colors.textSecondary,
            modifier = Modifier.size(FintechDimensions.IconSmall)
        )
        Text(
            text = label,
            style = FintechTypography.Body,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) accentColor else colors.textPrimary,
            modifier = Modifier.weight(1f),
            maxLines = 1
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(FintechDimensions.IconSmall)
            )
        }
    }
}
