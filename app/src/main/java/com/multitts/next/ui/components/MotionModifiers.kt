package com.multitts.next.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.FintechElevation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private val SegmentedHeight = 40.dp
private val SegmentedInset = 3.dp
private val SwitchThumbInset = 2.dp

/**
 * 动效 5：按钮/卡片按压物理弹性压缩 (scale + 严格贴合形状的微亮/微暗按压反馈)，释放时触发轻微超调回弹
 */
fun Modifier.springBounce(
    enabled: Boolean = true,
    pressedScale: Float = FintechMotion.PressScale,
    shape: Shape? = null,
    pressOverlayColor: Color = Color.Unspecified,
    role: Role? = null,
    onClickLabel: String? = null,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val overlay = if (pressOverlayColor == Color.Unspecified) LocalFintechColors.current.pressOverlay else pressOverlayColor
    springPressEffect(interactionSource, enabled, pressedScale, shape, overlay)
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            role = role,
            onClickLabel = onClickLabel,
            onClick = onClick
        )
}

@Composable
internal fun Modifier.springPressEffect(
    interactionSource: MutableInteractionSource,
    enabled: Boolean,
    pressedScale: Float,
    shape: Shape?,
    pressOverlayColor: Color
): Modifier {
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) pressedScale else 1f,
        animationSpec = if (isPressed) FintechMotion.Snappy() else FintechMotion.Gentle(),
        label = "springScale"
    )

    val overlayAlpha by animateFloatAsState(
        targetValue = if (isPressed && enabled) pressOverlayColor.alpha else 0f,
        animationSpec = FintechMotion.QuickFade(),
        label = "pressOverlay"
    )

    val base = this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
    val clipped = if (shape != null) base.clip(shape) else base

    return clipped
        .drawWithCache {
            val outline = shape?.createOutline(size, layoutDirection, this)
            onDrawWithContent {
                drawContent()
                if (overlayAlpha > 0.002f) {
                    val color = pressOverlayColor.copy(alpha = overlayAlpha)
                    if (outline != null) {
                        drawOutline(outline = outline, color = color)
                    } else {
                        drawRect(color = color)
                    }
                }
            }
        }
}

