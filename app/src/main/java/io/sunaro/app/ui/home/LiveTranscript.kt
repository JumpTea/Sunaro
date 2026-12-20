// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.sunaro.app.R

/** Keep the latest spoken line visible. Full text uses the parent scroller and leaves the dock fixed. */
@Composable
internal fun ColumnScope.LiveTranscript(text: String, ink: Color, assistant: Boolean) {
    val style = if (assistant) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium
    val maxHeight = with(LocalDensity.current) { style.lineHeight.toDp() * (if (assistant) 4 else 2) + 2.dp }
    val scroll = rememberScrollState()
    var expanded by remember { mutableStateOf(false) }
    val overflows by remember(scroll) { derivedStateOf { scroll.maxValue in 1 until Int.MAX_VALUE } }
    Text(
        text = text,
        style = style,
        color = ink.copy(alpha = if (assistant) .92f else .72f),
        textAlign = TextAlign.Center,
        modifier = if (expanded) Modifier else Modifier.heightIn(max = maxHeight)
            .verticalScroll(scroll, enabled = false, reverseScrolling = true)
    )
    if (expanded || overflows) {
        TextButton({ expanded = !expanded }) {
            Text(stringResource(if (expanded) R.string.home_caption_collapse else R.string.home_caption_expand))
        }
    }
}
