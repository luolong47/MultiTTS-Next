package com.multitts.next.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechStroke
import com.multitts.next.ui.theme.FintechElevation

private val DragHandleWidth = 36.dp

internal class FintechSectionRows {
    internal val rows = mutableListOf<Pair<Any?, @Composable (Shape) -> Unit>>()

    fun row(key: Any? = null, content: @Composable (Shape) -> Unit) {
        rows.add(key to content)
    }
}

@Composable
internal fun FintechSectionCard(
    title: String,
    count: String? = null,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
    content: FintechSectionRows.() -> Unit
) {
    val rows = FintechSectionRows().apply(content).rows
    val colors = LocalFintechColors.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
        FintechSectionLabel(title, count, action)
        FintechSectionSurface {
            Column {
                rows.forEachIndexed { index, (rowKey, row) ->
                    if (index > 0) HorizontalDivider(thickness = FintechStroke.Hairline, color = colors.hairline)
                    val top = if (index == 0) FintechRadii.Card else FintechSpacing.None
                    val bottom = if (index == rows.lastIndex) FintechRadii.Card else FintechSpacing.None
                    key(rowKey ?: index) {
                        row(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
                    }
                }
            }
        }
    }
}

@Composable
internal fun FintechSectionLabel(title: String, count: String? = null, action: (@Composable () -> Unit)? = null) {
    val colors = LocalFintechColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = FintechSpacing.Xs),
        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), style = FintechTypography.CaptionSemiBold, color = colors.textSecondary)
        if (count != null) {
            Text(count, style = FintechTypography.CaptionSemiBold, color = colors.textTertiary)
        }
        action?.invoke()
    }
}

@Composable
internal fun FintechSectionSurface(
    modifier: Modifier = Modifier,
    elevation: Dp = FintechElevation.Card,
    content: @Composable () -> Unit
) {
    val colors = LocalFintechColors.current
    val shape = RoundedCornerShape(FintechRadii.Card)
    Surface(
        modifier = modifier.fillMaxWidth().shadow(elevation, shape, ambientColor = colors.shadowAmbient,
            spotColor = colors.shadowSpot),
        shape = shape,
        color = colors.surfaceWhite,
        border = colors.floatingBorder?.let { BorderStroke(FintechStroke.Hairline, it) },
        content = content
    )
}

@Composable
internal fun FintechHeroCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalFintechColors.current
    val shape = RoundedCornerShape(FintechRadii.Card)
    Column(
        modifier.fillMaxWidth()
            .shadow(FintechElevation.RaisedCard, shape, ambientColor = colors.shadowAmbient, spotColor = colors.shadowSpot)
            .clip(shape)
            .background(Brush.linearGradient(listOf(colors.heroGradientStart, colors.heroGradientEnd)))
            .padding(FintechSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Md),
        content = content
    )
}

@Composable
internal fun DragHandle(modifier: Modifier = Modifier) {
    val colors = LocalFintechColors.current
    Box(
        modifier.width(DragHandleWidth).height(FintechSpacing.Xs)
            .background(colors.textTertiary.copy(alpha = 0.45f), RoundedCornerShape(FintechRadii.Pill))
    )
}
