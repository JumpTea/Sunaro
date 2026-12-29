// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vault

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.scale
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.HistoryCipher
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** Display data only. Never embed file bytes, original URIs or internal paths in a turn. */
@Serializable
internal data class SentAttachment(
    val id: String, val title: String, val image: Boolean, val size: Int, val digest: String,
    val temporary: Boolean = false
) {
    companion object {
        fun tags(items: List<SentAttachment>) = mapOf("attachments" to CoreJson.encodeToString(items))

        fun from(raw: String?): List<SentAttachment> {
            if (raw == null || raw.length > 8192) return emptyList()
            return runCatching {
                CoreJson.decodeFromString<List<SentAttachment>>(raw).take(9).filter {
                    LocalDocumentParser.validTitle(it.title) && it.size > 0
                }
            }.getOrDefault(emptyList())
        }
    }
}

/** Ordinary thumbnails are authenticated with the history key. The bounded temporary cache
 * is scoped to this app instance and never falls through to disk or the vault. */
internal class ChatThumbnails(private val dir: File, private val cipher: HistoryCipher?) {
    private val memory = LinkedHashMap<String, ByteArray>()
    private val safeId = Regex("""(?:nim|[a-f0-9-]{36})_[a-f0-9-]{36}""")

    private fun file(id: String): File {
        require(safeId.matches(id) && !Files.isSymbolicLink(dir.toPath()))
        return File(dir, "$id.jpg").also { require(!Files.isSymbolicLink(it.toPath())) }
    }

    fun prepare(files: List<LocalAttachment>, owner: String, temporary: Boolean): List<SentAttachment> =
        files.map { source ->
            val id = "${owner}_${UUID.randomUUID()}"
            val item = SentAttachment(id, source.title, source.image, source.size, source.digest, temporary)
            try {
                if (source.image) save(item, compress(source.bytes))
                else if (temporary) save(item, source.excerpt.encodeToByteArray())
            } catch (_: Exception) {
                // Retain a tappable file label even when the device cannot generate a thumbnail.
            }
            item
        }

    internal fun save(item: SentAttachment, bytes: ByteArray) {
        require(bytes.size in 1..MAX_BYTES)
        if (item.temporary) synchronized(memory) {
            memory[item.id] = bytes
            while (memory.size > 36 || memory.values.sumOf { it.size } > 4 * 1024 * 1024) {
                memory.remove(memory.keys.first())
            }
        } else {
            val target = file(item.id)
            val sealed = checkNotNull(cipher).seal(target.name, bytes)
            check(dir.isDirectory || dir.mkdirs())
            target.writeBytes(sealed)
        }
    }

    fun read(item: SentAttachment): ByteArray? {
        if (item.temporary) return synchronized(memory) { memory[item.id] }
        if (!item.image) return null
        return runCatching {
            val target = file(item.id)
            require(target.length() in 1L..(MAX_BYTES + 128L))
            checkNotNull(cipher).open(target.name, target.readBytes())
        }.getOrNull()
    }

    fun remove(items: List<SentAttachment>) {
        for (item in items) {
            if (item.temporary) synchronized(memory) { memory.remove(item.id) }
            else if (item.image) runCatching { file(item.id).delete() }
        }
    }

    fun clear(owner: String) {
        if (owner.startsWith("temporary-")) {
            synchronized(memory) { memory.keys.removeAll { it.startsWith("${owner}_") } }
            return
        }
        if (Files.isSymbolicLink(dir.toPath())) return
        dir.listFiles()?.filter { it.name.startsWith("${owner}_") && it.extension == "jpg" &&
            safeId.matches(it.nameWithoutExtension) }?.forEach { it.delete() }
    }

    private fun compress(source: ByteArray): ByteArray {
        val image = requireNotNull(BitmapFactory.decodeByteArray(source, 0, source.size))
        try {
            val scale = minOf(1f, 720f / maxOf(image.width, image.height))
            val small = image.scale((image.width * scale).toInt().coerceAtLeast(1),
                (image.height * scale).toInt().coerceAtLeast(1), true)
            try {
                val out = ByteArrayOutputStream()
                check(small.compress(Bitmap.CompressFormat.JPEG, 82, out))
                return out.toByteArray()
            } finally { if (small !== image) small.recycle() }
        } finally { image.recycle() }
    }

    private companion object { const val MAX_BYTES = 512 * 1024 }
}
