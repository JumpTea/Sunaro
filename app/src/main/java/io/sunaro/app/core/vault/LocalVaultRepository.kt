// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vault

import io.sunaro.app.core.letters.ProjectDocument
import io.sunaro.app.core.store.JsonStore
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.Serializable

internal enum class VaultFilter { RECOMMENDED, FAVORITES, ALL }

@Serializable
internal data class VaultEntry(
    val id: String,
    val sha256: String,
    val title: String,
    val mime: String,
    val size: Int,
    val timestamp: Long,
    val favorite: Boolean,
    val summary: String,
    val pages: Int
) {
    val image get() = mime == "image/jpeg"
    override fun toString() = "VaultEntry(private)"
}

@Serializable
private class VaultIndex(val version: Int, val entries: List<VaultEntry>)

internal fun List<VaultEntry>.matching(filter: VaultFilter, query: String): List<VaultEntry> {
    val keyword = query.trim()
    val matching = this.filter { (filter != VaultFilter.FAVORITES || it.favorite) &&
        (it.title.contains(keyword, true) || it.summary.contains(keyword, true) || it.mime.contains(keyword, true)) }
    return if (filter == VaultFilter.RECOMMENDED)
        matching.sortedWith(compareByDescending<VaultEntry> { it.favorite }.thenByDescending { it.timestamp }).take(12)
    else matching.sortedByDescending { it.timestamp }
}

/** Blocking operations. All instances for a core serialize changes on its JsonStore.
 * Filenames are opaque. Both the index and each copy use authenticated, name-bound encryption. */
internal class LocalVaultRepository(private val store: JsonStore, private val now: () -> Long = System::currentTimeMillis) {
    private val index = store.fileFor(INDEX)
    private val directory = File(index.parentFile, "vault")
    private val cipher get() = checkNotNull(store.historyCipher)
    class Full : Exception()

    fun list(): List<VaultEntry> = synchronized(store) { readIndex() }

    fun search(query: String, filter: VaultFilter = VaultFilter.ALL) = list().matching(filter, query)

    private fun file(id: String): File {
        require(id.length == 36 && UUID.fromString(id).toString() == id)
        return File(directory, id)
    }

    private fun readIndex(): List<VaultEntry> {
        check(store.historyCipher != null && !Files.isSymbolicLink(directory.toPath()))
        check(!Files.isSymbolicLink(index.toPath()))
        if (!index.exists()) {
            // A missing index with an existing copy is not a fresh installation.
            check(!directory.exists() || directory.list()?.isEmpty() == true)
            check(!File(index.path + ".bak").exists() && !File(index.path + ".tmp").exists())
            return emptyList()
        }
        check(index.isFile && index.length() in 1L..MAX_INDEX)
        val snapshot = checkNotNull(store.read(INDEX, VaultIndex.serializer()))
        val rows = snapshot.entries
        check(snapshot.version == 1 && rows.size <= MAX_FILES)
        check(rows.map { it.id }.distinct().size == rows.size && rows.map { it.sha256 }.distinct().size == rows.size)
        for (row in rows) {
            check(LocalDocumentParser.validTitle(row.title) && row.sha256.matches(SHA) && row.timestamp >= 0)
            check(row.summary.length <= 160 && row.pages in 0..100)
            if (row.image) check(row.size in 1..LocalDocumentParser.JPEG_BYTES)
            else check(row.mime == LocalDocumentParser.mime(row.title) && row.size in 1..LocalDocumentParser.limit(row.mime))
            val copy = file(row.id)
            check(!Files.isSymbolicLink(copy.toPath()) && copy.isFile && copy.length() == row.size + ENVELOPE)
        }
        check(rows.sumOf { it.size } <= MAX_BYTES)
        // Only after authenticating the entire index, remove ciphertext left by an interrupted
        // write or delete. This directory is private to this repository.
        val live = rows.mapTo(mutableSetOf()) { it.id }
        directory.listFiles()?.forEach { copy ->
            if (copy.name !in live && !Files.isSymbolicLink(copy.toPath()) && copy.isFile &&
                (copy.name.matches(COPY_NAME) || copy.name.startsWith("copy-") && copy.extension == "tmp")) {
                check(copy.delete())
            }
        }
        return rows
    }

