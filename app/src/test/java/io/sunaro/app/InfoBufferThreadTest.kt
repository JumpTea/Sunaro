// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.LiveContextBuilder
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.InfoBuffer
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class InfoBufferThreadTest {

    @Test
    fun infoBuffer_capsPerThreadAndPreservesOtherApps() {
        val dir = Files.createTempDirectory("sunaro_thread_test").toFile()
        try {
            val buffer = InfoBuffer(JsonStore(dir))
            val now = System.currentTimeMillis()
            buffer.add(
                InfoItem(
                    id = "wx_1",
                    kind = InfoSourceKind.NOTIFICATION,
                    sourcePkg = "com.tencent.mm",
                    sourceLabel = "微信",
                    title = "Alice",
                    body = "晚上一起吃饭吗",
                    timestamp = now - 60_000L
                )
            )
            for (i in 1..20) {
                buffer.add(
                    InfoItem(
                        id = "qq_$i",
                        kind = InfoSourceKind.NOTIFICATION,
                        sourcePkg = "com.tencent.mobileqq",
                        sourceLabel = "QQ",
                        title = "小C的AI交流小屋 ($i 条新消息)",
                        body = "msg $i",
                        timestamp = now + i * 1000L
                    )
                )
            }
            val all = buffer.all()
            assertTrue(all.any { it.id == "wx_1" })
            val qqItems = all.filter { it.sourcePkg == "com.tencent.mobileqq" }
            assertEquals(12, qqItems.size)
            assertEquals("小C的AI交流小屋", qqItems.first().displayTitle())

            val threadKey = qqItems.first().normalizedThreadKey()
            buffer.markThreadHandled(threadKey, true)
            assertTrue(buffer.all().filter { it.normalizedThreadKey() == threadKey }.all { it.handled })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun liveContextBuilder_diversifiesThreadsOnGeneralQuery() {
        val dir = Files.createTempDirectory("sunaro_ctx_div_test").toFile()
        try {
            val buffer = InfoBuffer(JsonStore(dir))
            val now = System.currentTimeMillis()
            buffer.add(
                InfoItem(
                    id = "wx_1",
                    kind = InfoSourceKind.NOTIFICATION,
                    sourcePkg = "com.tencent.mm",
                    sourceLabel = "微信",
                    title = "Alice",
                    body = "记得带伞",
                    timestamp = now - 5_000L
                )
            )
            for (i in 1..10) {
                buffer.add(
                    InfoItem(
                        id = "qq_$i",
                        kind = InfoSourceKind.NOTIFICATION,
                        sourcePkg = "com.tencent.mobileqq",
                        sourceLabel = "QQ",
                        title = "群聊",
                        body = "刷屏消息 $i",
                        timestamp = now + i * 1000L
                    )
                )
            }
            val builder = LiveContextBuilder(buffer, SignalBus(), { true }) { now + 20_000L }
            for (text in listOf("不要总结通知", "怎么查看通知权限", "消息真多")) {
                assertTrue(builder.buildContext(text).isEmpty())
            }
            val ctx = builder.buildContext("今天有什么新消息")
            assertTrue(ctx.contains("Alice: 记得带伞"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun infoItem_stripsOver100CountSuffix_andOrdinaryChatsExcludeDeviceContext() {
        val item = InfoItem(
            id = "qq_100",
            kind = InfoSourceKind.NOTIFICATION,
            sourcePkg = "com.tencent.mobileqq",
            sourceLabel = "QQ",
            title = "小C的AI交流小屋（原 TUI 群）(100条以上新消息)",
            body = "test"
        )
        assertEquals("小C的AI交流小屋（原 TUI 群）", item.displayTitle())
        assertEquals("com.tencent.mobileqq|小C的AI交流小屋（原 TUI 群）", item.normalizedThreadKey())

        val dir = Files.createTempDirectory("sunaro_bt_ctx_test").toFile()
        try {
            val bus = SignalBus()
            bus.tryEmit(
                Signal(
                    topic = Topics.HW_AUDIO_ROUTE,
                    values = mapOf("connected" to 1.0),
                    tags = mapOf("kind" to "bt_audio", "device" to "AirPods Pro")
                )
            )
            val ctx = LiveContextBuilder(InfoBuffer(JsonStore(dir)), bus, { true }).buildContext("hi")
            assertTrue(ctx.isEmpty())
            val buffer = InfoBuffer(JsonStore(dir))
            buffer.add(item)
            assertTrue(LiveContextBuilder(buffer, bus, { false }).buildContext("通知").isEmpty())
            assertTrue(LiveContextBuilder(buffer, bus, { true }).buildContext("你好").isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
