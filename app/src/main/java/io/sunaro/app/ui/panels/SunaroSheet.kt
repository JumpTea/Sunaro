// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import io.sunaro.app.R
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.launch

// Keep inner verticalScroll overflow/flings from dragging ModalBottomSheet halfway down or dismissing it.
private val absorbInnerVerticalScroll = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        Offset(0f, available.y)
    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(0f, available.y)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SunaroSheet(
    title: String,
    onDismiss: () -> Unit,
    stableHeight: Boolean = false,
    dismissible: Boolean = true,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val canDismiss by rememberUpdatedState(dismissible)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || canDismiss })
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    var closing by remember { mutableStateOf(false) }
    fun close() {
        if (!canDismiss || closing) return
        closing = true
        scope.launch {
            try {
                sheetState.hide()
                if (!sheetState.isVisible && canDismiss) dismiss()
            } finally {
                closing = false
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = { if (canDismiss && !closing) dismiss() },
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = canDismiss),
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = SunaroRadius.xl, topEnd = SunaroRadius.xl)
    ) {
        // Handle dispatcher Back in the sheet window, before the underlying page or dock.
        BackHandler(onBack = ::close)
        Column(
            Modifier.fillMaxWidth()
                .then(if (stableHeight) Modifier.fillMaxHeight() else Modifier)
                .navigationBarsPadding()
                .imePadding()
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = SunaroSpace.gutter, end = SunaroSpace.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
            ) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                IconButton(enabled = dismissible && !closing, onClick = ::close) {
                    SunaroIcon(SunaroIcons.Close, stringResource(R.string.action_close))
                }
            }
            HairlineDivider(Modifier.alpha(if (scroll.canScrollBackward) 1f else 0f))
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                    .nestedScroll(absorbInnerVerticalScroll)
                    .verticalScroll(scroll)
                    .padding(horizontal = SunaroSpace.gutter, vertical = SunaroSpace.md),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)
            ) {
                content()
                Spacer(Modifier.height(SunaroSpace.sm))
            }
            if (footer != null) {
                HairlineDivider(Modifier.alpha(if (scroll.canScrollForward) 1f else 0f))
                Box(Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.gutter, vertical = SunaroSpace.sm)) {
                    footer()
                }
            }
        }
    }
}