    private fun commit(entries: List<VaultEntry>) {
        check(store.write(INDEX, VaultIndex.serializer(), VaultIndex(1, entries)))
    }

    private fun decrypt(entry: VaultEntry): ByteArray {
        val bytes = cipher.open("vault/${entry.id}", file(entry.id).readBytes())
        check(bytes.size == entry.size && ProjectDocument.SourceStamp.of(bytes).digest == entry.sha256)
        return bytes
    }

    fun reuse(id: String, pdf: (ByteArray) -> ExtractedText = PortablePdf::read): LocalAttachment {
        val (row, bytes) = synchronized(store) {
            val entry = readIndex().single { it.id == id }
            entry to decrypt(entry)
        }
        return if (row.image) LocalAttachment(row.title, row.mime, bytes, dimensions = row.summary)
            else LocalDocumentParser.parse(row.title, bytes, pdf)
    }

    /** Commit all items of an accepted send together. No reads, writes or recency changes for temporary chats. */
    fun save(items: List<LocalAttachment>, temporary: Boolean) {
        if (temporary || items.isEmpty()) return
        synchronized(store) {
            val rows = readIndex().toMutableList()
            val fresh = mutableListOf<Pair<VaultEntry, ByteArray>>()
            val time = now()
            require(time >= 0)
            for (item in items.distinctBy { it.digest }) {
                require(LocalDocumentParser.validTitle(item.title) && item.sendable)
                require(item.digest == ProjectDocument.SourceStamp.of(item.bytes).digest)
                require(item.summary.length <= 160 && item.pages in 0..100)
                if (!item.image) require(item.mime == LocalDocumentParser.mime(item.title))
                val existing = rows.find { it.sha256 == item.digest }
                if (existing != null) {
                    check(decrypt(existing).contentEquals(item.bytes))
                    rows.remove(existing)
                    rows.add(0, existing.copy(timestamp = time))
                } else {
                    val row = VaultEntry(UUID.randomUUID().toString(), item.digest, item.title, item.mime,
                        item.size, time, false, item.summary, item.pages)
                    rows.add(0, row)
                    fresh += row to item.bytes
                }
            }
            if (rows.size > MAX_FILES || rows.sumOf { it.size } > MAX_BYTES) throw Full()
            // A committed empty index distinguishes an interrupted first write from a lost index.
            if (!index.exists()) commit(emptyList())
            check(directory.isDirectory || directory.mkdir())
            val created = mutableListOf<File>()
            var committed = false
            try {
                for ((row, data) in fresh) {
                    val target = file(row.id)
                    val tmp = File.createTempFile("copy-", ".tmp", directory)
                    try {
                        val sealed = cipher.seal("vault/${row.id}", data)
                        FileOutputStream(tmp).use { it.write(sealed); it.fd.sync() }
                        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                        created += target
                    } finally {
                        tmp.delete()
                    }
                }
                commit(rows)
                committed = true
            } finally {
                if (!committed) created.forEach { it.delete() }
            }
        }
    }

    fun toggleFavorite(id: String) = synchronized(store) {
        val rows = readIndex()
        val row = rows.single { it.id == id }
        decrypt(row)
        commit(rows.map { if (it.id == id) it.copy(favorite = !it.favorite) else it })
    }

    fun delete(id: String) = synchronized(store) {
        val rows = readIndex()
        val row = rows.single { it.id == id }
        decrypt(row)
        commit(rows - row)
        if (!file(row.id).delete()) {
            commit(rows)
            error("Vault copy could not be removed")
        }
    }

    companion object {
        internal const val INDEX = "vault-index"
        const val MAX_FILES = 120
        const val MAX_BYTES = 64 * 1024 * 1024
        private const val MAX_INDEX = 1024L * 1024
        private const val ENVELOPE = 32L // HistoryCipher v1 magic, nonce and authentication tag
        private val SHA = Regex("[a-f0-9]{64}")
        private val COPY_NAME = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
    }
}
