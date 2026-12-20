// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.core.letters.ProjectRecipient
import org.junit.Assert.*
import org.junit.Test

class ProjectRecipientTest {
    private val service = LetterTarget("fiction", "Example")
    private val access = LetterAccess(since = 1, destination = service.id, cloudSince = 2)

    @Test fun changeOfGrantOrRecipientRequiresFreshReviewButNotNotificationToggle() {
        val draft = requireNotNull(ProjectRecipient.from(access, service))
        assertEquals(draft, ProjectRecipient.from(access.copy(notify = true), service))
        assertNotEquals(draft, ProjectRecipient.from(access.copy(cloudSince = 3), service))
        assertNotEquals(draft, ProjectRecipient.from(access.copy(destination = "second"), service.copy(id = "second")))
    }

    @Test fun disabledStaleOrUnavailableServiceDoesNotAcceptProjectMaterials() {
        assertNull(ProjectRecipient.from(access, null))
        assertNull(ProjectRecipient.from(access.offline(), service))
        assertNull(ProjectRecipient.from(access.copy(since = 0), service))
        assertNull(ProjectRecipient.from(access.copy(cloudSince = 0), service))
        assertNull(ProjectRecipient.from(access.copy(destination = "other"), service))
    }
}
