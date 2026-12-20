// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.drawer

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import io.sunaro.app.R
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.ui.theme.rememberActionHaptic

@Composable
fun RenameSessionDialog(
    meta: SessionMeta,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var title by remember(meta.id) { mutableStateOf(meta.title) }
    val tap = rememberActionHaptic()
    val clean = title.trim()
    val canRename = clean.isNotEmpty() && clean.length <= 32 && clean != meta.title
    fun confirm() {
        if (!canRename) return
        tap()
        onConfirm(clean)
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = stringResource(R.string.session_rename_title),
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it.replace('\n', ' ').replace('\r', ' ') },
                singleLine = true,
                isError = clean.length > 32,
                supportingText = {
                    Text(if (clean.length > 32) stringResource(R.string.drawer_title_too_long)
                        else stringResource(R.string.drawer_rename_limit, clean.length))
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { confirm() }),
                placeholder = { Text(stringResource(R.string.session_rename_hint)) }
            )
        },
        confirmButton = {
            TextButton(enabled = canRename, onClick = ::confirm) {
                Text(stringResource(R.string.action_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
fun DeleteSessionDialog(
    meta: SessionMeta,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val tap = rememberActionHaptic()
    var confirmed by remember(meta.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = stringResource(R.string.session_delete_title),
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Text(
                text = stringResource(
                    if (meta.scope == io.sunaro.app.core.session.SessionScope.MAIN) R.string.history_session_delete
                    else R.string.session_delete_desc, meta.title
                ),
                modifier = Modifier.verticalScroll(rememberScrollState()),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            TextButton(
                enabled = !confirmed,
                onClick = {
                    if (confirmed) return@TextButton
                    confirmed = true
                    tap()
                    onConfirm()
                    onDismiss()
                }
            ) {
                Text(
                    text = stringResource(R.string.action_delete),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
