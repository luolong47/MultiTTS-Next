package com.multitts.next.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechSpacing
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val ScrollbarMinThumb = 32.dp
private val ScrollbarWidth = 4.dp
private val ScrollbarDragWidth = 7.dp

internal val LazyListScrollbarGutter = FintechSpacing.Md

@Composable
internal fun Modifier.lazyListScrollbar(state: LazyListState): Modifier {
    val colors = LocalFintechColors.current
    val metrics by remember(state) { derivedStateOf { state.scrollbarMetrics() } }
    val span by animateFloatAsState(metrics.visibleSpan, FintechMotion.FadeOut(), label = "scrollbar span")
    var drag by remember(state) { mutableStateOf<ScrollbarMetrics?>(null) }
    var dragProgress by remember(state) { mutableFloatStateOf(0f) }
    var visible by remember(state) { mutableStateOf(false) }
    val canScroll by remember(state) { derivedStateOf { state.canScrollBackward || state.canScrollForward } }
    val active = state.isScrollInProgress || drag != null
    LaunchedEffect(state, canScroll, active) {
        if (canScroll && active) {
            visible = true
        } else {
            if (canScroll && visible) delay(950)
            visible = false
        }
    }
    val alpha by animateFloatAsState(if (visible && canScroll) 1f else 0f, FintechMotion.FadeIn(), label = "scrollbar alpha")
    val width by animateDpAsState(
        if (drag != null) ScrollbarDragWidth else ScrollbarWidth,
        FintechMotion.QuickFade(),
        label = "scrollbar width"
    )

    val targets = remember(state) { Channel<ScrollTarget>(Channel.CONFLATED) }
    LaunchedEffect(state) {
        for (target in targets) {
            withFrameNanos { }
            state.scrollToFraction(targets.tryReceive().getOrNull() ?: target)
        }
    }

    return drawWithContent {
        drawContent()
        if (canScroll && alpha > 0f) {
            val thumb = drag ?: metrics.copy(visibleSpan = span)
            val height = thumb.height(size.height, ScrollbarMinThumb.toPx())
            val top = (size.height - height) * (if (drag == null) thumb.progress else dragProgress)
            val widthPx = width.toPx()
            drawRoundRect(
                color = colors.textSecondary.copy(alpha = alpha * if (drag == null) 0.56f else 0.90f),
                topLeft = Offset(size.width - (LazyListScrollbarGutter.toPx() + widthPx) / 2f, top),
                size = Size(widthPx, height),
                cornerRadius = CornerRadius(widthPx / 2)
            )
        }
    }.pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!canScroll || alpha < 0.15f || down.isConsumed ||
                down.position.x !in (size.width - LazyListScrollbarGutter.toPx())..size.width.toFloat()
            ) return@awaitEachGesture

            val thumb = metrics.copy(visibleSpan = span)
            val travel = size.height - thumb.height(size.height.toFloat(), ScrollbarMinThumb.toPx())
            val top = travel * thumb.progress
            if (travel <= 0f || down.position.y !in top..(top + size.height - travel)) return@awaitEachGesture

            down.consume()
            dragProgress = thumb.progress
            drag = thumb
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) break
                    change.consume()
                    val progress = (thumb.progress + (change.position.y - down.position.y) / travel).coerceIn(0f, 1f)
                    if (progress != dragProgress) {
                        dragProgress = progress
                        targets.trySend(ScrollTarget(progress, thumb.visibleSpan))
                    }
                    if (!change.pressed) break
                }
            } finally {
                drag = null
            }
        }
    }
}

private data class ScrollbarMetrics(val count: Int, val visibleSpan: Float, val progress: Float) {
    fun height(track: Float, minimum: Float): Float =
        (track * visibleSpan / count.coerceAtLeast(1)).coerceIn(minimum.coerceAtMost(track), track)
}

private fun LazyListState.scrollbarMetrics(): ScrollbarMetrics {
    val layout = layoutInfo
    val count = layout.totalItemsCount
    val first = layout.visibleItemsInfo.firstOrNull { it.index == firstVisibleItemIndex }
    val last = layout.visibleItemsInfo.lastOrNull()
    if (first == null || last == null) return ScrollbarMetrics(count, 0f, 0f)

    // Express both hidden ends in item units. Each end moves monotonically even when row heights differ.
    val before = if (canScrollBackward) first.index + (firstVisibleItemScrollOffset.toFloat() /
        (first.size + layout.mainAxisItemSpacing).coerceAtLeast(1)).coerceIn(0f, 1f) else 0f
    val remainingInLast = (last.offset + last.size - (layout.viewportEndOffset - layout.afterContentPadding))
        .toFloat() / last.size.coerceAtLeast(1)
    val after = if (canScrollForward) count - last.index - 1 + remainingInLast.coerceIn(0f, 1f) else 0f
    val hidden = before + after
    return ScrollbarMetrics(count, (count - hidden).coerceAtLeast(0f), if (hidden > 0f) before / hidden else 0f)
}

private data class ScrollTarget(val progress: Float, val visibleSpan: Float)

private fun LazyListState.scrollToFraction(target: ScrollTarget) {
    val count = layoutInfo.totalItemsCount
    if (count == 0) return
    when (target.progress) {
        0f -> requestScrollToItem(0)
        1f -> requestScrollToItem(count - 1, Int.MAX_VALUE / 2)
        else -> {
            val position = target.progress * (count - target.visibleSpan).coerceAtLeast(0f)
            val index = position.toInt().coerceAtMost(count - 1)
            val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
            val offset = if (item == null) 0 else ((position - index) * item.size).roundToInt()
            requestScrollToItem(index, offset)
        }
    }
}
