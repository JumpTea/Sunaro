// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import io.sunaro.app.R

@Composable
internal fun ModelFields(
    endpoint: String, onEndpoint: (String) -> Unit,
    model: String, onModel: (String) -> Unit,
    key: String, onKey: (String) -> Unit,
    saved: Boolean, vision: Boolean, enabled: Boolean = true
) {
    val focus = LocalFocusManager.current
    var revealed by remember(key.isEmpty()) { mutableStateOf(false) }
    OutlinedTextField(
        value = endpoint, onValueChange = onEndpoint, enabled = enabled,
        label = { Text(stringResource(R.string.panel_endpoint)) },
        placeholder = { Text(stringResource(if (vision) R.string.hint_vision_endpoint else R.string.hint_endpoint)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = model, onValueChange = onModel, enabled = enabled,
        label = { Text(stringResource(R.string.panel_model)) },
        placeholder = { Text(stringResource(if (vision) R.string.hint_vision_model else R.string.hint_model)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth()
    )
    val hint = when {
        vision && saved -> R.string.hint_vision_key_saved
        vision -> R.string.hint_vision_key
        saved -> R.string.hint_api_key_saved
        else -> R.string.hint_api_key
    }
    OutlinedTextField(
        value = key, onValueChange = onKey, enabled = enabled,
        label = { Text(stringResource(R.string.panel_key)) },
        supportingText = { Text(stringResource(hint)) },
        trailingIcon = {
            if (key.isNotEmpty()) TextButton(onClick = { revealed = !revealed }) {
                Text(stringResource(if (revealed) R.string.vision_hide else R.string.vision_show))
            }
        },
        visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { revealed = false; focus.clearFocus() }),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}
