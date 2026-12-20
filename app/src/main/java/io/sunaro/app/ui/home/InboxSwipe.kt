// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.letters.Jelly

internal object InboxSwipe {
    fun opens(distance: Float, velocityDp: Float): Boolean {
        if (!distance.isFinite() || !velocityDp.isFinite() || velocityDp < -550f) return false
        return distance >= .24f || (distance >= .08f && velocityDp >= 850f)
    }
}

@Composable
internal fun BoxScope.InboxHint(shape: Int, fraction: () -> Float) {
    Surface(Modifier.fillMaxSize().graphicsLayer {
        val amount = fraction()
        translationX = (1f - amount) * size.width
        alpha = .90f + amount * .10f
    }, color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp) {
        Box(contentAlignment = Alignment.CenterStart) {
            Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Jelly(shape, Modifier.size(36.dp))
                Text(stringResource(R.string.nim_name), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}