/**
 * 统一四个主页面的顺滑越界拉伸回弹容器：
 * - 长列表（声音/设置）在滑到顶部或底部继续拖曳时接管越界量并平滑拉伸回弹
 * - 短列表（工坊/引擎/搜索筛选后）即使内容未超过一屏，上下滑动也可同样顺滑拉伸回弹
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ElasticOverscrollBox(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    showScrollbar: Boolean = true,
    overscrollPx: Animatable<Float, AnimationVector1D> = remember { Animatable(0f) },
    allowTopOverscroll: () -> Boolean = { true },
    onShortListPreDrag: (dy: Float) -> Float = { 0f },
    onShortListDragEnd: (velocityY: Float) -> Unit = {},
    content: @Composable BoxScope.() -> Unit
) {
    val scope = rememberCoroutineScope()
    val latestAllowTopOverscroll by rememberUpdatedState(allowTopOverscroll)
    val latestOnShortListPreDrag by rememberUpdatedState(onShortListPreDrag)
    val latestOnShortListDragEnd by rememberUpdatedState(onShortListDragEnd)
    val shortListVelocity = remember { VelocityTracker() }
    val canScroll by remember(listState) {
        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
    }

    fun applyDampedDelta(rawDy: Float) {
        val cur = overscrollPx.value
        val resistance = 0.42f / (1f + abs(cur) / 240f)
        val next = (cur + rawDy * resistance).coerceIn(-340f, 340f)
        scope.launch { overscrollPx.snapTo(next) }
    }

    fun releaseSpring() {
        if (abs(overscrollPx.value) > 0.5f) {
            scope.launch {
                overscrollPx.animateTo(
                    targetValue = 0f,
                    animationSpec = FintechMotion.Gentle()
                )
            }
        }
    }

    val nestedConnection = remember(listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val cur = overscrollPx.value
                val dy = available.y
                if (cur > 0.5f && dy < 0f) {
                    val consumed = maxOf(dy, -cur / 0.42f)
                    val next = (cur + dy * 0.6f).coerceAtLeast(0f)
                    scope.launch { overscrollPx.snapTo(next) }
                    return Offset(0f, consumed)
                }
                if (cur < -0.5f && dy > 0f) {
                    val consumed = minOf(dy, -cur / 0.42f)
                    val next = (cur + dy * 0.6f).coerceAtMost(0f)
                    scope.launch { overscrollPx.snapTo(next) }
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                if (dy > 0f && !listState.canScrollBackward && latestAllowTopOverscroll()) {
                    applyDampedDelta(dy)
                    return Offset(0f, dy)
                }
                if (dy < 0f && !listState.canScrollForward) {
                    applyDampedDelta(dy)
                    return Offset(0f, dy)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                releaseSpring()
                return Velocity.Zero
            }
        }
    }

    CompositionLocalProvider(LocalOverscrollConfiguration provides null) {
        val scrollbar = if (showScrollbar) Modifier.lazyListScrollbar(listState) else Modifier
        val gutter = if (showScrollbar) Modifier.absolutePadding(right = LazyListScrollbarGutter) else Modifier
        Box(
            modifier = modifier
                .clipToBounds()
                .then(scrollbar)
                .nestedScroll(nestedConnection)
                .pointerInput(canScroll) {
                    if (!canScroll) {
                        detectVerticalDragGestures(
                            onDragStart = { shortListVelocity.resetTracking() },
                            onDragEnd = {
                                releaseSpring()
                                latestOnShortListDragEnd(shortListVelocity.calculateVelocity().y)
                            },
                            onDragCancel = {
                                releaseSpring()
                                latestOnShortListDragEnd(0f)
                            },
                            onVerticalDrag = { change, dragAmount ->
                                if (dragAmount == 0f) return@detectVerticalDragGestures
                                shortListVelocity.addPosition(change.uptimeMillis, change.position)
                                val parentConsumed = latestOnShortListPreDrag(dragAmount)
                                val remain = dragAmount - parentConsumed
                                if (abs(remain) > 0.1f) {
                                    if (remain < 0f || latestAllowTopOverscroll()) {
                                        applyDampedDelta(remain)
                                    }
                                }
                            }
                        )
                    }
                },
            propagateMinConstraints = true
        ) {
            Box(
                modifier = gutter
                    .graphicsLayer {
                        val amount = overscrollPx.value
                        if (abs(amount) > 0.5f) {
                            val norm = (abs(amount) / 340f).coerceIn(0f, 1f)
                            scaleY = 1f + 0.068f * norm
                            transformOrigin = TransformOrigin(0.5f, if (amount >= 0f) 0f else 1f)
                            translationY = amount * 0.12f
                        }
                    },
                propagateMinConstraints = true,
                content = content
            )
        }
    }
}

/**
 * 动效 4：列表元素入场交错动画 (Stagger Delay + Spring Cascade)
 * 仅在列表初次呈现/切换条件后的前 420ms 内触发，后续快速滚动滑出的 item 零延迟即时展示
 */
fun Modifier.staggeredCascade(
    index: Int,
    triggerKey: Any? = Unit,
    cascadeEpochMs: Long = 0L,
    play: Boolean = true
): Modifier = composed {
    val shouldAnimate = remember(triggerKey, index) {
        val elapsed = System.currentTimeMillis() - cascadeEpochMs
        index < 10 && (!play || elapsed < 420L)
    }
    if (!shouldAnimate) return@composed this

    val offsetY = remember(triggerKey, index) { Animatable(22f) }
    val alpha = remember(triggerKey, index) { Animatable(0f) }

    LaunchedEffect(triggerKey, index, play) {
        if (!play) return@LaunchedEffect
        val delayMs = (index * 28L)
        if (delayMs > 0) delay(delayMs)
        launch {
            offsetY.animateTo(
                targetValue = 0f,
                animationSpec = FintechMotion.Gentle()
            )
        }
        launch {
            alpha.animateTo(
                targetValue = 1f,
                animationSpec = FintechMotion.FadeIn()
            )
        }
    }

    this.graphicsLayer {
        translationY = offsetY.value
        this.alpha = alpha.value
    }
}

