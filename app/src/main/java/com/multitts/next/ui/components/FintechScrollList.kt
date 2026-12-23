package com.multitts.next.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import com.multitts.next.ui.theme.FintechSpacing

@Composable
fun FintechScrollList(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    showScrollbar: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = FintechSpacing.Page),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    overscrollPx: Animatable<Float, AnimationVector1D> = remember { Animatable(0f) },
    allowTopOverscroll: () -> Boolean = { true },
    onShortListPreDrag: (dy: Float) -> Float = { 0f },
    onShortListDragEnd: (velocityY: Float) -> Unit = {},
    content: LazyListScope.() -> Unit
) {
    val listPadding = if (showScrollbar) {
        val direction = LocalLayoutDirection.current
        PaddingValues.Absolute(
            left = contentPadding.calculateLeftPadding(direction),
            top = contentPadding.calculateTopPadding(),
            // ElasticOverscrollBox already reserves the physical right gutter.
            right = (contentPadding.calculateRightPadding(direction) - LazyListScrollbarGutter)
                .coerceAtLeast(FintechSpacing.None),
            bottom = contentPadding.calculateBottomPadding()
        )
    } else {
        contentPadding
    }
    ElasticOverscrollBox(
        listState = listState,
        modifier = modifier.fillMaxWidth(),
        showScrollbar = showScrollbar,
        overscrollPx = overscrollPx,
        allowTopOverscroll = allowTopOverscroll,
        onShortListPreDrag = onShortListPreDrag,
        onShortListDragEnd = onShortListDragEnd
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = listPadding,
            verticalArrangement = verticalArrangement,
            content = content
        )
    }
}
