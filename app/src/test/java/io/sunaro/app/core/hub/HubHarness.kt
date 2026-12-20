// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.actuator.ComfortState
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.HistoryCipher
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import java.io.File

internal class FakeDevice : DevicePort {
    override var comfort = ComfortState()
    var media = Speaker(7, 15, true, true, true)
    var manual = false
    var conflict = false
    var bluetooth = false
    var applied = mutableListOf<Int>()
    val mediaKeys = mutableListOf<Playback>()
    override suspend fun playback(action: Playback) = mediaKeys.add(action)
    var race = false
    var unknown = false
    override fun swap(before: ComfortState, after: ComfortState): Boolean {
        if (comfort != before) return false
        comfort = after
        return true
    }
    override fun bluetoothPresent() = bluetooth
    override fun speaker() = media
    override fun change(expected: Speaker, level: Int): Boolean {
        if (race) media = media.copy(level = 3)
        if (media != expected) return false
        applied.add(level)
        if (!unknown) media = media.copy(level = level)
        return true
    }
    override fun manual(target: String) = manual
    override fun conflict(target: String) = conflict
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class HubHarness(private val scope: TestScope, private val root: File) {
    var now get() = start + scope.testScheduler.currentTime
        set(value) { start = value - scope.testScheduler.currentTime }
    private var start = 1_800_000_000_000L
    val device = FakeDevice()
    var access = true
    var target = HubTarget.from(BrainConfig("https://example.invalid/v1", "review"))
    val items = mutableListOf<InfoItem>()
    val batches = mutableListOf<List<Passage>>()
    val drafts = mutableListOf<CalendarDraft>()
    var writable = true
    var available = HubContext()
    val busyEvents = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val context = object : ContextPort {
        override val calendarPermission get() = available.calendarPermission
        override val callPermission get() = available.callPermission
        override fun read(config: HubConfig, now: Long) = available.copy(
            slots = available.slots?.takeIf { config.allows(Scene.CALENDAR) && calendarPermission },
            missed = available.missed?.takeIf { config.allows(Scene.MISSED) && callPermission }
        )
        override fun changes(calendar: Boolean, calls: Boolean) = busyEvents
    }
    private val key = SecretKeySpec(ByteArray(16) { (it + 1).toByte() }, "AES")
    var weights = emptyMap<String, Double>()
    var classify: suspend (List<Passage>) -> List<Cue> = { rows -> rows.map { Cue(Hint.TASK, 9) } }

    fun newHub() = MobileHub(
        scope.backgroundScope, JsonStore(root), device, { access }, { target }, { items.toList() }, { weights },
        NoticeModel { _, rows, valid ->
            check(valid())
            batches.add(rows)
            classify(rows)
        }, { null }, { now }, { scope.testScheduler.currentTime }, StandardTestDispatcher(scope.testScheduler),
        HubDetails({ id, handled ->
            val index = items.indexOfFirst { it.id == id }
            if (index == -1 || !writable) false else {
                items[index] = items[index].copy(handled = handled)
                true
            }
        }) { drafts.add(it) }, context, HubVault(JsonStore(root), HistoryCipher { key })
    )
    var hub = newHub()
    val state get() = hub.state.value

    suspend fun prepare(vararg scenes: Scene) {
        hub.load()
        scenes.forEach { check(hub.configure(it, true)) }
    }

    fun tick(delta: Long) {
        scope.advanceTimeBy(delta)
        scope.runCurrent()
    }

    fun notice(body: String, category: String? = null, key: String = "n" + items.size, at: Long? = null) {
        tick(2)
        val time = at ?: now
        val row = InfoItem("notif:$key:$time", InfoSourceKind.NOTIFICATION, "org.example", "Example",
            "测试", body.take(220), time)
        items.add(row)
        hub.posted(row, category, body)
        scope.runCurrent()
    }

    fun sense(lux: Double = 50.0, down: Boolean = false, near: Boolean = down) {
        emit(Topics.HW_SENSOR, mapOf("lux" to lux, "faceDown" to if (down) 1.0 else 0.0,
            "near" to if (near) 1.0 else 0.0))
    }
    fun emit(topic: String, readings: Map<String, Double>, at: Long? = null) {
        tick(1)
        hub.signal(Signal(topic, readings, if (topic == Topics.HW_AUDIO_ROUTE)
            mapOf("kind" to "bt_audio") else emptyMap(), at ?: now))
        scope.runCurrent()
    }
    fun audio(up: Boolean) = emit(Topics.HW_AUDIO_ROUTE, mapOf("connected" to if (up) 1.0 else 0.0))
}
