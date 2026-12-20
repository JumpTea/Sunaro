// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.Instrumentation
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.core.CoreHost
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.MainActivity
import io.sunaro.app.ui.mail.MailAccountScreen
import io.sunaro.app.ui.theme.SunaroTheme
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** No socket. Disk mode requires an isolated fixture mailbox. Only the guarded emulator runner can start this. */
internal fun Instrumentation.runInboxLab(activity: MainActivity, combined: Boolean, diskFixture: Boolean) {
    val account = MailAccount("sample", "sample@qq.com", MailCheck.OK, MailCheck.OK, 1)
    val second = account.copy(id = "beta", address = "beta@163.com", version = "second")
    val third = account.copy(id = "third", address = "third@qq.com", version = "third")
    val vault = object : MailVault {
        private val entries = mutableMapOf(account.id to MailCredential(account, "fixture-only"))
        override fun load() = VaultSnapshot(buildList {
            addAll(entries.values)
            if (combined) {
                add(MailCredential(second, "fixture-only"))
                add(MailCredential(third, "fixture-only"))
            }
        })
        override fun write(id: String, value: MailCredential?): Boolean {
            if (value == null) entries.remove(id) else entries[id] = value
            return true
        }
    }
    val provider = object : MailProvider {
        override suspend fun check(channel: MailChannel, address: String, code: String) =
            if (!diskFixture && code == "labpassonly") MailCheck.OK else MailCheck.REJECTED
        override suspend fun search(account: MailAccount, code: String, query: InboxSearch): InboxPage {
            if (query.term != "plan") return InboxPage(MailCheck.OK)
            val page = page(account, code, null)
            return InboxPage(page.check, page.rows.map {
                InboxHeader(it.key, it.uid, "Plan " + it.uid, it.from, it.date)
            }, page.next)
        }
        override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?): InboxPage {
            if (account == third) return InboxPage(MailCheck.NETWORK)
            val key = InboxKey(account.id, account.version, 42)
            val ids = cursor?.remaining ?: (24L downTo 2L step 2).toList()
            val rows = ids.take(10).map { uid ->
                val title = if (uid == 22L || uid == 4L) "Plan" else "Note"
                InboxHeader(key, uid, "$title $uid" + if (account == second) " Beta" else "", "Team", "Friday",
                    if (title == "Plan") ThreadIds("<$uid@example.org>", listOf("<root@example.org>")) else null,
                    answeredFlag = uid == 22L)
            }
            return InboxPage(MailCheck.OK, rows, ids.drop(10).takeIf { it.isNotEmpty() }?.let { InboxCursor(key, it) })
        }
        override suspend fun parts(account: MailAccount, code: String, header: InboxHeader) =
            MailParts(MailCheck.OK, listOf(
                MailPart(header.key, header.uid, "1.1", "text/html", 100, false, "8bit"),
                MailPart(header.key, header.uid, "1.2", "text/plain", 10, false, "7bit"),
                MailPart(header.key, header.uid, "2", "text/csv", 12, true, "base64", "团队计划.csv")
            ))
        override suspend fun part(account: MailAccount, code: String, header: InboxHeader, part: MailPart) =
            MailBody(MailCheck.OK, if (part.attachment) "Team,Plan" else "Other text", firstPartOnly = true)
        override suspend fun body(account: MailAccount, code: String, header: InboxHeader) =
            MailBody(MailCheck.OK, "Sample body " + header.uid, reply = ReplyOrigin(
                account.id, account.version, 42, header.uid, "team@example.org", "<sample@example.org>",
                listOf("<root@example.org>", "<middle@example.org>")))
    }
    val accounts = if (diskFixture) {
        val local = LocalMailVault(io.sunaro.app.core.store.SecretStore(targetContext))
        val snapshot = local.load()
        check(snapshot.unavailable == 0 && snapshot.entries.single().let {
            it.account.address == "restart-fixture@qq.com" && it.code == "offline-restart-only"
        })
        MailAccounts(local, provider)
    } else MailAccounts(vault, provider)
    val letters = (targetContext.applicationContext as CoreHost).core.letters
    val done = CountDownLatch(1)
    runOnMainSync {
        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) done.countDown()
        })
        activity.setContent {
            SunaroTheme(OfficialPresets.duskDaylight, AppearanceConfig(), { }) {
                Surface { MailAccountScreen(accounts, letters) }
            }
        }
    }
    if (!done.await(7, TimeUnit.MINUTES)) runOnMainSync { activity.finish() }
}
