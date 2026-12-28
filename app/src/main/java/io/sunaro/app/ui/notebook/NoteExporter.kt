// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.notebook

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.sunaro.app.core.notebook.NoteDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

object NoteExporter {

    private const val KEEP_RECENT_EXPORT_MS = 5 * 60_000L
    private val UNSAFE_EXPORT_CHARS = Regex("[^a-zA-Z0-9\\u4e00-\\u9fa5_-]+")

    fun copyPlainText(context: Context, doc: NoteDocument): Result<Unit> = runCatching {
        val title = doc.title.trim()
        val text = when {
            title.isEmpty() -> doc.content
            doc.content.isEmpty() -> title
            else -> "$title\n\n${doc.content}"
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(doc.title, text))
    }

    suspend fun shareMarkdownFile(context: Context, doc: NoteDocument): Result<Unit> {
        val chooser = withContext(Dispatchers.IO) {
            runCatching { prepareMarkdownShare(context, doc) }
        }.getOrElse { return Result.failure(it) }
        return runCatching { context.startActivity(chooser) }
    }

    suspend fun shareMarkdownBundle(context: Context, title: String, markdown: String): Result<Unit> {
        val doc = NoteDocument(id = "bundle", title = title, content = markdown)
        return shareMarkdownFile(context, doc)
    }

    private fun prepareMarkdownShare(context: Context, doc: NoteDocument): Intent {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - KEEP_RECENT_EXPORT_MS
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(8)?.forEach { file ->
            if (file.lastModified() < cutoff) runCatching { file.delete() }
        }
        val safeTitle = doc.title.replace(UNSAFE_EXPORT_CHARS, "_").trim('_').take(24).ifBlank { "sunaro_note" }
        val unique = UUID.randomUUID().toString().take(8)
        val file = File(dir, "${safeTitle}_${System.currentTimeMillis()}_$unique.md")
        val md = buildString {
            if (doc.title.isNotBlank()) {
                append("# ").append(doc.title.replace('\r', ' ').replace('\n', ' ')).append("\n\n")
            }
            append(doc.content)
        }
        file.writeText(md, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, doc.title)
            clipData = ClipData.newRawUri(doc.title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(intent, doc.title).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
