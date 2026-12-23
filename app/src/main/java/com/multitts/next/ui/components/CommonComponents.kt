package com.multitts.next.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.unit.dp
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechStroke


private val EqualizerHeight = 13.dp
private val EqualizerBarWidth = 2.5.dp
private val BadgeHeight = 18.dp
private val CompactBadgeHeight = 16.dp
private val PillCorner = 5.dp
private val SpecTagCorner = 4.dp
private val PillHorizontalPadding = 6.dp
private val SpecTagHorizontalPadding = 5.dp

@Composable
fun EqualizerBars(
    color: Color = LocalFintechColors.current.onBrand,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "eq")
    val h1 by transition.animateFloat(
        initialValue = 0.3f, targetValue = 1f,
        animationSpec = infiniteRepeatable(FintechMotion.EqualizerPulse(320), RepeatMode.Reverse),
        label = "b1"
    )
    val h2 by transition.animateFloat(
        initialValue = 0.95f, targetValue = 0.25f,
        animationSpec = infiniteRepeatable(FintechMotion.EqualizerPulse(410), RepeatMode.Reverse),
        label = "b2"
    )
    val h3 by transition.animateFloat(
        initialValue = 0.45f, targetValue = 0.9f,
        animationSpec = infiniteRepeatable(FintechMotion.EqualizerPulse(280), RepeatMode.Reverse),
        label = "b3"
    )
    Row(
        modifier = modifier.height(EqualizerHeight),
        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Xs),
        verticalAlignment = Alignment.Bottom
    ) {
        listOf(h1, h2, h3).forEach { fraction ->
            Box(
                modifier = Modifier
                    .width(EqualizerBarWidth)
                    .height(EqualizerHeight * fraction)
                    .clip(RoundedCornerShape(FintechRadii.Tag))
                    .background(color)
            )
        }
    }
}

@Composable
fun SoftPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(BadgeHeight)
            .clip(RoundedCornerShape(PillCorner))
            .background(containerColor)
            .padding(horizontal = PillHorizontalPadding),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = FintechTypography.Pill.copy(
                platformStyle = PlatformTextStyle(includeFontPadding = false)
            ),
            color = contentColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * 极简元数据微标签（如“讯飞配音”、“24kHz”），以轻边框小号字与旁白/对话大状态标签清晰区隔
 */
@Composable
fun MiniSpecTag(
    text: String,
    modifier: Modifier = Modifier
) {
    val colors = LocalFintechColors.current
    Box(
        modifier = modifier
            .height(CompactBadgeHeight)
            .clip(RoundedCornerShape(SpecTagCorner))
            .background(colors.surfaceSubtle.copy(alpha = 0.6f))
            .border(FintechStroke.Hairline, colors.hairline, RoundedCornerShape(SpecTagCorner))
            .padding(horizontal = SpecTagHorizontalPadding),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = FintechTypography.SpecTag.copy(
                platformStyle = PlatformTextStyle(includeFontPadding = false)
            ),
            color = colors.textSecondary,
            maxLines = 1,
            softWrap = false
        )
    }
}
