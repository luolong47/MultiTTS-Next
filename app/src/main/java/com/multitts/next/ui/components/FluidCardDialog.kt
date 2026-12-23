package com.multitts.next.ui.components

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import com.multitts.next.ui.theme.FintechStroke

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.unit.dp
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.FintechElevation

private val DialogMaxWidth = 480.dp
private val CompactDialogHeight = 500.dp

@Composable
internal fun <T : Any> FluidCardDialog(
    value: T?,
    title: String,
    icon: ImageVector?,
    onDismiss: () -> Unit,
    resizeForKeyboard: Boolean = false,
    cardModifier: Modifier = Modifier,
    editorHeight: Boolean = false,
    showClose: Boolean = true,
    content: @Composable ColumnScope.(T) -> Unit
) {
    val colors = LocalFintechColors.current
    val visibility = remember { MutableTransitionState(false) }
    visibility.targetState = value != null
    var retainedValue by remember { mutableStateOf(value) }
    SideEffect { if (value != null) retainedValue = value }
    val item = value ?: retainedValue ?: return
    if (visibility.isIdle && !visibility.targetState) return

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = !resizeForKeyboard
    )) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        DisposableEffect(window, editorHeight, resizeForKeyboard) {
            if (window != null && editorHeight && resizeForKeyboard && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val attributes = window.attributes
                val fitInsetsTypes = attributes.fitInsetsTypes
                val softInputMode = attributes.softInputMode
                // Match the full-window Compose measure space to the window's inset coordinates.
                attributes.setFitInsetsTypes(0)
                window.attributes = attributes
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
                }
                onDispose {
                    val restored = window.attributes
                    restored.setFitInsetsTypes(fitInsetsTypes)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) restored.softInputMode = softInputMode
                    window.attributes = restored
                }
            } else {
                onDispose { }
            }
        }
        val keyboardOpen = resizeForKeyboard && WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val insets = when {
            editorHeight && resizeForKeyboard -> Modifier.systemBarsPadding().imePadding()
            resizeForKeyboard -> Modifier.imePadding()
            else -> Modifier
        }
        BoxWithConstraints(Modifier.fillMaxSize().then(insets),
            contentAlignment = Alignment.Center) {
            val compact = editorHeight && (keyboardOpen || maxHeight <= CompactDialogHeight)
            val editorSize = when {
                compact -> Modifier.fillMaxHeight()
                editorHeight -> Modifier.fillMaxHeight(FintechDimensions.EditorHeightFraction)
                else -> Modifier
            }
            val scrimAlpha by animateFloatAsState(if (value != null) 1f else 0f, FintechMotion.FadeOut(), label = "dialogScrim")
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = scrimAlpha }.background(colors.scrim).clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
            )
            AnimatedVisibility(
                visibleState = visibility,
                enter = fadeIn(FintechMotion.FadeIn()) + scaleIn(FintechMotion.Smooth(), initialScale = FintechMotion.DialogEnterScale),
                exit = fadeOut(FintechMotion.FadeOut()) + scaleOut(FintechMotion.Smooth(), targetScale = FintechMotion.DialogExitScale)
            ) {
                val shape = RoundedCornerShape(FintechRadii.Dialog)
                Surface(
                    modifier = cardModifier.then(editorSize).widthIn(max = DialogMaxWidth).fillMaxWidth().padding(horizontal = FintechSpacing.Page)
                        .shadow(FintechElevation.Dialog, shape, ambientColor = colors.shadowAmbient, spotColor = colors.shadowSpot),
                    color = colors.surfaceWhite,
                    border = BorderStroke(FintechStroke.Hairline, colors.cardBorder),
                    shape = shape
                ) {
                    Column(Modifier.padding(horizontal = FintechSpacing.Page,
                        vertical = if (compact) FintechSpacing.Sm else FintechSpacing.Page),
                        verticalArrangement = Arrangement.spacedBy(if (compact) FintechSpacing.Sm else FintechSpacing.Md)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (icon != null) Icon(icon, contentDescription = null, tint = colors.brandAccent)
                            Text(title, Modifier.weight(1f), style = FintechTypography.DialogTitle,
                                color = colors.textPrimary)
                            if (showClose) Box(
                                modifier = Modifier.size(FintechDimensions.RowMenuVisual).clip(CircleShape).background(colors.surfaceSubtle)
                                    .springBounce(shape = CircleShape, onClick = onDismiss),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Close, "关闭", Modifier.size(FintechDimensions.IconSmall), tint = colors.textPrimary)
                            }
                        }
                        content(item)
                    }
                }
            }
        }
    }
}

@Composable
internal fun FluidCardMessage(message: String) {
    Text(message, style = FintechTypography.Body, color = LocalFintechColors.current.textSecondary)
}

@Composable
internal fun FluidCardAction(
    label: String,
    primary: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    FintechButton(
        label, Modifier.fillMaxWidth(),
        style = if (primary) FintechButtonStyle.Primary else FintechButtonStyle.Secondary,
        enabled = enabled, onClick = onClick
    )
}

@Composable
internal fun FluidCardActions(
    confirmLabel: String,
    onCancel: () -> Unit,
    confirmEnabled: Boolean = true,
    cancelEnabled: Boolean = true,
    cancelLabel: String = "取消",
    onConfirm: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
    ) {
        FintechButton(cancelLabel, Modifier.weight(1f).fillMaxHeight(), FintechButtonStyle.Secondary,
            enabled = cancelEnabled, onClick = onCancel)
        FintechButton(confirmLabel, Modifier.weight(1f).fillMaxHeight(), enabled = confirmEnabled, onClick = onConfirm)
    }
}
