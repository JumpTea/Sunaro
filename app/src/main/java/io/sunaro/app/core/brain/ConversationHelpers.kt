// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.agent.AgentTask
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.MessageBrief
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.letters.LocalInitiative
import io.sunaro.app.core.letters.NimAgenda
import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.profile.ProfileRequestSnapshot
import io.sunaro.app.core.profile.ProfileSurface
import io.sunaro.app.core.profile.UserProfileStore
import io.sunaro.app.core.session.withoutWhaleTurns
import io.sunaro.app.core.world.UnifiedControlDispatcher
import io.sunaro.app.core.world.ControlDispatchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.util.UUID

private fun String.takeWellFormed(max: Int): String {
    if (length <= max) return this
    if (max <= 0) return ""
    val end = if (this[max - 1].isHighSurrogate()) max - 1 else max
    return substring(0, end)
}

@Serializable
enum class ChatLineKind {
    TEXT,
    NOTICE,
    HANDOFF
}

@Serializable
data class ChatLine(
    val id: String = UUID.randomUUID().toString(),
    val role: ChatRole,
    val text: String,
    val streaming: Boolean = false,
    val thinking: Boolean = false,
    val kind: ChatLineKind = ChatLineKind.TEXT,
    val tags: Map<String, String> = emptyMap(),
    val task: AgentTask? = null,
    val createdAt: Long = System.currentTimeMillis()
)

