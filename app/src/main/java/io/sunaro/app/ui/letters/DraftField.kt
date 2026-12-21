// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.sunaro.app.R

/** Keep pasted text editable. Apply the same limit to the action, never truncate the user's text. */
@Composable
internal fun DraftField(
    value: String, label: String, limit: Int, minLines: Int = 1, maxLines: Int = 1,
    invalid: Boolean = false, enabled: Boolean = true, change: (String) -> Unit
) {
    val safeLimit = limit.coerceAtLeast(0)
    val over = value.length > safeLimit
    OutlinedTextField(
        value, change, Modifier.fillMaxWidth(), minLines = minLines, maxLines = maxLines,
        singleLine = maxLines == 1, isError = over || invalid, enabled = enabled,
        label = { Text(label) },
        supportingText = if (value.length.toLong() < safeLimit.toLong() * 3L / 4L) null else {
            {
                Text(stringResource(R.string.reply_length, value.length, safeLimit),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    )
    if (over) Text(stringResource(R.string.draft_too_long, value.length - safeLimit),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error)
}
