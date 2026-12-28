// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import io.sunaro.app.core.profile.UserProfileBase
import org.junit.Assert.*
import org.junit.Test

class MemoryPrivacyAuditTest {

    @Test fun diagnosesSensitiveContentWithoutEchoingRawSecretAndExportsRedactedReport() {
        val secret = "sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4"
        val grant = LetterAccess(destination = "dest", cloudSince = 10L, initiativeLevel = 2)
        val memory = PartnerMemory(
            since = 10L,
            destination = "dest",
            saved = listOf(
                NimMemory("回复请简洁", 100L, "id-1", suggested = false, source = MemorySource.MANUAL.key, taskScope = MemoryTaskScope.GENERAL.key),
                NimMemory("我的邮件密钥是 $secret", 200L, "id-2", suggested = false, source = MemorySource.LEARNED.key, taskScope = MemoryTaskScope.MAIL.key),
                NimMemory("上午不要排会议", 300L, "id-3", suggested = false, source = MemorySource.MANUAL.key, taskScope = MemoryTaskScope.AGENDA.key)
            )
        )
        val report = MemoryPrivacyAudit.diagnose(memory, grant, emptyList(), sharingAllowed = false, profileBase = UserProfileBase())
        assertFalse(report.healthy)
        assertEquals(1, report.findings.size)
        assertFalse(secret in report.findings.first().detail)
        assertEquals(2, report.manualCount)
        assertEquals(1, report.learnedCount)
        assertEquals(1, report.scopeCounts[MemoryTaskScope.MAIL])

        val audit = NimMemoryAudit.inspect(memory, grant, emptyList(), sharingAllowed = false)
        val markdown = MemoryPrivacyAudit.exportMarkdown(report, audit)
        assertTrue(markdown.contains("隐私体检报告"))
        assertTrue(markdown.contains(NimMemoryAudit.BOUNDARY_NOTE))
        assertFalse(secret in markdown)

        // Scoped and origin cleanups stay strictly targeted.
        val withoutMail = memory.clearByScope(MemoryTaskScope.MAIL)
        assertEquals(2, withoutMail.saved.size)
        assertTrue(withoutMail.saved.none { it.resolvedScope() == MemoryTaskScope.MAIL })

        val manualOnly = memory.clearByOrigin(learnedOnly = true)
        assertEquals(2, manualOnly.saved.size)
        assertTrue(manualOnly.saved.all { it.resolvedSource() == MemorySource.MANUAL })
    }
}