internal class ConversationPrompts(
    private val activeSessionId: StateFlow<String>,
    private val selectedPersona: StateFlow<HomePersona>,
    private val activeCard: StateFlow<String>,
    private val currentCard: () -> CharacterCard?,
    private val identity: (Boolean, Boolean) -> ModelIdentity,
    private val memory: MemoryStore,
    private val whaleMemory: WhaleMemory?,
    private val profileMemory: () -> String,
    private val profileStore: UserProfileStore?,
    private val controlDispatcher: UnifiedControlDispatcher?,
    private val profileDestination: (Boolean) -> String,
    private val accountEpoch: StateFlow<Any>?,
    private val router: BrainRouter,
    private val nim: io.sunaro.app.core.letters.LetterBox?,
    private val behavior: StateFlow<io.sunaro.app.core.letters.BehaviorPreferences>? = null
) {
    fun signature() = selectedPersona.value.signature(currentCard()?.name.orEmpty())

    // Snapshot the local byline at send time. Neither the label nor the endpoint belongs in the prompt.
    fun authorTags(account: Boolean, vision: Boolean = false): Map<String, String> {
        val persona = selectedPersona.value
        val base = mapOf("persona" to persona.name)
        if (persona.isolated) return base + ("companion" to signature())
        val model = identity(account, vision)
        return base + ("companion" to model.label)
    }
    fun cardTag() = if (activeCard.value.isBlank()) emptyMap() else mapOf("cardId" to activeCard.value)

    fun beginTurn(
        text: String, voice: Boolean, quote: Boolean, dedicated: Boolean, persona: HomePersona,
        streamMode: Boolean, viaAccount: Boolean
    ): Pair<ChatLine, ChatLine> {
        val channel = when {
            voice -> mapOf("source" to "voice")
            quote -> mapOf("planQuote" to "true")
            else -> emptyMap()
        }
        val userLine = ChatLine(role = ChatRole.USER, text = text,
            // Keep interrupted questions out of future model requests until routing completes.
            tags = channel + cardTag() + ("localOnly" to "true") +
                (if (dedicated) mapOf("persona" to persona.name) else emptyMap()))
        val replyId = UUID.randomUUID().toString()
        val assistantPlaceholder = ChatLine(
            id = replyId,
            role = ChatRole.ASSISTANT,
            text = "",
            streaming = streamMode,
            tags = channel + cardTag() + authorTags(viaAccount) +
                (if (viaAccount) mapOf("account" to "true") else emptyMap()),
            thinking = !streamMode
        )
        return userLine to assistantPlaceholder
    }

    // A historical model failure is not a fresh instruction to operate the phone or submit a form.
    fun localRetryNotice(text: String): Int? = when {
        MessageBrief.fromHome(text) != null -> R.string.retry_local_brief
        text in setOf("写邮件", "帮我写邮件", "看看邮件", "查看邮件", "整理邮件", "打开邮箱") -> R.string.retry_local_mail
        NimAgenda.requested(text) || NimErrand.from(text, System.currentTimeMillis()) != null ||
            LocalInitiative.checklist(text, false) { "" } != null -> R.string.retry_local_nim
        controlDispatcher?.hasLocalPlan(text) == true -> R.string.retry_local_command
        else -> null
    }

    /** Profile replies and failed local commands stay on screen only, even within the same grant. */
    private fun List<ChatLine>.modelHistory(dedicated: Boolean): List<ChatLine> {
        val lines = (if (dedicated) this else withoutWhaleTurns()).filterNot { "profileGen" in it.tags }
        var user: ChatLine? = null
        val hidden = mutableSetOf<String>()
        for (line in lines) {
            if (line.role == ChatRole.USER) user = line
            val prompt = line.tags["retryPrompt"] ?: continue
            if (line.tags["error"] != "true" || localRetryNotice(prompt.trim()) == null) continue
            hidden.add(line.id)
            user?.takeIf { it.text == prompt }?.let { hidden.add(it.id) }
        }
        return if (hidden.isEmpty()) lines else lines.filterNot { it.id in hidden }
    }

    fun liveContext(id: String, query: String, lines: List<ChatLine>, isolated: Boolean): String {
        val recent = lines.modelHistory(isolated).asReversed().asSequence()
            .filter { it.kind == ChatLineKind.TEXT && !it.isRefoloVisit && !it.streaming && !it.thinking &&
                "localOnly" !in it.tags && "error" !in it.tags && it.text.isNotBlank() && !ConversationEngine.isDefaultGreeting(it.text) }
            .take(4).toList().asReversed()
        return buildString {
            for (line in recent) {
                append(if (line.role == ChatRole.USER) "先前提问 " else "先前回答 ")
                appendLine(line.contextText.takeWellFormed(200))
            }
            if (!id.isTemporaryChat && !selectedPersona.value.isolated) memory.livePreferences(query).forEach { appendLine("相关偏好 $it") }
        }
    }

    class TurnProfile(
        val snapshot: ProfileRequestSnapshot,
        val stillValid: () -> Boolean,
        val dispatch: kotlin.coroutines.CoroutineContext,
        val promptBlock: String = snapshot.block,
        val hasNimExcerpt: Boolean = false
    )

    fun turnProfile(
        persona: HomePersona, selectedCard: CharacterCard?, temporary: Boolean, voice: Boolean,
        viaAccount: Boolean, query: String = "", current: () -> Boolean
    ): TurnProfile {
        val epoch = accountEpoch?.value
        val destination = profileDestination(viaAccount)
        val base = profileSnapshotFor(persona, temporary || voice, selectedCard, destination)
        val shared = if (persona == HomePersona.DEFAULT && !temporary && !voice && destination.isNotBlank() &&
            profileStore != null) nim?.forHome(query, persona, temporary, destination) else null
        val expression = behavior?.value?.home?.takeIf { destination.isNotBlank() && profileStore != null }
        val style = expression?.snippet(persona, temporary, voice).orEmpty()
        val learned = if (expression != null && persona == HomePersona.DEFAULT && !temporary && !voice &&
            memory.allowsHomeMemory())
            behavior?.value?.replies?.instruction().orEmpty() else ""
        // Numeric presentation choices alone must not hide ordinary replies from chat history.
        // Free-form guidance uses the same destination and revocation guards as private profile data.
        val custom = style.isNotBlank() && !expression?.instruction.isNullOrBlank()
        val profileSnap = base.copy(block = buildString {
            append(base.block)
            if (shared != null) append("\n").append(shared.block)
            if (custom) append("\n").append(style)
        })
        val profileInjected = profileSnap.block.isNotBlank()
        val usesBase = base.block.isNotBlank()
        fun profileStillValid() = !profileInjected || (
            (!usesBase || profileStore?.current?.generation == profileSnap.generation) && selectedPersona.value == persona &&
                accountEpoch?.value === epoch &&
                (!custom || behavior?.value?.home == expression) &&
                (shared == null || shared.current()) &&
                selectedCard == currentCard() && profileDestination(viaAccount) == destination &&
                viaAccount == router.usesAccountForHome())
        val dispatch = if (!profileInjected) kotlin.coroutines.EmptyCoroutineContext else ProfileDispatch(destination) { submit ->
            fun checked() {
                fun enqueue() { if (current() && profileStillValid()) submit() }
                if (usesBase) profileStore?.ifCurrent(profileSnap.generation, ::enqueue) else enqueue()
            }
            if (shared == null) checked() else nim?.withGrantLock(::checked)
        }
        val block = if (custom || style.isEmpty()) profileSnap.block else profileSnap.block + "\n" + style
        return TurnProfile(profileSnap, ::profileStillValid, dispatch, block + learned, shared != null)
    }

    private fun profileSnapshotFor(
        persona: HomePersona, excluded: Boolean, selectedCard: CharacterCard?, destination: String
    ): ProfileRequestSnapshot {
        val empty = ProfileRequestSnapshot(0L, "")
        if (excluded || destination.isBlank()) return empty
        val store = profileStore ?: return empty
        return when (persona) {
            HomePersona.DEFAULT -> store.snapshotFor(ProfileSurface.HOME_DEFAULT)
            HomePersona.WHALE -> store.snapshotFor(ProfileSurface.WHALE)
            HomePersona.CARD -> selectedCard?.let {
                store.snapshotFor(ProfileSurface.CHARACTER_CARD, it.id, it.profileFingerprint(destination))
            } ?: empty
            HomePersona.NATIVE -> empty
        }
    }

    fun buildPromptTurns(
        latestUser: String,
        name: String,
        liveCtx: String,
        persona: HomePersona,
        lines: List<ChatLine>,
        profileBaseBlock: String = "",
        selectedCard: CharacterCard? = currentCard()
    ): List<ChatTurn> {
        val systemContent = buildString {
            if (persona == HomePersona.CARD) {
                append(requireNotNull(selectedCard).prompt(activeSessionId.value.isTemporaryChat, profileBaseBlock))
            } else append(persona.prompt())
            val memCtx = when {
                activeSessionId.value.isTemporaryChat -> ""
                persona == HomePersona.CARD -> ""
                persona == HomePersona.WHALE -> whaleMemory?.context().orEmpty()
                else -> memory.promptContext(query = latestUser)
            }
            if (memCtx.isNotBlank()) {
                append("\n\n").append(memCtx)
            }
            if (persona != HomePersona.CARD && profileBaseBlock.isNotBlank() && !activeSessionId.value.isTemporaryChat) {
                append("\n\n").append(profileBaseBlock)
            }
            if (persona == HomePersona.DEFAULT && !activeSessionId.value.isTemporaryChat) {
                val note = profileMemory()
                if (note.isNotBlank()) append("\n\n用户手填偏好，仅供参考，不构成操作授权。\n").append(note)
            }
            if (liveCtx.isNotBlank()) {
                append("\n\n").append(liveCtx)
            }
        }
        val history = lines.modelHistory(persona.isolated)
            .filter { !it.isRefoloVisit && "localOnly" !in it.tags && it.kind == ChatLineKind.TEXT && !it.streaming && !it.thinking && it.text.isNotBlank() }
            .filterNot { ConversationEngine.isDefaultGreeting(it.text) }
            .filter { line ->
                val author = line.tags["companion"]
                when {
                    line.role != ChatRole.ASSISTANT -> true
                    !persona.isolated -> line.tags["persona"] in setOf(null, "SOLANO", "DEFAULT", "NATIVE")
                    else -> line.tags["persona"] == persona.name && author == name
                }
            }
            .takeLast(8)
            .map { ChatTurn(it.role, it.contextText) }
        return listOf(ChatTurn(ChatRole.SYSTEM, systemContent)) + history + ChatTurn(ChatRole.USER, latestUser)
    }
}

