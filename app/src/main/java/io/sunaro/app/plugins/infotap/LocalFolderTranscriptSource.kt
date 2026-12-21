// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.infotap

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.TranscriptSource
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.awaitResponse
import io.sunaro.app.core.voice.VoiceVendor
import io.sunaro.app.core.voice.VoiceChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
private data class TranscriptCacheState(
    val entries: Map<String, String> = emptyMap()
)

internal fun transcriptEndpoint(settings: CoreSettings, dedicated: Boolean): String? {
    val custom = settings.voice.asrVendor == VoiceVendor.OPENAI_COMPAT && settings.voice.asrEndpoint.isNotBlank()
    val raw = (if (custom) settings.voice.asrEndpoint else settings.brain.endpoint).trim().trimEnd('/')
    val endpoint = if (raw.endsWith("/audio/transcriptions")) raw
        else "${raw.removeSuffix("/chat/completions")}/audio/transcriptions"
    // Reject raw characters that URL parsers silently normalize (e.g. backslash treated as slash)
    // so the returned endpoint is canonical and matches the validated origin exactly.
    if (endpoint.any { it == '\\' || it.code <= 0x20 || it.code == 0x7F }) return null
    val parsed = endpoint.toHttpUrlOrNull() ?: return null
    if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty() ||
        parsed.query != null || parsed.fragment != null) return null
    if (!dedicated && !CoreHttp.sameSecureOrigin(settings.brain.endpoint.trim(), endpoint)) return null
    return endpoint
}

/**
 * Compliant opt-in local recording directory watcher & transcriber backed by Android SAF
 * (`ACTION_OPEN_DOCUMENT_TREE`).
 *
 * By compliance design, Sunaro NEVER performs live or background call recording; it reads only
 * files inside the folder explicitly selected by the user.
 */
