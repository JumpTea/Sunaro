// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.hub

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.hub.replayHubDemo

@Composable
internal fun HubDemo() {
    var down by remember { mutableStateOf(true) }
    var drift by remember { mutableStateOf(false) }
    val demo = remember(down, drift) { replayHubDemo(down, drift) }
    Small(stringResource(R.string.hub_demo_data))
    Text(stringResource(R.string.hub_demo_count, demo.visible, demo.folded))
    TextButton(onClick = { down = !down }) {
        Text(stringResource(if (down) R.string.hub_flip_up else R.string.hub_flip_down))
    }
    Small(stringResource(R.string.hub_demo_labels))
    demo.review?.let { review ->
        Text(stringResource(R.string.hub_demo_outcome, review.before.total, review.after.total,
            stringResource(if (review.passed) R.string.hub_pending_review else R.string.hub_eliminate)))
        TextButton(onClick = { drift = !drift }) {
            Text(stringResource(if (drift) R.string.hub_stable else R.string.hub_drift))
        }
    }
}
