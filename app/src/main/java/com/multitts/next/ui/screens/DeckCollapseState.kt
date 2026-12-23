package com.multitts.next.ui.screens

import androidx.compose.animation.core.animate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import com.multitts.next.ui.theme.FintechMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class DeckCollapseState(initiallyCollapsed: Boolean, private val scope: CoroutineScope) {
    var progress by mutableFloatStateOf(if (initiallyCollapsed) 1f else 0f)
        private set
    var collapsed = initiallyCollapsed
        private set
    private var dragging = false
    private var animation: Job? = null

    fun dragHandle(deltaY: Float, height: Float) {
        val overPull = (progress <= 0f && deltaY > 0f) || (progress >= 1f && deltaY < 0f)
        drag(deltaY * if (overPull) 0.28f else 1f, height, -0.18f..1.06f)
    }

    fun dragAtListEdge(deltaY: Float, height: Float): Float =
        if (deltaY > 0f && progress > 0f) drag(deltaY, height, 0f..1f) else 0f

    private fun drag(deltaY: Float, height: Float, range: ClosedFloatingPointRange<Float>): Float {
        if (height <= 0f) return 0f
        animation?.cancel()
        dragging = true
        val before = progress
        progress = (progress - deltaY / height).coerceIn(range)
        return (before - progress) * height
    }

    fun finish(velocityY: Float, velocityThreshold: Float, onChange: (Boolean) -> Unit) {
        if (!dragging) return
        val target = when {
            velocityY < -velocityThreshold -> true
            velocityY > velocityThreshold -> false
            else -> progress >= 0.5f
        }
        settle(target, onChange)
    }

    fun cancel() {
        if (dragging) settle(collapsed)
    }

    fun settle(target: Boolean, onChange: (Boolean) -> Unit = {}) {
        dragging = false
        val changed = collapsed != target
        collapsed = target
        if (changed) onChange(target)
        animation?.cancel()
        animation = scope.launch {
            animate(progress, if (target) 1f else 0f, animationSpec = FintechMotion.Gentle()) { value, _ ->
                progress = value
            }
        }
    }
}
