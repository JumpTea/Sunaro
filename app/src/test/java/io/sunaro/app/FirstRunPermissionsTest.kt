// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.AccessOptions
import org.junit.Assert.assertFalse
import org.junit.Test

class FirstRunPermissionsTest {
    @Test fun offlineUseDoesNotEnableRemoteAnalysis() {
        val a = AccessOptions()
        assertFalse(a.cloudNotifications)
        assertFalse(a.cloudDigest)
        assertFalse(a.cloudProposals)
    }

    @Test fun connectingChatDoesNotGrantExtraAccountPurposes() {
        val a = AccessOptions()
        assertFalse(a.cloudDream)
        assertFalse(a.accountDream)
        assertFalse(a.accountVision)
    }
}