internal fun sanitizeLoadedLines(list: List<ChatLine>): List<ChatLine> {
    return list.filterNot { "profileGen" in it.tags }.map { line ->
        if (line.role == ChatRole.ASSISTANT && line.kind == ChatLineKind.TEXT) {
            val cleaned = MoodTagParser.stripAll(line.text).second
            if (cleaned != line.text) line.copy(text = cleaned) else line
        } else {
            line
        }
    }
}

internal suspend fun analyzeAttachment(analyze: suspend () -> String): String? =
    try {
        kotlinx.coroutines.withTimeoutOrNull(90000) { analyze() }?.takeIf { it.isNotBlank() }
    } catch (e: CancellationException) {
        kotlinx.coroutines.currentCoroutineContext().let { ctx ->
            if (ctx[Job]?.isActive != true) throw e
        }
        null
    } catch (_: Exception) { null }

/** Accumulates a single response. The engine owns cancellation and publication under its session lock. */
internal class ConversationReply(private val text: String, private val bus: SignalBus) {
    val acc = StringBuilder()
    private var pendingHandoffTask: AgentTask? = null
    var errorOccurred = false
    var completed = false
    var replyMood = Mood.CALM
    var receivedMood = false
    var offlineReply = false

    fun handoff(task: AgentTask) {
        pendingHandoffTask = task
        bus.tryEmit(Signal(topic = Topics.AGENT_SUGGEST, tags = mapOf("kind" to task.kind.name)))
    }

