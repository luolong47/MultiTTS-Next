package com.multitts.next.ui.components

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.theme.FintechDimensions

@Composable
internal fun OptionsMenu(
    label: String,
    selected: String?,
    options: List<Pair<String?, String>>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onSelect: (String?) -> Unit
) {
    val visibility = remember { MutableTransitionState(false) }
    Box(modifier) {
        FintechButton(Modifier.fillMaxWidth(), FintechButtonStyle.Secondary, ControlSize.Compact, enabled,
            onClick = { visibility.targetState = !visibility.targetState }) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        ActionMenu(visibility, width = FintechDimensions.WideMenuWidth) {
            FintechScrollList(rememberLazyListState(), Modifier.heightIn(max = FintechDimensions.OptionsMenuMaxHeight),
                showScrollbar = false, contentPadding = PaddingValues()) {
                items(options) { (id, name) ->
                    ActionMenuItem(
                        icon = if (id == selected) Icons.Rounded.Check else Icons.Rounded.ChevronRight,
                        label = name,
                        selected = id == selected,
                        onClick = {
                            visibility.targetState = false
                            onSelect(id)
                        }
                    )
                }
            }
        }
    }
}
