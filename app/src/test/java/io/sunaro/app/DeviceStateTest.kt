// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.DeferralPermission
import io.sunaro.app.core.device.*
import org.junit.Assert.*
import org.junit.Test

class DeviceStateTest {
    @Test fun noSamplingWithoutPermission() {
        assertEquals(DeferralPermission.UNDECIDED, CoreSettings().memoryDeferral)
        for (option in listOf(DeferralPermission.UNDECIDED, DeferralPermission.DECLINED)) {
            assertFalse(shouldDeferMemory(option) { error("Unexpected sample") })
        }
    }

    @Test fun reevaluatesAtEachTrigger() {
        val allow = DeferralPermission.ALLOWED
        assertTrue(shouldDeferMemory(allow) { DeviceState(percent = 20, plugged = false) })
        assertFalse(shouldDeferMemory(allow) { DeviceState(percent = 20, plugged = true) })
        assertFalse(shouldDeferMemory(allow) { DeviceState() })
        assertFalse(shouldDeferMemory(allow) { DeviceState(percent = 21, thermal = 1, storageFree = 1073741824L) })
        for (state in listOf(DeviceState(saver = true), DeviceState(thermal = 2),
            DeviceState(memoryPressure = true), DeviceState(storageFree = 1073741823L))) {
            assertTrue(shouldDeferMemory(allow) { state })
        }
    }

    @Test fun localQueriesAreNarrow() {
        assertTrue(requestsDeviceStatus("手机现在怎么样？"))
        assertTrue(requestsDeviceStatus("查看本机状态"))
        assertFalse(requestsDeviceStatus("帮我写一个检查手机状态的脚本"))
        assertFalse(requestsDeviceStatus("关掉设备"))
    }
}
