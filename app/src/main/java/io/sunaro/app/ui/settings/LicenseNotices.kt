// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal fun LicenseNotices(narrow: Boolean = false) {
    var visible by remember { mutableStateOf(false) }
    val title = stringResource(R.string.community_licenses)
    val tap = rememberActionHaptic()
    AuthorCardRow(
        icon = SunaroIcons.Note,
        title = title,
        value = "AGPL-3.0",
        narrow = narrow,
        onClick = {
            tap()
            visible = true
        }
    )
    if (!visible) return
    val assets = LocalContext.current.assets
    val error = stringResource(R.string.community_license_error)
    val content by produceState("", assets, error) {
        value = withContext(Dispatchers.IO) {
            listOf("NOTICE.txt", "AGPL-3.0.txt", "ThirdParty.txt", "Speech.txt", "Apache-2.0.txt")
                .joinToString("\n\n") { name ->
                    try {
                        assets.open("licenses/$name").bufferedReader().use { it.readText() }
                    } catch (_: IOException) {
                        "$name — $error"
                    }
                }
        }
    }
    AlertDialog(
        onDismissRequest = { visible = false },
        title = { Text(title) },
        text = {
            SelectionContainer {
                Text(
                    content,
                    Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { visible = false }) { Text(stringResource(android.R.string.ok)) }
        }
    )
}
