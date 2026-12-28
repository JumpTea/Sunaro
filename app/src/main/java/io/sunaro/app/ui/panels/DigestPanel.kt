// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import io.sunaro.app.uiString
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals

@Composable
fun DigestPanel(
    vm: SunaroViewModel,
    onDismiss: () -> Unit
) {
    val digest by vm.digest.collectAsStateWithLifecycle()
    val refreshing by vm.digestRefreshing.collectAsStateWithLifecycle()
    val visuals = LocalSunaroVisuals.current
    val context = LocalContext.current
    val cardShape = visuals.shapes.card

    SunaroSheet(
        title = stringResource(R.string.panel_digest_title),
        onDismiss = onDismiss
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f), cardShape)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = digest.headline,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            digest.bullets.forEach { bullet ->
                Text(
                    text = "· $bullet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f)
                )
            }
            val modeLabel = if (digest.mode.equals("CLOUD", ignoreCase = true)) uiString(R.string.ui_digest_panel_cloud_summary) else uiString(R.string.ui_digest_panel_local_summary)
            Text(
                text = stringResource(R.string.digest_count_fmt, digest.itemCount, modeLabel),
                style = MaterialTheme.typography.labelSmall,
                color = visuals.muted
            )
        }

        PillButton(
            text = stringResource(R.string.action_refresh_digest),
            emphasized = true,
            haptic = true,
            enabled = !refreshing,
            onClick = vm::refreshDigest,
            modifier = Modifier.fillMaxWidth()
        )

        if (digest.itemCount == 0) {
            PillButton(
                text = stringResource(R.string.digest_permission_cta),
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
