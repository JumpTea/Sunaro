// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind

internal data class DemoResult(val visible: Int, val folded: Int, val review: Trial?)

/** No access to app settings, personal data, a network client or hardware. */
internal fun replayHubDemo(faceDown: Boolean, drift: Boolean): DemoResult {
    val config = HubConfig(grants = setOf(Scene.INBOX, Scene.CONTENT, Scene.PRIORITY), since = 1, contentSince = 1)
    val sensor = HubReflex()
    val signal = Signal(Topics.HW_SENSOR, mapOf("faceDown" to if (faceDown) 1.0 else 0.0), at = 100)
    sensor.accept(config, signal, 100, 10)
    val inbox = HubInbox()
    listOf("周末见", "收到了", "请在今天 18:00 提交报告").forEachIndexed { i, text ->
        val item = InfoItem("example-$i", InfoSourceKind.NOTIFICATION, "", "", "", text, 101L + i)
        inbox.add(item, null, true, config, 105)
    }
    val brief = inbox.brief(config, emptyMap(), sensor.quiet(11))
    val values = listOf(3, 5, 6, 8, 10, 11, 1, 7, 9, 18, 4, 6, 8, 14)
    val study = Study(Decision.READING, labels = values.mapIndexed { i, lux ->
        Label(lux, lux < if (drift && i >= 10) 12 else 6)
    })
    return DemoResult(brief.cards.size, brief.folded, study.review())
}
