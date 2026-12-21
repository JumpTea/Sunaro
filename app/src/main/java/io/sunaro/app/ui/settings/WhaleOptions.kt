// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.WhaleMemory
import io.sunaro.app.ui.onboarding.DeepSeekSignIn
import io.sunaro.app.ui.onboarding.ModelButton
import io.sunaro.app.ui.onboarding.ModelDisclosure
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun WhaleOptions(vm: SunaroViewModel) {
    val ready by vm.whaleReady.collectAsStateWithLifecycle()
    val memory = vm.core.whaleMemory
    val saved by memory.text.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var busy by remember { mutableStateOf(false) }
    // The text and single undo step are intentionally absent from SavedState and all exports.
    var draft by remember(saved) { mutableStateOf(saved.take(WhaleMemory.LIMIT)) }
    var undo by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableIntStateOf(0) }

    fun save(value: String, revert: Boolean = false) {
        if (busy) return
        val previous = saved
        focus.clearFocus()
        busy = true
        scope.launch {
            try {
                if (memory.save(previous, value)) {
                    undo = if (!revert) previous else null
                    message = if (value.isBlank()) R.string.whale_memory_removed else R.string.whale_memory_saved
                } else message = R.string.whale_memory_error
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = R.string.whale_memory_error
            } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        Text(stringResource(if (ready) R.string.whale_bound else R.string.whale_unbound),
            style = MaterialTheme.typography.bodyMedium)
        if (!ready) DeepSeekSignIn(vm, compact = true)
        ModelDisclosure(stringResource(R.string.whale_memory_title), SunaroIcons.Memory, open, enabled = !busy) {
            focus.clearFocus()
            open = it
            if (!it) {
                draft = saved.take(WhaleMemory.LIMIT)
                message = 0
                undo = null
            }
        }
        if (!open) return@Column
        Text(stringResource(R.string.whale_memory_description), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(draft, {
            if (it.length <= WhaleMemory.LIMIT) {
                draft = it
                message = 0
                undo = null
            }
        }, Modifier.fillMaxWidth(), enabled = !busy, minLines = 2, maxLines = 6,
            placeholder = { Text(stringResource(R.string.whale_memory_hint)) },
            supportingText = { Text(stringResource(R.string.whale_memory_counter, draft.length, WhaleMemory.LIMIT)) })
        ModelButton(stringResource(R.string.whale_memory_save), SunaroIcons.Check,
            enabled = !busy && draft.isNotBlank() && saved != draft.trim()) { save(draft) }
        if (saved.isNotBlank()) ModelButton(stringResource(R.string.whale_memory_clear), SunaroIcons.Trash,
            primary = false, enabled = !busy) { save("") }
        if (message != 0) Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall)
        undo?.let { value ->
            ModelButton(stringResource(R.string.whale_memory_undo), SunaroIcons.Undo,
                primary = false, enabled = !busy) { save(value, revert = true) }
        }
    }
}