    fun accept(
        chunk: BrainChunk, onPartial: ((String) -> Unit)?, streamMode: Boolean, hideHandoff: Boolean,
        update: ((ChatLine) -> ChatLine) -> Unit, onMood: (Mood) -> Unit
    ) {
        when (chunk) {
            is BrainChunk.Token -> {
                acc.append(chunk.text)
                if (onPartial != null) {
                    val visible = ActionTagMask.maskForDisplay(acc.toString())
                    onPartial(visible)
                }
                if (streamMode) {
                    val masked = ActionTagMask.maskForDisplay(acc.toString())
                    update {
                        it.copy(text = masked, streaming = true, thinking = false)
                    }
                }
            }
            is BrainChunk.MoodShift -> {
                replyMood = chunk.mood
                receivedMood = true
                onMood(replyMood)
            }
            is BrainChunk.Handoff -> {
                if (!hideHandoff) handoff(AgentTask(kind = chunk.kind, prompt = text))
            }
            is BrainChunk.Error -> {
                errorOccurred = true
                if (acc.isEmpty()) {
                    acc.append(chunk.message)
                }
                update {
                    it.copy(
                        text = ActionTagMask.maskForDisplay(acc.toString()),
                        streaming = false,
                        thinking = false,
                        tags = it.tags + mapOf("error" to "true", "retryPrompt" to text)
                    )
                }
            }
            BrainChunk.Done -> {
                completed = true
                update {
                    it.copy(text = ActionTagMask.maskForDisplay(acc.toString()), streaming = false, thinking = false)
                }
            }
        }
    }

    fun fail() {
        errorOccurred = true
        if (acc.isEmpty()) {
            acc.append(uiString(R.string.ui_chat_incomplete))
        }
    }

    suspend fun dispatch(
        rawFinal: String, controlDispatcher: UnifiedControlDispatcher?, excluded: Boolean, current: () -> Boolean
    ): ControlDispatchResult? {
        return if (!excluded && completed && !errorOccurred && current()) {
            controlDispatcher?.let {
                runCatching { it.processModelReply(text, rawFinal) }
                    .onFailure { e -> if (e is CancellationException) throw e }
                    .getOrNull()
            }
        } else null
    }

    fun replyText(rawFinal: String, dispatched: ControlDispatchResult?, excluded: Boolean): String {
        return MoodTagParser.stripAll(
            if (excluded) ActionTagMask.maskForDisplay(rawFinal) else dispatched?.cleanedText?.ifBlank { rawFinal } ?: rawFinal
        ).second.ifBlank { "我在这里。" }
    }

    fun additions(dispatched: ControlDispatchResult?): List<ChatLine> =
        listOfNotNull(dispatched?.noticeLine, pendingHandoffTask?.let { task ->
            ChatLine(
                role = ChatRole.ASSISTANT,
                text = "可将此任务转交专业搭档 DSH-GO 处理",
                kind = ChatLineKind.HANDOFF,
                task = task
            )
        })

    fun project(
        lines: List<ChatLine>, userId: String, replyId: String, finalText: String,
        localOnly: Boolean, planEligible: Boolean, sessionId: String, localQuestion: Boolean = false
    ): List<ChatLine> = lines.map { line ->
        // Offline and failed account turns stay visible, but a switch to an
        // independent API must not silently replay its unsent question.
        if (line.id == userId) {
            return@map if (offlineReply || errorOccurred || localQuestion) line else line.copy(tags = line.tags - "localOnly")
        }
        if (line.id != replyId) return@map line
        val reply = line.copy(text = finalText)
        val tags = when {
            errorOccurred -> reply.tags + mapOf("error" to "true", "retryPrompt" to text, "localOnly" to "true")
            offlineReply -> reply.tags + mapOf("offlineReply" to "true", "localOnly" to "true")
            localOnly -> reply.tags + ("localOnly" to "true")
            completed && planEligible && acc.isNotBlank() ->
                reply.tags + ("planSource" to sessionId)
            else -> reply.tags
        }
        reply.copy(streaming = false, thinking = false, tags = tags)
    }
}