/**
 * iOS 风格纯绿平滑开关（带弹簧滑块和轻微形变）
 */
@Composable
fun IosSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    enabled: Boolean = true,
    size: ControlSize = ControlSize.Standard
) {
    val colors = LocalFintechColors.current
    val trackWidth = size.switchWidth
    val trackHeight = size.switchHeight
    val thumbInset = SwitchThumbInset
    val thumbSize = trackHeight - thumbInset * 2
    val interactionSource = remember { MutableInteractionSource() }
    val trackColor by animateColorAsState(
        targetValue = if (checked) colors.switchOn else colors.surfaceSubtle,
        animationSpec = FintechMotion.FadeIn(),
        label = "switchTrack"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) trackWidth - thumbSize - thumbInset else thumbInset,
        animationSpec = FintechMotion.Gentle(),
        label = "switchThumb"
    )

    Box(
        modifier = modifier
            .size(FintechDimensions.TouchTarget)
            .then(if (onCheckedChange == null) Modifier else Modifier.toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = interactionSource,
                indication = null,
                onValueChange = onCheckedChange
            ))
            .then(if (contentDescription == null) Modifier else Modifier.semantics {
                this.contentDescription = contentDescription
            }),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(trackWidth)
                .height(trackHeight)
                .alpha(if (enabled) 1f else 0.55f)
                .clip(RoundedCornerShape(FintechRadii.Pill))
                .background(trackColor)
                .springPressEffect(
                    interactionSource = interactionSource,
                    enabled = enabled,
                    pressedScale = FintechMotion.SwitchPressScale,
                    shape = RoundedCornerShape(FintechRadii.Pill),
                    pressOverlayColor = colors.pressOverlay
                )
        ) {
            Box(
                modifier = Modifier
                    .padding(top = thumbInset)
                    .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                    .size(thumbSize)
                    .shadow(FintechElevation.Low, CircleShape, ambientColor = colors.shadowAmbient, spotColor = colors.shadowSpot)
                    .clip(CircleShape)
                    .background(colors.onBrand)
            )
        }
    }
}

/**
 * iOS 风格滑动白色胶囊分段控制器（物理弹簧滑块）
 */
@Composable
fun IosSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalFintechColors.current
    val safeIndex = selectedIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(SegmentedHeight)
            .clip(RoundedCornerShape(FintechRadii.Control))
            .background(colors.surfaceSubtle)
            .padding(SegmentedInset)
    ) {
        val segmentWidth: Dp = maxWidth / items.size.coerceAtLeast(1)
        val indicatorOffset by animateDpAsState(
            targetValue = segmentWidth * safeIndex,
            animationSpec = FintechMotion.Gentle(),
            label = "segSlide"
        )

        // 滑动白色胶囊块
        Box(
            modifier = Modifier
                .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                .width(segmentWidth)
                .fillMaxHeight()
                .shadow(FintechElevation.Low, RoundedCornerShape(FintechRadii.Tag), ambientColor = colors.shadowAmbient, spotColor = colors.shadowSpot)
                .clip(RoundedCornerShape(FintechRadii.Tag))
                .background(colors.surfaceWhite)
        )

        Row(modifier = Modifier.fillMaxWidth().fillMaxHeight().selectableGroup()) {
            items.forEachIndexed { index, label ->
                val isSelected = index == safeIndex
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(FintechRadii.Tag))
                        .semantics { selected = isSelected }
                        .springBounce(shape = RoundedCornerShape(FintechRadii.Tag), role = Role.Tab) { onSelected(index) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = FintechTypography.Body,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) colors.textPrimary else colors.textSecondary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
