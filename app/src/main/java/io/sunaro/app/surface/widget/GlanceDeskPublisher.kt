// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import io.sunaro.app.core.desk.DeskSnapshot
import io.sunaro.app.core.desk.SurfacePublisher
import kotlinx.coroutines.CancellationException

class GlanceDeskPublisher(private val context: Context) : SurfacePublisher {
    override suspend fun publish(snapshot: DeskSnapshot) {
        try {
            SunaroDeskWidget().updateAll(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next snapshot or explicit refresh will update the host.
        }
    }

    suspend fun refreshOnly() {
        try {
            SunaroDeskWidget().updateAll(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next snapshot will also update the host.
        }
    }
}
