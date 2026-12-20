// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.agent.DshGoBridge
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.digest.NOTIFICATION_TAP_SERVICE_CLASS
import io.sunaro.app.core.world.MqttConfig
import io.sunaro.app.plugins.infotap.NotificationTapService
import io.sunaro.app.plugins.world.MqttAdapter
import org.junit.Assert.assertEquals
import org.junit.Test

class SunaroIdentityTest {
    @Test
    fun previewChangesOnlyApplicationIdAndRetainsServiceNamespace() {
        assertEquals(if (BuildConfig.PREVIEW) "io.sunaro.app.preview" else "io.sunaro.app", BuildConfig.APPLICATION_ID)
        assertEquals(NotificationTapService::class.java.name, NOTIFICATION_TAP_SERVICE_CLASS)
        assertEquals("io.sunaro.app.plugins.infotap.NotificationTapService", NOTIFICATION_TAP_SERVICE_CLASS)
    }

    @Test
    fun structuredHandoffAndWidgetUseSunaroExtras() {
        assertEquals("io.sunaro.extra.AGENT_TASK", DshGoBridge.EXTRA_AGENT_TASK)
        assertEquals("io.sunaro.extra.TASK_KIND", DshGoBridge.EXTRA_TASK_KIND)
        assertEquals("io.sunaro.extra.SOURCE_PACKAGE", DshGoBridge.EXTRA_SOURCE_PACKAGE)
        assertEquals("io.sunaro.extra.OPEN_TARGET", DeskLaunchContract.EXTRA_OPEN_TARGET)
    }

    @Test
    fun mqttDefaultsAndEmptyPrefixesPublishToTheSameTopic() {
        assertEquals("sunaro", MqttConfig().topicPrefix)
        for (prefix in listOf(MqttConfig().topicPrefix, "", "/")) {
            assertEquals("sunaro/lamp/set", MqttAdapter.resolvePublishTopic(prefix, "lamp", null))
        }
    }
}
