// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.store

import android.content.Context
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Shared JSON configuration for all EmanatorCore persisted models.
 */
val CoreJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = true
}

val CorePrettyJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = true
    prettyPrint = true
}

/**
 * Lightweight crash-safe typed JSON persistence backed by [AtomicFile] under
 * `<filesDir>/emanator/<name>.json`.
 */
class JsonStore internal constructor(
    private val rootDir: File,
    internal val historyCipher: HistoryCipher? = null
) {

    constructor(context: Context) : this(
        File(context.applicationContext.filesDir, "emanator").apply {
            if (!exists()) mkdirs()
        },
        HistoryCipher.android()
    )

    private val lock = Any()
    private val unreadable = mutableSetOf<String>()
    private val _historyProblem = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val historyProblem: kotlinx.coroutines.flow.StateFlow<Boolean> = _historyProblem

    private fun protects(name: String) = historyCipher != null && (name.startsWith("session_") ||
        name.startsWith("avatar_") ||
        name == "letters.json" || name == "sessions_index.json" || name == "memory_profile.json" ||
        name == "native_profiles.json" || name == "whale_memory.json" || name == "gallery_vision_index.json")

    internal fun clearHistoryWarning() { _historyProblem.value = false }

    fun fileFor(name: String): File {
        val safeName = if (name.endsWith(".json")) name else "$name.json"
        return File(rootDir, safeName)
    }

    fun exists(name: String): Boolean = fileFor(name).exists()

    fun <T> read(name: String, serializer: KSerializer<T>): T? = synchronized(lock) {
        val file = fileFor(name)
        val legacyBak = File(rootDir, "${file.name}.bak")
        val source = when {
            file.exists() -> file
            legacyBak.exists() -> legacyBak
            else -> return null
        }
        return runCatching {
            val bytes = source.readBytes()
            val guarded = protects(file.name)
            // Pre-v1 stores contained JSON objects. Migrate only successfully decoded legacy records.
            val legacy = guarded && bytes.firstOrNull { it > 32 } == '{'.code.toByte()
            val decoded = if (guarded && !legacy) historyCipher!!.open(file.name, bytes) else bytes
            CoreJson.decodeFromString(serializer, decoded.toString(Charsets.UTF_8)).also {
                unreadable.remove(file.name)
                if (legacy) write(name, serializer, it)
            }
        }.onFailure {
            if (protects(file.name)) {
                unreadable.add(file.name)
                _historyProblem.value = true
            }
        }.getOrNull()
    }

    fun <T> readOrDefault(name: String, serializer: KSerializer<T>, default: () -> T): T {
        return read(name, serializer) ?: default()
    }

    fun <T> write(name: String, serializer: KSerializer<T>, value: T): Boolean = synchronized(lock) {
        if (!rootDir.exists()) rootDir.mkdirs()
        val target = fileFor(name)
        val tmp = File(rootDir, "${target.name}.tmp")
        if (target.name in unreadable) {
            _historyProblem.value = true
            return false
        }
        return try {
            val encoded = CoreJson.encodeToString(serializer, value).toByteArray(Charsets.UTF_8)
            val bytes = if (protects(target.name)) historyCipher!!.seal(target.name, encoded) else encoded
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            runCatching { File(rootDir, "${target.name}.bak").delete() }
            runCatching { File(rootDir, "${target.name}.new").delete() }
            true
        } catch (_: Exception) {
            if (protects(target.name)) _historyProblem.value = true
            runCatching { tmp.delete() }
            false
        }
    }

    fun delete(name: String): Boolean = synchronized(lock) {
        val target = fileFor(name)
        val deleted = if (!target.exists()) true else target.delete()
        runCatching { File(rootDir, "${target.name}.tmp").delete() }
        runCatching { File(rootDir, "${target.name}.bak").delete() }
        runCatching { File(rootDir, "${target.name}.new").delete() }
        if (deleted) unreadable.remove(target.name)
        deleted
    }
}
