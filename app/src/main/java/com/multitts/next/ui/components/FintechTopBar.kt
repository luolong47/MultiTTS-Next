package com.multitts.next.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.LocalFintechColors

private val TopBarTitleHeight = 36.dp
private val TopBarVerticalPadding = 10.dp
private val TopBarHeight = TopBarTitleHeight + TopBarVerticalPadding * 2

@Composable
fun FintechTopBar(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TopBarHeight)
            .padding(horizontal = FintechSpacing.Page),
        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
fun FintechTopBar(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    FintechTopBar {
        FintechTopBarTitle(AnnotatedString(title), Modifier.weight(1f))
        actions()
    }
}

@Composable
fun FintechTopBarTitle(title: AnnotatedString, modifier: Modifier = Modifier) {
    Text(
        text = title,
        modifier = modifier
            .padding(vertical = TopBarVerticalPadding)
            .heightIn(min = TopBarTitleHeight)
            .semantics { heading() }
            .wrapContentHeight(),
        style = FintechTypography.PageTitle,
        color = LocalFintechColors.current.textPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}
