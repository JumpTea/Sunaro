// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import io.sunaro.app.R
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.vault.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.uiString
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One in-memory composer. Never save URIs, previews, pending captures or drafts in a Bundle. */
internal class HomeAttachments(
    private val vm: SunaroViewModel,
    private val scope: CoroutineScope,
    val session: String,
    private val persona: HomePersona?,
    private val recipient: ProjectRecipient?
) {
    val vault = LocalVaultRepository(vm.core.store)
    private val app = vm.getApplication<Application>()
    private val reader = AttachmentReader(app.contentResolver, app.cacheDir)
    private val serial = Mutex()
    private val jobs = mutableMapOf<AttachmentSlot, Job>()
    private var selection: Job? = null
    private var describing by mutableStateOf(false)
    var queue by mutableStateOf(AttachmentQueue())
        private set
    var error by mutableStateOf<String?>(null)
    var menu by mutableStateOf(false)
    var vaultOpen by mutableStateOf(false)
    var pending: File? = null
    var closed = false
        private set
    private var vision by mutableStateOf<VisionTarget?>(null)
    private var text by mutableStateOf<LetterTarget?>(null)
    val temporary get() = session.isTemporaryChat
    val loading get() = describing || queue.loading
    val attached get() = describing || queue.slots.isNotEmpty()
    val configured get() = if (queue.images > 0) vision != null else text != null

    private fun textTarget() = if (persona == null || vm.core.brain.usesAccountForHome()) vm.core.letters.target()
        else if (vm.core.brain.hasCloudModel()) LetterTarget.api(vm.settings.value.brain) else null

    fun current() = !closed && vm.activeSessionId.value == session &&
        (persona == null || vm.settings.value.persona == persona)

    private fun add(slot: AttachmentSlot): Boolean {
        val next = queue.add(slot)
        if (next == null || !current()) {
            slot.dispose()
            error = uiString(R.string.ui_vault_limits)
            return false
        }
        if (queue.slots.isEmpty()) text = textTarget()
        if (slot.image && queue.images == 0) vision = vm.core.brain.visionTarget()
        queue = next
        read(slot)
        return true
    }

    fun select(uris: List<Uri>, photo: Boolean, capture: File? = null) {
        if (!current() || uris.isEmpty() || describing) {
            capture?.delete()
            return
        }
        if (uris.size > AttachmentQueue.MAX_IMAGES + AttachmentQueue.MAX_DOCUMENTS ||
            uris.any { it.scheme != "content" || it.authority.isNullOrBlank() }) {
            capture?.delete()
            error = uiString(R.string.ui_vault_limits)
            return
        }
        describing = true
        error = null
        selection = scope.launch {
            var owned = false
            try {
                for (uri in uris.distinct()) {
                    val source = try {
                        withTimeout(15_000) { runInterruptible(Dispatchers.IO) { reader.describe(uri, photo) } }
                    } catch (_: Exception) {
                        ensureActive()
                        null
                    }
                    if (!current()) return@launch
                    val slot = AttachmentSlot(source?.name ?: uiString(R.string.ui_vault_unknown),
                        source?.image ?: photo, read = {
                            val described = source ?: reader.describe(uri, photo)
                            val (file, stamp) = reader.open(described)
                            if (capture != null) {
                                capture.delete()
                                ReviewedAttachment(file)
                            } else ReviewedAttachment(file) { reader.verify(uri, stamp) }
                        }, dispose = { capture?.delete() })
                    if (add(slot)) owned = true
                }
            } finally {
                describing = false
                if (!owned) capture?.delete()
            }
        }
    }

    fun reuse(entry: VaultEntry): Boolean {
        error = null
        return add(AttachmentSlot(entry.title, entry.image, read = {
            val copy = vault.reuse(entry.id, reader::pdf)
            ReviewedAttachment(copy) { check(vault.list().any { it.id == entry.id && it.sha256 == copy.digest }) }
        }))
    }

    private fun read(slot: AttachmentSlot) {
        jobs[slot] = scope.launch {
            try {
                val result = serial.withLock {
                    withTimeout(20_000) { runInterruptible(Dispatchers.IO, slot.read) }
                }
                ensureActive()
                if (current()) queue = queue.replace(slot, slot.finish(result, null))
            } catch (e: Exception) {
                ensureActive()
                if (current()) queue = queue.replace(slot, slot.finish(null, e))
            } finally {
                jobs.remove(slot)
            }
        }
    }

    fun retry(slot: AttachmentSlot) {
        if (slot !in queue.slots || slot.failure == null || !current()) return
        val next = slot.retry()
        error = null
        queue = queue.replace(slot, next)
        read(next)
    }

    fun remove(slot: AttachmentSlot) {
        jobs.remove(slot)?.cancel()
        queue = queue.remove(slot)
        error = null
    }

    fun close() {
        closed = true
        selection?.cancel()
        jobs.values.toList().forEach { it.cancel() }
        queue.slots.forEach { it.dispose() }
        pending?.delete()
        queue = AttachmentQueue()
    }

    private fun save(files: List<LocalAttachment>) {
        try {
            vault.save(files, temporary)
        } catch (_: LocalVaultRepository.Full) {
            vm.showBanner(uiString(R.string.ui_vault_full))
        } catch (_: Exception) {
            vm.showBanner(uiString(R.string.ui_vault_save_failed))
        }
    }

    fun question(prompt: String) = prompt.trim().ifBlank { uiString(R.string.ui_vault_question) }

    fun submit(prompt: String, profileGeneration: Long? = null): Boolean {
        if (!current() || loading || !queue.canSend) {
            error = uiString(if (queue.slots.any { it.ready?.file?.scanned == true }) R.string.ui_vault_scan
                else R.string.ui_vault_not_ready)
            return false
        }
        val question = question(prompt)
        val whale = persona == HomePersona.WHALE
        val photos = queue.images
        if (photos > 0 && question.length > VisualMaterial.MAX_QUESTION_CHARS) {
            error = uiString(R.string.ui_home_attachments_shorten_image_question_400_characters)
            return false
        }
        val visual = vision.takeIf { photos > 0 }
        val core = vm.core
        if (!configured || whale && visual != null && !visual.isDeepSeek ||
            persona == null && recipient == null) {
            error = uiString(R.string.ui_home_attachments_model_changed_missing_check_settings)
            return false
        }
        val batch = AttachmentBatch(queue.slots.map { checkNotNull(it.ready) }, text, visual, whale,
            session.takeIf { temporary }, ::save)
        fun valid() = batch.valid(core.brain, textTarget()) && vm.activeSessionId.value == session &&
            (persona == null || vm.settings.value.persona == persona)
        if (!valid()) {
            error = uiString(R.string.ui_home_attachments_model_changed_missing_check_settings)
            return false
        }
        val accepted = if (persona == null) {
            core.letters.continueChat(question, requireNotNull(recipient), profileGeneration = profileGeneration, attachments = batch)
        } else {
            core.conversation.sendAttachment(session, persona, question, {}, batch) {
                batch.analyze(core.brain, question, ::valid)
            }
        }
        if (accepted) {
            queue = AttachmentQueue()
            error = null
        } else error = uiString(R.string.ui_vault_not_sent)
        return accepted
    }
}

@Composable
internal fun rememberAttachments(vm: SunaroViewModel, session: String, persona: HomePersona? = null,
    recipient: ProjectRecipient? = null): HomeAttachments {
    val scope = rememberCoroutineScope()
    val state = remember(vm, session, persona, recipient) { HomeAttachments(vm, scope, session, persona, recipient) }
    DisposableEffect(state) { onDispose { state.close() } }
    return state
}