class LocalFolderTranscriptSource(
    private val context: Context,
    private val settingsRepo: CoreSettingsRepository,
    private val secrets: SecretStore,
    private val store: JsonStore,
    private val bus: SignalBus
) : TranscriptSource {

    private val httpClient = CoreHttp.client(connectSec = 15, readSec = 60)
        .newBuilder().retryOnConnectionFailure(false).followRedirects(false).build()

    private val cacheLock = Any()

    override suspend fun pull(since: Long): List<InfoItem> = withContext(Dispatchers.IO) {
        val reviewed = settingsRepo.current()
        val cfg = reviewed.transcript
        val folder = InboxAccess.approvedFolder(context, cfg) ?: return@withContext emptyList()
        fun stillAllowed(): Boolean {
            val current = settingsRepo.current()
            return current.transcript == cfg && InboxAccess.approvedFolder(context, cfg) == folder
        }

        val treeUri = runCatching { cfg.treeUri.toUri() }.getOrNull() ?: return@withContext emptyList()
        val entries = scanFolder(treeUri, since)
        if (entries.isEmpty()) return@withContext emptyList()

        val textSidecars = entries.filter { it.isText }.associateBy { it.baseName.lowercase() }
        val audioEntries = entries.filter { !it.isText }
            .sortedByDescending { it.lastModified }
            .take(MAX_PULL_FILES)

        val cache = loadCache().toMutableMap()
        var cacheDirty = false
        val items = mutableListOf<InfoItem>()

        for (audio in audioEntries) {
            ensureActive()
            if (!stillAllowed()) return@withContext emptyList()
            val cacheKey = "$folder:${InboxAccess.folderId(audio.docId)}:${audio.lastModified}"
            var summary = cache[cacheKey]

            if (summary == null) {
                val sidecar = textSidecars[audio.baseName.lowercase()]
                summary = when {
                    sidecar != null -> readSidecarText(sidecar.uri)
                    cfg.cloudTranscribe -> transcribeViaCloud(audio, reviewed)
                    else -> null
                } ?: buildLocalAudioSummary(audio)

                if (!stillAllowed()) return@withContext emptyList()
                cache[cacheKey] = summary
                cacheDirty = true
                bus.tryEmit(
                    Signal(
                        topic = Topics.INFO_TRANSCRIPT,
                        tags = mapOf("name" to audio.displayName)
                    )
                )
            }

            items.add(
                InfoItem(
                    id = "transcript:$cacheKey",
                    kind = InfoSourceKind.TRANSCRIPT,
                    sourcePkg = "local.recordings",
                    sourceLabel = "本地录音",
                    title = takeSafely(audio.baseName, 36),
                    body = takeSafely(summary, 180),
                    timestamp = audio.lastModified,
                    threadKey = "transcript:$folder:${takeSafely(audio.baseName.lowercase(), 80)}"
                )
            )
        }

        if (!stillAllowed()) return@withContext emptyList()
        if (cacheDirty) {
            saveCache(cache)
        }
        items
    }

    private data class FolderEntry(
        val docId: String,
        val uri: Uri,
        val displayName: String,
        val baseName: String,
        val mimeType: String,
        val lastModified: Long,
        val sizeBytes: Long,
        val isText: Boolean
    )

    private fun scanFolder(treeUri: Uri, since: Long): List<FolderEntry> {
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return emptyList()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        )

        val list = mutableListOf<FolderEntry>()
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                val idCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val modCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                val sizeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                while (c.moveToNext()) {
                    val docId = if (idCol >= 0) c.getString(idCol).orEmpty() else ""
                    val name = if (nameCol >= 0) c.getString(nameCol).orEmpty() else ""
                    val mime = if (mimeCol >= 0) c.getString(mimeCol).orEmpty() else ""
                    val mod = if (modCol >= 0) c.getLong(modCol) else 0L
                    val size = if (sizeCol >= 0) c.getLong(sizeCol) else 0L
                    if (docId.isBlank() || name.isBlank() || mod < since) continue

                    val ext = name.substringAfterLast('.', "").lowercase()
                    val isAudio = ext in AUDIO_EXTENSIONS || mime.startsWith("audio/")
                    val isText = ext in TEXT_EXTENSIONS
                    if (!isAudio && !isText) continue

                    list.add(
                        FolderEntry(
                            docId = docId,
                            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
                            displayName = name,
                            baseName = name.substringBeforeLast('.', name),
                            mimeType = mime.ifBlank { "audio/mp4" },
                            lastModified = mod,
                            sizeBytes = size,
                            isText = isText
                        )
                    )
                }
            }
        }
        return list
    }

    private fun readSidecarText(uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val buf = ByteArray(MAX_SIDECAR_BYTES)
                var total = 0
                while (total < buf.size) {
                    val read = stream.read(buf, total, buf.size - total)
                    if (read <= 0) break
                    total += read
                }
                String(buf, 0, total, Charsets.UTF_8)
                    .trim()
                    .replace(Regex("\\s+"), " ")
                    .let { takeSafely(it, 200) }
            }?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private suspend fun transcribeViaCloud(entry: FolderEntry, reviewed: CoreSettings): String? {
        if (entry.sizeBytes <= 0L || entry.sizeBytes > MAX_CLOUD_AUDIO_BYTES) return null
        fun allowed(): Boolean {
            val now = settingsRepo.current()
            return now.transcript.cloudTranscribe && now.transcript == reviewed.transcript &&
                now.voice == reviewed.voice && now.brain == reviewed.brain &&
                InboxAccess.approvedFolder(context, now.transcript) != null
        }
        if (!allowed()) return null
        val dedicated = if (reviewed.voice.asrVendor == VoiceVendor.OPENAI_COMPAT &&
            reviewed.voice.asrEndpoint.isNotBlank()) VoiceChannel.LISTEN.dedicated(reviewed.voice, secrets.get(SecretStore.KEY_VOICE_ASR_API))
            else null
        val url = transcriptEndpoint(reviewed, dedicated != null) ?: return null
        val apiKey = dedicated ?: secrets.get(SecretStore.KEY_BRAIN_API)?.takeIf { it.isNotBlank() } ?: return null

        val audioBytes = runCatching {
            context.contentResolver.openInputStream(entry.uri)?.use { input ->
                val bytes = ByteArray(entry.sizeBytes.toInt())
                var at = 0
                while (at < bytes.size) {
                    val count = input.read(bytes, at, bytes.size - at)
                    if (count <= 0) return@use null
                    at += count
                }
                bytes.takeIf { input.read() == -1 }
            }
        }.getOrNull() ?: return null
        currentCoroutineContext().ensureActive()
        if (!allowed()) return null
        val extension = entry.displayName.substringAfterLast('.', "").lowercase().takeIf { it in AUDIO_EXTENSIONS }
        val mediaType = runCatching { entry.mimeType.toMediaType() }.getOrNull()
            ?: "audio/mp4".toMediaType()
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", reviewed.transcript.model.ifBlank { "whisper-1" })
            .addFormDataPart(
                "file",
                if (extension == null) "recording" else "recording.$extension",
                audioBytes.toRequestBody(mediaType)
            )
            .build()

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .post(body)
            .build()

        return try {
            httpClient.newCall(request).awaitResponse().use outer@{ resp ->
                if (!resp.isSuccessful) return@outer null
                val raw = resp.body?.byteStream()?.use {
                    readBoundedUtf8(it, MAX_ASR_RESPONSE_BYTES)
                } ?: return@outer null
                CoreJson.parseToJsonElement(raw).jsonObject["text"]?.jsonPrimitive?.content
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { takeSafely(it, MAX_SUMMARY_CHARS).trim() }
                    ?.takeIf { it.isNotBlank() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private fun readBoundedUtf8(input: java.io.InputStream, maxBytes: Int): String? {
        val buf = ByteArray(maxBytes + 1)
        var total = 0
        while (total < buf.size) {
            val read = input.read(buf, total, buf.size - total)
            if (read <= 0) break
            total += read
        }
        if (total > maxBytes) return null
        return String(buf, 0, total, Charsets.UTF_8)
    }

    private fun buildLocalAudioSummary(entry: FolderEntry): String {
        val durationSec = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, entry.uri)
                val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                (ms / 1000L).coerceAtLeast(1L)
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
        return if (durationSec != null) {
            val formatted = when {
                durationSec < 60L -> "$durationSec 秒"
                durationSec % 60L == 0L -> "${durationSec / 60L} 分"
                else -> "${durationSec / 60L} 分 ${durationSec % 60L} 秒"
            }
            "本地录音备忘（时长 $formatted）"
        } else {
            "本地录音备忘（${takeSafely(entry.displayName.trim(), 80)}）"
        }
    }

    private fun loadCache(): Map<String, String> = synchronized(cacheLock) {
        store.readOrDefault(CACHE_STORE_NAME, TranscriptCacheState.serializer()) {
            TranscriptCacheState()
        }.entries
    }

    private fun saveCache(map: Map<String, String>) = synchronized(cacheLock) {
        val trimmed = if (map.size <= MAX_CACHE_ENTRIES) {
            map
        } else {
            map.entries.toList().takeLast(MAX_CACHE_ENTRIES).associate { it.toPair() }
        }
        store.write(CACHE_STORE_NAME, TranscriptCacheState.serializer(), TranscriptCacheState(trimmed))
    }

    companion object {
        private const val CACHE_STORE_NAME = "transcript_cache"
        private const val MAX_CACHE_ENTRIES = 100
        private const val MAX_PULL_FILES = 10
        private const val MAX_SIDECAR_BYTES = 16_384
        private const val MAX_ASR_RESPONSE_BYTES = 1_048_576
        private const val MAX_SUMMARY_CHARS = 4_000
        private const val MAX_CLOUD_AUDIO_BYTES = 15L * 1024L * 1024L
        private val AUDIO_EXTENSIONS = setOf("m4a", "mp3", "wav", "amr", "aac", "ogg", "opus")
        private val TEXT_EXTENSIONS = setOf("txt", "srt", "md")
    }
}
