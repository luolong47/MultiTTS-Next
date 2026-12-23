package com.multitts.next.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.multitts.next.model.VoicePack
import com.multitts.next.ui.theme.FintechElevation
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechStroke
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.LocalFintechColors

private val FilterHeight = 32.dp
private val FilterPillVerticalPadding = 6.dp

@Composable
internal fun VoiceSourceFilters(
    packs: List<VoicePack>,
    selectedPackId: String?,
    horizontalPadding: Dp = FintechSpacing.None,
    unselectedBackground: Color = LocalFintechColors.current.surfaceWhite,
    onSelect: (String?) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = horizontalPadding, vertical = FintechSpacing.Xs),
        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
    ) {
        QuickFilterPill("全部来源", selectedPackId == null, unselectedBackground) { onSelect(null) }
        packs.forEach { pack ->
            QuickFilterPill(pack.name, selectedPackId == pack.packId, unselectedBackground) { onSelect(pack.packId) }
        }
    }
}

@Composable
internal fun QuickFilterPill(
    label: String,
    selected: Boolean,
    unselectedBackground: Color = LocalFintechColors.current.surfaceWhite,
    onClick: () -> Unit
) {
    val colors = LocalFintechColors.current
    val shape = RoundedCornerShape(FintechRadii.Pill)
    val border = if (selected) null else colors.floatingBorder
    Box(
        modifier = Modifier
            .shadow(
                if (selected) FintechElevation.Control else FintechElevation.Low,
                shape,
                ambientColor = colors.shadowAmbient,
                spotColor = colors.shadowSpot
            )
            .clip(shape)
            .background(if (selected) colors.brandSolid else unselectedBackground)
            .then(if (border != null) Modifier.border(FintechStroke.Hairline, border, shape) else Modifier)
            .semantics { this.selected = selected }
            .springBounce(
                shape = shape,
                pressOverlayColor = if (selected) colors.lightPressOverlay else colors.pressOverlay
            ) { onClick() }
            .heightIn(min = FilterHeight)
            .padding(horizontal = FintechSpacing.Md, vertical = FilterPillVerticalPadding),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = FintechTypography.CaptionSemiBold,
            color = if (selected) colors.onBrand else colors.textSecondary,
            maxLines = 1
        )
    }
}
