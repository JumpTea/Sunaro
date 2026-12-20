// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CombinedInboxTest {
    private val a = MailAccount("a", "alpha@qq.com", MailCheck.OK, MailCheck.OK, 1)
    private val b = a.copy(id = "b", address = "beta@163.com")
    private val c = a.copy(id = "c", address = "third@qq.com")
    private val selected = listOf(a, b, c)
    private var active = selected
    private val calls = java.util.concurrent.ConcurrentLinkedQueue<String>()

    private fun manager(fetch: (MailAccount, InboxCursor?) -> InboxPage) = MailAccounts(object : MailVault {
        override fun load() = VaultSnapshot(active.map { MailCredential(it, "fixture-only") })
        override fun write(id: String, value: MailCredential?) = false
    }, object : MailProvider {
        override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
        override suspend fun search(account: MailAccount, code: String, query: InboxSearch): InboxPage {
            calls.add("search-" + account.id)
            if (account == c) return InboxPage(MailCheck.UNSUPPORTED)
            val result = fetch(account, null)
            return InboxPage(result.check, result.rows, result.next, limited = account == a)
        }
        override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?): InboxPage {
            calls.add(account.id)
            return fetch(account, cursor)
        }
    })

    private fun sample(account: MailAccount, cursor: InboxCursor?): InboxPage {
        val key = InboxKey(account.id, account.version, 1)
        val ids = cursor?.remaining ?: (22L downTo 2L step 2).toList()
        val rows = ids.take(10).map { uid ->
            InboxHeader(key, uid, if (uid == 2L) "Plan" else "Note", "Team",
                if (uid == 2L) "18 Dec 2026 12:00:00 +0800" else "unknown")
        }
        return InboxPage(MailCheck.OK, rows, ids.drop(10).takeIf { it.isNotEmpty() }?.let { InboxCursor(key, it) })
    }

    @Test fun summaryCompletesFrozenWindowAndStopsAtNetworkFailure() = runBlocking {
        var offline = true
        val accounts = manager { account, cursor ->
            if (offline && cursor != null) InboxPage(MailCheck.NETWORK) else {
                val key = InboxKey(account.id, account.version, 1)
                val ids = cursor?.remaining ?: (100L downTo 1L).toList()
                InboxPage(MailCheck.OK, ids.take(10).map { InboxHeader(key, it, "A", "", "") },
                    ids.drop(10).takeIf { it.isNotEmpty() }?.let { InboxCursor(key, it) })
            }
        }
        val scope = listOf(a)
        val partial = accounts.finishWindow(scope, accounts.combined(scope))
        assertEquals(2, calls.size)
        assertEquals(setOf(a), partial.interrupted)
        assertEquals(10, partial.rows.size)
        offline = false
        val complete = accounts.finishWindow(scope, partial)
        assertEquals(11, calls.size)
        assertTrue(complete.next.isEmpty())
        assertEquals((100L downTo 1L).toList(), complete.rows.map { it.header.uid })
    }

    @Test fun refreshRetriesOfflineAccountWithoutDuplicatesAndDropsRevokedRows() = runBlocking {
        var offline = false
        val accounts = manager { account, cursor ->
            if (offline && account == b) InboxPage(MailCheck.NETWORK) else sample(account, cursor)
        }
        val first = accounts.combined(selected)
        offline = true
        val partial = accounts.combined(selected, first, refresh = true)
        assertEquals(setOf(b), partial.interrupted)
        assertEquals(30, partial.rows.size)
        offline = false
        val again = accounts.combined(selected, partial, refresh = true)
        assertTrue(again.interrupted.isEmpty())
        assertEquals(30, again.rows.distinctBy { it.account to it.header.uid }.size)
        assertNull(accounts.refresh(b, first.rows.filter { it.account == a }.map { it.header }))
        assertNull(accounts.refresh(a.copy(version = "changed"), first.rows.filter { it.account == a }.map { it.header }))
    }

    @Test fun remoteScopeAndTruncationStayBoundAcrossPages() = runBlocking {
        val accounts = manager(::sample)
        val query = requireNotNull(InboxSearch.create("Team"))
        val first = accounts.combined(selected, search = query)
        assertSame(query, first.search)
        assertEquals(listOf(c), first.unavailable)
        assertEquals(setOf(a), first.limited)
        assertEquals(20, first.rows.size)
        assertTrue(runCatching { accounts.combined(selected, first, InboxSearch.create("other")) }.isFailure)
        val next = accounts.combined(selected, first)
        assertEquals(setOf(a), next.limited)
        assertEquals(22, next.rows.size)
        assertEquals(listOf("a", "b", "search-a", "search-b", "search-c"), calls.sorted())
    }

    @Test fun continuationKeepsNumbersAndRetriesOnlyInterruptedAccount() = runBlocking {
        var offline = true
        val accounts = manager { account, cursor ->
            when {
                account == c -> InboxPage(MailCheck.OK)
                account == a && offline && cursor != null -> InboxPage(MailCheck.NETWORK)
                else -> sample(account, cursor)
            }
        }
        val first = accounts.combined(selected)
        assertEquals(20, first.rows.size)
        assertTrue(first.matches("plan").isEmpty())
        val second = accounts.combined(selected, first)
        assertEquals(setOf(a), second.interrupted)
        assertEquals(b, second.matches("plan").single().account)
        offline = false
        val last = accounts.combined(selected, second)
        assertEquals(listOf(21, 22), last.matches("PLAN").map { it.number })
        assertEquals(listOf(b, a), last.matches("plan").map { it.account })
        assertEquals((1..22).toList(), last.matches("Team").map { it.number })
        assertTrue(last.next.isEmpty())
        assertEquals(mapOf("a" to 3, "b" to 2, "c" to 1), calls.groupingBy { it }.eachCount())
    }

    @Test fun invalidUidAndExpiredGenerationDropOnlyAffectedRowsWithoutReusingNumbers() = runBlocking {
        val accounts = manager { account, cursor ->
            when {
                account == a && cursor != null -> sample(a, cursor.copy(remaining = listOf(3L)))
                account == b && cursor != null -> InboxPage(MailCheck.UNSUPPORTED, expired = true)
                else -> sample(account, cursor)
            }
        }
        val last = accounts.combined(selected, accounts.combined(selected))
        assertEquals(listOf(a, b), last.unavailable)
        assertEquals((21..31).toList(), last.rows.map { it.number })
        assertTrue(last.rows.all { it.account == c })
        assertTrue(last.next.isEmpty())
    }

    @Test fun revokedFinishedAccountAndForeignTailAreRemoved() = runBlocking {
        val accounts = manager { account, cursor ->
            val page = sample(account, cursor)
            when (account) {
                a -> InboxPage(MailCheck.OK, page.rows)
                b -> InboxPage(MailCheck.OK, page.rows, sample(c, null).next)
                else -> page
            }
        }
        val first = accounts.combined(selected)
        assertEquals(listOf(b), first.unavailable)
        active = listOf(a.copy(version = "renewed"), b, c)
        accounts.directory(retry = true)
        val last = accounts.combined(selected, first)
        assertEquals(setOf(a, b), last.unavailable.toSet())
        assertTrue(last.rows.all { it.account == c })
        assertEquals(11, last.rows.size)
    }
}
