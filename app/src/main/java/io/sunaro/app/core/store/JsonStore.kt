// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.store

import android.content.Context
import kotlinx.coroutines.CancellationException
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
        name == "ai_display.json" || name == "native_profiles.json" || name == "character_cards.json" ||
        name == "whale_memory.json" || name == "gallery_vision_index.json" || name == "user_profile_base.json")

    // New encrypted stores must never accept plaintext JSON migration (prevents tampering injection).
    private fun forbidsLegacyPlaintext(name: String) = name == "user_profile_base.json"

    internal fun clearHistoryWarning() { _historyProblem.value = false }

    private fun isValidName(name: String): Boolean {
        if (name.isEmpty() || name.length > 200) return false
        if (name == "." || name == "..") return false
        var i = 0
        while (i < name.length) {
            val c = name[i]
            if (c == '/' || c == '\\' || c == '\u0000' || c == ':' ||
                c == '<' || c == '>' || c == '"' || c == '|' || c == '?' || c == '*' ||
                c.code < 0x20 || c.code == 0x7F || c.code in 0x80..0x9F ||
                Character.getType(c) == Character.FORMAT.toInt()
            ) return false
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= name.length || !Character.isLowSurrogate(name[i + 1])) return false
                i++
            } else if (Character.isLowSurrogate(c)) {
                return false
            }
            i++
        }
        val safeName = if (name.endsWith(".json")) name else "$name.json"
        return safeName.toByteArray(Charsets.UTF_8).size <= MAX_FILE_NAME_BYTES
    }

    private fun resolve(name: String): File? {
        if (!isValidName(name)) return null
        val safeName = if (name.endsWith(".json")) name else "$name.json"
        val candidate = File(rootDir, safeName)
        return try {
            val rootPath = rootDir.canonicalFile.toPath()
            val targetPath = candidate.canonicalFile.toPath()
            if (targetPath.parent == rootPath && targetPath != rootPath) candidate else null
        } catch (_: Exception) {
            null
        }
    }

    fun fileFor(name: String): File = resolve(name) ?: File(rootDir, INVALID_FILE_NAME)

    fun exists(name: String): Boolean = resolve(name)?.exists() ?: false

    fun <T> read(name: String, serializer: KSerializer<T>): T? = synchronized(lock) {
        val file = resolve(name) ?: return null
        val legacyBak = File(rootDir, "${file.name}.bak")
        val source = when {
            file.exists() -> file
            legacyBak.exists() -> legacyBak
            else -> return null
        }
        return try {
            val bytes = source.readBytes()
            val guarded = protects(file.name)
            // Pre-v1 stores contained JSON objects. Migrate only successfully decoded legacy records.
            val legacy = guarded && !forbidsLegacyPlaintext(file.name) && bytes.firstOrNull { it > 32 } == '{'.code.toByte()
            val decoded = if (guarded && !legacy) historyCipher!!.open(file.name, bytes) else bytes
            CoreJson.decodeFromString(serializer, decoded.toString(Charsets.UTF_8)).also {
                unreadable.remove(file.name)
                if (legacy) write(name, serializer, it)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (protects(file.name)) {
                unreadable.add(file.name)
                _historyProblem.value = true
            }
            null
        }
    }

    fun <T> readOrDefault(name: String, serializer: KSerializer<T>, default: () -> T): T {
        return read(name, serializer) ?: default()
    }

    fun <T> write(name: String, serializer: KSerializer<T>, value: T): Boolean = synchronized(lock) {
        if (!rootDir.exists()) rootDir.mkdirs()
        val target = resolve(name) ?: return false
        if (target.name in unreadable) {
            _historyProblem.value = true
            return false
        }
        val tmp = File(rootDir, "${target.name}.tmp")
        return try {
            val encoded = encodeJsonLossless(CoreJson.encodeToString(serializer, value))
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
        } catch (e: CancellationException) {
            runCatching { tmp.delete() }
            throw e
        } catch (_: Exception) {
            if (protects(target.name)) _historyProblem.value = true
            runCatching { tmp.delete() }
            false
        }
    }

    fun delete(name: String): Boolean = synchronized(lock) {
        val target = resolve(name) ?: return false
        val deleted = if (!target.exists()) true else target.delete()
        runCatching { File(rootDir, "${target.name}.tmp").delete() }
        runCatching { File(rootDir, "${target.name}.bak").delete() }
        runCatching { File(rootDir, "${target.name}.new").delete() }
        if (deleted) unreadable.remove(target.name)
        deleted
    }

    // Escape unpaired UTF-16 surrogates as JSON \uXXXX sequences so UTF-8 encoding is lossless.
    private fun encodeJsonLossless(json: String): ByteArray {
        var needsEscape = false
        var i = 0
        while (i < json.length) {
            val c = json[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < json.length && Character.isLowSurrogate(json[i + 1])) {
                    i += 2
                } else {
                    needsEscape = true
                    break
                }
            } else if (Character.isLowSurrogate(c)) {
                needsEscape = true
                break
            } else {
                i++
            }
        }
        if (!needsEscape) return json.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(json.length + 16)
        i = 0
        while (i < json.length) {
            val c = json[i]
            if (Character.isHighSurrogate(c) && i + 1 < json.length && Character.isLowSurrogate(json[i + 1])) {
                out.append(c).append(json[i + 1])
                i += 2
            } else if (Character.isHighSurrogate(c) || Character.isLowSurrogate(c)) {
                out.append("\\u")
                val hex = c.code.toString(16)
                repeat(4 - hex.length) { out.append('0') }
                out.append(hex)
                i++
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    private companion object {
        const val INVALID_FILE_NAME = "_invalid_name_.json"
        const val MAX_FILE_NAME_BYTES = 255
    }
}
