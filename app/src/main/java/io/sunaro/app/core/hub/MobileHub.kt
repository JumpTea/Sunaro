// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Serializes local decisions and durable changes. Network calls never hold the state lock. */
internal class MobileHub(
    internal val scope: CoroutineScope,
    private val store: JsonStore,
    internal val port: DevicePort,
    internal val access: () -> Boolean,
    internal val target: () -> HubTarget?,
    internal val visible: () -> List<InfoItem>,
    internal val weights: () -> Map<String, Double>,
    internal val model: NoticeModel,
    private val battery: () -> Signal?,
    internal val now: () -> Long = System::currentTimeMillis,
    internal val elapsed: () -> Long,
    internal val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    internal val details: HubDetails = HubDetails(),
    internal val context: ContextPort = object : ContextPort {},
    internal val vault: HubVault? = null
) {
    private val lock = Mutex()
    private val output = MutableStateFlow(HubView())
    val state = output.asStateFlow()
    internal val inbox = HubInbox()
    internal val reflex = HubReflex()
    internal val actions = HubActions(port)
    internal val player = PlayerReview()
    internal var wasBusy = false
    internal var contextState = HubContext()
    internal val queue = HubQueue(this)
    private val history = ArrayDeque<Trace>()
    private val events = dispatcher.limitedParallelism(1)
    private var cleanup: Job? = null
    private var expiryAt: Long? = null
    private var failed = false
    private var loaded = false
    private var allowed = false
    private var service: HubTarget? = null
    @Volatile internal var config = HubConfig()
        private set
    @Volatile private var generation = 0L

    suspend fun load() = locked {}

    private fun initialize() {
        if (loaded) return
        val read = store.read(FILE, HubConfig.serializer())?.takeIf { it.valid() }
        failed = read == null && store.exists(FILE)
        config = read ?: HubConfig()
        if (store.exists(DENIED)) {
            config = HubConfig(usage = config.usage, muted = config.muted)
            failed = true
        }
        loaded = true
        if (Scene.INBOX in config.grants) refreshAccess()
        discardExpiredVolume()
        prime()
    }

    internal suspend fun <T> locked(block: suspend () -> T): T =
        withContext(dispatcher) { serialized(block) }

    private suspend fun <T> serialized(block: suspend () -> T): T = lock.withLock {
        initialize()
        try { block() } finally { publish() }
    }

    private fun publish() {
        val busy = if (config.allows(Scene.CALENDAR)) contextState.busyUntil(now()) else null
        val raw = if (config.allows(Scene.INBOX) && allowed) {
            inbox.brief(config, weights(), if (busy != null) Quiet.BUSY else reflex.quiet(elapsed()),
                contextState.slots.orEmpty(), now())
        } else Brief()
        fun Card.reviewable() = if (queue.pending(token)) copy(canLabel = false) else this
        val brief = if (config.cloud == null) raw else raw.copy(
            cards = raw.cards.map { it.reviewable() }, deferred = raw.deferred.map { it.reviewable() }
        )
        val deadline = listOfNotNull(
            inbox.nextExpiration(), details.handled?.expiresAt,
            config.muted?.takeIf { it.fresh(now()) }?.let {
                addFuture(it.at, AudioUndo.RESTORE_WINDOW + 1)
            },
            reflex.nextRefresh(elapsed())?.let { wait -> addFuture(now(), wait) }
        ).minOrNull()
        if (expiryAt != deadline) {
            expiryAt = deadline
            cleanup?.cancel()
            cleanup = if (deadline == null) null else scope.launch(dispatcher) {
                delay(waitWithin(deadline, now()))
                locked { expiryAt = null; cleanup = null; reconcile() }
            }
        }
        output.value = HubView(
            true, config, allowed, service, queue.phase, brief, history.toList(),
            actions.readingActive, reflex.light(elapsed())?.takeIf {
                config.eligible(Decision.READING) && config.reading.labels.size < Study.TOTAL
            },
            details.handled?.token, contextState, busy, vault?.tasks?.size ?: 0,
            vault?.problem == true, failed, config.usage.used(now())
        )
    }

    internal fun save(next: HubConfig, revoke: Boolean = false): Boolean {
        if (!next.valid()) return false
        failed = !store.write(FILE, HubConfig.serializer(), next)
        if (failed && revoke) {
            // An old, more permissive snapshot must not regain authority on restart.
            val marker = store.fileFor(DENIED)
            val marked = runCatching { marker.exists() || marker.createNewFile() }.getOrDefault(false)
            if (!marked) runCatching { store.delete(FILE) }
        } else if (!failed && store.exists(DENIED)) {
            failed = !store.delete(DENIED)
        }
        if (!failed || revoke) {
            if (next.paused != config.paused || next.grants != config.grants) generation++
            config = next
        }
        return !failed
    }

    internal fun log(outcome: Outcome?) {
        if (outcome == null) return
        if (history.firstOrNull()?.outcome == outcome) return
        history.addFirst(Trace(now(), outcome))
        if (history.size > 12) history.removeLast()
    }

    suspend fun clearHistory() = locked { history.clear() }
    suspend fun retrySave() = locked { save(config) }

    private fun prime() {
        if (config.allows(Scene.AUDIO)) reflex.primeAudio(port.bluetoothPresent())
        if (config.allows(Scene.INBOX)) battery()?.let { signal ->
            reflex.accept(config, signal, now(), elapsed())
        }
    }

    suspend fun configure(scene: Scene, enabled: Boolean) = locked {
        if (enabled && scene == Scene.INBOX && !access()) return@locked false
        if (enabled && scene == Scene.CALENDAR && !context.calendarPermission) return@locked false
        if (enabled && scene == Scene.MISSED && !context.callPermission) return@locked false
        val next = config.setScene(scene, enabled, now()) ?: return@locked false
        if (next == config) return@locked true
        val success = save(next, revoke = !enabled)
        if (!success && enabled) return@locked false
        when (scene) {
            Scene.READING -> {
                reflex.reset(scene)
                if (!enabled) log(actions.endReading())
            }
            Scene.AUDIO -> reflex.reset(scene)
            Scene.MEDIA -> player.cancel()
            Scene.LEARNING -> if (!enabled) reflex.forgetSample()
            Scene.FOLLOW -> {
                inbox.forgetFollow()
                details.clear()
            }
            Scene.CALENDAR, Scene.MISSED -> contextState = context.read(config, now())
            Scene.INBOX, Scene.CONTENT -> {
                queue.invalidate()
                inbox.clear()
                reflex.reset(scene)
            }
            else -> Unit
        }
        refreshAccess()
        if (enabled && (scene == Scene.AUDIO || scene == Scene.INBOX)) prime()
        success
    }

    suspend fun pause(stop: Boolean) = locked {
        if (config.paused == stop) return@locked true
        val next = if (stop) config.copy(paused = true) else config.resume(now())
        val success = save(next, revoke = stop)
        if (!success && !stop) return@locked false
        queue.invalidate()
        player.cancel()
        contextState = context.read(config, now())
        inbox.clear()
        Scene.entries.forEach(reflex::reset)
        if (stop) log(actions.endReading()) else {
            refreshAccess()
            prime()
        }
        success
    }

    suspend fun refreshInbox() = locked {
        refreshAccess()
        reconcile()
    }

    suspend fun refresh() = locked {
        refreshAccess()
        updateContext()
        reconcile()
    }

    private fun discardExpiredVolume() {
        if (config.muted?.fresh(now()) == false && !failed) save(config.copy(muted = null))
    }

    private fun reconcile() {
        discardExpiredVolume()
        if (config.allows(Scene.INBOX)) {
            val current = visible()
            inbox.reconcile(current, now())
            details.pending?.let { if (inbox.entry(it.token) == null) details.pending = null }
            val handled = details.handled
            if (handled != null && (current.none { it == handled.item.copy(handled = true) } ||
                    !inbox.restorable(handled, now()))) details.handled = null
            queue.prune()
        }
    }

    private fun refreshAccess() {
        allowed = access()
        service = target()
        if (!allowed && Scene.INBOX in config.grants) {
            save(config.setScene(Scene.INBOX, false, now())!!, revoke = true)
            inbox.clear()
            queue.invalidate()
            reflex.reset(Scene.INBOX)
        }
        val grant = config.cloud
        if (grant != null && grant.destination != service?.key) {
            save(config.copy(cloud = null), revoke = true)
            queue.invalidate(CloudPhase.CHANGED)
        } else queue.sync()
    }

    suspend fun cloud(destination: HubTarget?, allowance: Allowance = Allowance.STANDARD) = locked {
        refreshAccess()
        if (destination != null && (!config.allows(Scene.CONTENT) || !allowed || destination != service)) {
            return@locked false
        }
        val grant = destination?.let { HubCloudGrant(it.key, now(), allowance) }
        val result = save(config.copy(cloud = grant), revoke = grant == null)
        if (result || grant == null) queue.invalidate()
        result
    }

    fun signal(signal: Signal) {
        val current = config
        if (!current.running) return
        when (signal.topic) {
            Topics.HW_BATTERY -> if (!current.allows(Scene.INBOX)) return
            Topics.HW_AUDIO_ROUTE -> if (!current.allows(Scene.AUDIO)) return
            Topics.HW_SENSOR -> if (!current.allows(Scene.READING) && !current.allows(Scene.INBOX)) return
            else -> return
        }
        val version = generation
        scope.launch(events) {
            serialized {
                if (version != generation || current.grants != config.grants) return@serialized
                val request = reflex.accept(config, signal, now(), elapsed())
                if (reflex.powerRecovered) {
                    updateContext()
                    if (config.allows(Scene.INBOX)) {
                        inbox.reconcile(visible(), now())
                        queue.prune()
                        log(Outcome.CHARGING)
                    }
                }
                apply(request)
            }
        }
    }

    fun posted(item: InfoItem, category: String?, originalBody: String, contentAt: Long = item.timestamp) {
        if (!config.allows(Scene.INBOX) || contentAt <= config.since || contentAt > item.timestamp) return
        val version = generation
        scope.launch(events) {
            serialized {
                if (version != generation || !config.allows(Scene.INBOX) || !access()) return@serialized
                if (visible().none { it == item && !it.handled }) return@serialized
                val safe = config.allows(Scene.CONTENT) && contentAt > config.contentSince &&
                    NoticePrivacy.safe(item.title, originalBody)
                if (safe && config.allows(Scene.FOLLOW) && contentAt > config.followSince) vault?.load()
                val row = inbox.add(item, category, safe, config, now(), vault?.tasks.orEmpty(), contentAt)
                reconcile()
                if (row != null) queue.enqueue(row)
            }
        }
    }

    private companion object {
        const val FILE = "mobile_hub_v1"
        const val DENIED = "mobile_hub_revoked"

        fun addFuture(base: Long, delta: Long): Long? = try {
            Math.addExact(base, delta)
        } catch (_: ArithmeticException) {
            null
        }

        fun waitWithin(deadline: Long, now: Long): Long {
            if (deadline <= now) return 1L
            val wait = try {
                Math.subtractExact(deadline, now)
            } catch (_: ArithmeticException) {
                Long.MAX_VALUE
            }
            return wait.coerceAtLeast(1L)
        }
    }
}
