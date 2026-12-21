// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.session

import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.store.HistoryCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal enum class LiveMediaKind { FRAME, INPUT, OUTPUT }
internal enum class ArchiveProblem { LOW_SPACE, BUSY, WRITE, READ, DELETE }

internal data class LiveMediaRef(
    val session: String,
    val key: String = "${System.currentTimeMillis()}_${UUID.randomUUID()}"
) {
    val time get() = key.substringBefore('_').toLongOrNull() ?: 0L
}

internal class LiveMediaItem(
    val kind: LiveMediaKind,
    val bytes: ByteArray,
    val type: String,
    val question: String = "",
    val caption: String = ""
) {
    fun asFrame(): ImageAttachment {
        require(kind == LiveMediaKind.FRAME && type == "jpeg")
        return ImageAttachment(base64Data = Base64.getEncoder().encodeToString(bytes))
    }
}

internal data class ArchiveIndex(val records: List<LiveMediaRef>, val bytes: Long, val allBytes: Long)

/** Media is never added to the JSON transcript, model history, system gallery or share intents. */
internal class LiveArchive(
    private val folder: File,
    private val cipher: HistoryCipher,
    scope: CoroutineScope,
    private val space: (File) -> Long = { android.os.StatFs(it.path).availableBytes },
    private val allowed: (String) -> Boolean
) {
    private val lock = Any()
    private val revision = AtomicLong()
    private val _problem = MutableStateFlow<ArchiveProblem?>(null)
    val problem = _problem.asStateFlow()
    private val _version = MutableStateFlow(0L)
    val version = _version.asStateFlow()

    private class Pending(val epoch: Long, val ref: LiveMediaRef, val size: Long, val make: () -> LiveMediaItem)
    private val queuedBytes = AtomicLong()
    private val queue = Channel<Pending>(20)
    private val worker = scope.launch(Dispatchers.IO) {
        for (item in queue) {
            try {
                synchronized(lock) {
                    if (item.epoch == revision.get() && allowed(item.ref.session)) write(item)
                }
            } catch (_: Exception) {
                _problem.value = ArchiveProblem.WRITE
            } finally {
                queuedBytes.addAndGet(-item.size)
            }
        }
    }

    fun recording(id: String): LiveRecording? =
        if (ID.matches(id) && allowed(id)) LiveRecording(this, id, revision.get()) else null

    fun dismissProblem() { _problem.value = null }

    internal fun submit(epoch: Long, ref: LiveMediaRef, size: Int, make: () -> LiveMediaItem) {
        if (epoch != revision.get() || !allowed(ref.session)) return
        val count = size.toLong()
        val queued = queuedBytes.addAndGet(count)
        if (!worker.isActive || queued > MAX_QUEUE || !queue.trySend(Pending(epoch, ref, count, make)).isSuccess) {
            queuedBytes.addAndGet(-count)
            _problem.value = ArchiveProblem.BUSY
        }
    }

    private fun file(ref: LiveMediaRef): File {
        require(ID.matches(ref.session) && KEY.matches(ref.key))
        return File(File(folder, ref.session), ref.key)
    }

    private fun write(pending: Pending) {
        val ref = pending.ref
        val target = file(ref)
        val dir = checkNotNull(target.parentFile)
        check(dir.isDirectory || dir.mkdirs())
        if (space(dir) < RESERVE + pending.size) {
            _problem.value = ArchiveProblem.LOW_SPACE
            return
        }
        val media = pending.make()
        require(media.bytes.size in 1..MAX_ITEM)
        val payload = ByteArrayOutputStream(media.bytes.size + 128)
        DataOutputStream(payload).use {
            it.writeUTF(media.kind.name)
            it.writeUTF(media.type)
            it.writeUTF(media.question.take(1000))
            it.writeUTF(media.caption.take(6000))
            it.write(media.bytes)
        }
        val encoded = cipher.seal("${ref.session}/${ref.key}", payload.toByteArray())
        val temp = File(dir, ref.key + ".part")
        try {
            FileOutputStream(temp).use { out ->
                out.write(encoded)
                out.fd.sync()
            }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            _version.value++
        } finally {
            temp.delete()
        }
    }

    fun read(ref: LiveMediaRef): LiveMediaItem? = synchronized(lock) {
        try {
            val target = file(ref)
            // A visible row may still finish decoding after a confirmed delete.
            if (!target.exists()) return null
            require(target.length() in 1L..(MAX_ITEM + 65536L))
            val raw = cipher.open("${ref.session}/${ref.key}", target.readBytes())
            DataInputStream(ByteArrayInputStream(raw)).use {
                val kind = LiveMediaKind.valueOf(it.readUTF())
                val type = it.readUTF()
                val question = it.readUTF()
                val caption = it.readUTF()
                LiveMediaItem(kind, it.readBytes(), type, question, caption)
            }
        } catch (_: Exception) {
            _problem.value = ArchiveProblem.READ
            null
        }
    }

    fun index(id: String, all: Boolean = false): ArchiveIndex = synchronized(lock) {
        val records = mutableListOf<LiveMediaRef>()
        var total = 0L
        var bytes = 0L
        directories().forEach { dir ->
            dir.listFiles()?.forEach { item ->
                if (KEY.matches(item.name)) {
                    val size = item.length()
                    total += size
                    if (dir.name == id) bytes += size
                    if (all || dir.name == id) records += LiveMediaRef(dir.name, item.name)
                }
            }
        }
        ArchiveIndex(records.sortedByDescending { it.key }, bytes, total)
    }

    /** Deletion is a barrier for queued writes and late playback callbacks. */
    fun clear(id: String? = null): Boolean = synchronized(lock) {
        if (id != null && !ID.matches(id)) return false
        revision.incrementAndGet()
        val success = runCatching {
            if (!folder.exists()) return@runCatching true
            val dirs = if (id == null) {
                checkNotNull(folder.listFiles()).filter { it.isDirectory && ID.matches(it.name) }
            } else listOf(File(folder, id))
            dirs.filter { it.exists() }.all { dir ->
                dir.listFiles()?.all { it.isFile && it.delete() } == true && dir.delete()
            }
        }.getOrDefault(false)
        if (!success) _problem.value = ArchiveProblem.DELETE
        _version.value++
        success
    }

    private fun directories() = folder.listFiles()?.filter { it.isDirectory && ID.matches(it.name) }.orEmpty()

    companion object {
        private val ID = Regex("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")
        private val KEY = Regex("[0-9]{10,18}_${ID.pattern}")
        private const val RESERVE = 16L * 1024 * 1024
        private const val MAX_ITEM = 8 * 1024 * 1024
        private const val MAX_QUEUE = 12L * 1024 * 1024
    }
}

/** The session and deletion epoch are frozen before any recording starts. */
internal class LiveRecording(
    private val archive: LiveArchive,
    private val id: String,
    private val epoch: Long
) {
    fun frame(image: ImageAttachment, question: String?): (String) -> Unit {
        val ref = LiveMediaRef(id)
        fun store(answer: String) = archive.submit(epoch, ref, image.base64Data.length) {
            LiveMediaItem(LiveMediaKind.FRAME, Base64.getDecoder().decode(image.base64Data), "jpeg", question.orEmpty(), answer)
        }
        store("")
        return ::store
    }

    fun sound(bytes: ByteArray, type: String, input: Boolean, text: String = "") {
        if (bytes.isEmpty()) return
        val snapshot = bytes.copyOf()
        archive.submit(epoch, LiveMediaRef(id), snapshot.size) {
            LiveMediaItem(if (input) LiveMediaKind.INPUT else LiveMediaKind.OUTPUT, snapshot, type, caption = text)
        }
    }
}
