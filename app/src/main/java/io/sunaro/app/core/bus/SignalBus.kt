// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.bus

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update

/**
 * In-process zero-allocation-friendly signal bus powering the spinal reflex loop,
 * telemetry aggregation, and rule emergence log.
 */
class SignalBus(private val ringCapacity: Int = DEFAULT_RING_CAPACITY) {

    init {
        require(ringCapacity in 1..MAX_RING_CAPACITY) {
            "ringCapacity 必须在 1..$MAX_RING_CAPACITY 范围内: $ringCapacity"
        }
    }

    private val _events = MutableSharedFlow<Signal>(
        replay = 0,
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val _latest = MutableStateFlow<Map<String, Signal>>(emptyMap())
    val latest: StateFlow<Map<String, Signal>> = _latest.asStateFlow()

    private val ringLock = Any()
    private val ring = ArrayDeque<Signal>(ringCapacity)

    suspend fun emit(signal: Signal) {
        record(signal)
        _events.emit(signal)
    }

    fun tryEmit(signal: Signal): Boolean {
        record(signal)
        return _events.tryEmit(signal)
    }

    fun stream(prefix: String = ""): Flow<Signal> {
        return if (prefix.isEmpty()) {
            _events
        } else {
            _events.filter { it.topic == prefix || it.topic.startsWith("$prefix.") }
        }
    }

    fun latestFor(topic: String): Signal? = _latest.value[topic]

    fun recent(limit: Int = ringCapacity): List<Signal> = synchronized(ringLock) {
        if (limit <= 0) return@synchronized emptyList()
        if (ring.size <= limit) ring.toList() else ring.takeLast(limit)
    }

    private fun record(signal: Signal) {
        _latest.update { current ->
            val next = LinkedHashMap<String, Signal>(minOf(current.size + 1, MAX_LATEST_TOPICS + 1))
            if (signal.topic !in current && current.size >= MAX_LATEST_TOPICS) {
                val keep = MAX_LATEST_TOPICS - 1
                current.entries.toList().takeLast(keep).forEach { (key, value) -> next[key] = value }
            } else {
                next.putAll(current)
            }
            next[signal.topic] = signal
            next
        }
        synchronized(ringLock) {
            if (ring.size >= ringCapacity) {
                ring.removeFirst()
            }
            ring.addLast(signal)
        }
    }

    companion object {
        private const val DEFAULT_RING_CAPACITY = 200
        private const val MAX_RING_CAPACITY = 1_000_000
        private const val MAX_LATEST_TOPICS = 512
    }
}
