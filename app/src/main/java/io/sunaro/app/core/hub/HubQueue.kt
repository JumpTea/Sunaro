// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Single-flight, bounded batching. Only IDs wait in the queue. New grants never replay old rows. */
internal class HubQueue(private val hub: MobileHub) {
    @Volatile private var generation = 0L
    private val waiting = linkedSetOf<Long>()
    private var active = emptyList<Long>()
    private var job: Job? = null
    var phase = CloudPhase.OFF
        private set

    private data class Batch(val destination: HubTarget, val rows: List<Entry>, val generation: Long)

    fun pending(token: Long) = token in active || token in waiting

    fun invalidate(reason: CloudPhase = CloudPhase.OFF) {
        generation++
        hub.details.clear()
        waiting.clear()
        active = emptyList()
        job?.cancel()
        job = null
        hub.inbox.forgetCloud()
        phase = reason
        sync()
    }

    fun sync() {
        if (hub.config.paused || hub.config.cloud == null) {
            if (phase != CloudPhase.CHANGED) phase = CloudPhase.OFF
        } else if (phase == CloudPhase.OFF || phase == CloudPhase.CHANGED) phase = CloudPhase.IDLE
    }

    fun prune() {
        waiting.removeAll { hub.inbox.entry(it) == null }
        if (active.any { hub.inbox.entry(it) == null }) {
            // Only the outgoing request is stale. Local hardware and other notices remain current.
            generation++
            job?.cancel()
            job = null
            active = emptyList()
            phase = CloudPhase.IDLE
            schedule()
        }
    }

    fun enqueue(row: Entry) {
        val grant = hub.config.cloud ?: return
        if (row.contentAt <= grant.after || !hub.config.allows(Scene.CONTENT) ||
            row.local?.hint == Hint.CANCELLED || row.follow?.closed == true) return
        if (!row.safe) {
            if (job == null) phase = CloudPhase.BLOCKED
            return
        }
        prune()
        waiting.add(row.token)
        schedule()
    }

    private fun schedule() {
        if (job != null || waiting.isEmpty()) return
        phase = CloudPhase.WAITING
        val version = generation
        job = hub.scope.launch(hub.dispatcher) {
            delay(MERGE_MS)
            val batch = hub.locked {
                if (version != generation) return@locked null
                val next = reserve()
                if (next == null) {
                    job = null
                    waiting.clear()
                }
                next
            } ?: return@launch
            val result = try {
                withTimeoutOrNull(30_000) {
                    val data = batch.rows.map { Passage(it.item.title, it.item.body.take(220)) }
                    if (!valid(batch)) return@withTimeoutOrNull null
                    hub.model.classify(batch.destination, data) { valid(batch) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { null }
            hub.locked {
                if (version != generation) return@locked
                job = null
                active = emptyList()
                phase = when {
                    !valid(batch) -> CloudPhase.LOCAL
                    result == null || result.size != batch.rows.size ||
                        result.any { it.score !in 0..10 || it.hint == Hint.CALL } -> CloudPhase.ERROR
                    else -> {
                        batch.rows.zip(result).forEach { (row, cue) -> hub.inbox.apply(row.token, cue) }
                        CloudPhase.COMPLETE
                    }
                }
                schedule()
            }
        }
    }

    private fun valid(batch: Batch): Boolean {
        val current = hub.config
        val grant = current.cloud ?: return false
        if (batch.generation != generation || !current.allows(Scene.CONTENT) || !hub.access() ||
            grant.destination != batch.destination.key || hub.target() != batch.destination) return false
        val items = hub.visible()
        return batch.rows.all { row ->
            row.safe && row.fresh(hub.now()) && row.contentAt > grant.after &&
                items.any { it == row.item && !it.handled }
        }
    }

    private fun reserve(): Batch? {
        phase = CloudPhase.LOCAL
        val config = hub.config
        val grant = config.cloud ?: return null
        val target = hub.target() ?: return null
        val rows = waiting.mapNotNull(hub.inbox::entry).filter { it.safe && !it.labelled }
            .take(HubProtocol.MAX_BATCH)
        if (rows.isEmpty()) return null
        val batch = Batch(target, rows, generation)
        if (!valid(batch)) return null
        val usage = config.usage.reserve(hub.now(), grant.allowance)
        if (usage == null) {
            phase = CloudPhase.LIMIT
            return null
        }
        if (!hub.save(config.copy(usage = usage))) return null
        active = rows.map(Entry::token)
        waiting.removeAll(active.toSet())
        phase = CloudPhase.RUNNING
        return batch
    }

    companion object { const val MERGE_MS = 15_000L }
}
