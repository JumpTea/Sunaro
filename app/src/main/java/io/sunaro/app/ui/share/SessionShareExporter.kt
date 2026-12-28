// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.share

import io.sunaro.app.uiString
import io.sunaro.app.R
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import android.graphics.RectF
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.authorName
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.MoodTagParser
import io.sunaro.app.core.session.SessionMeta
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class ShareImagePalette(
    val backgroundArgb: Int,
    val surfaceArgb: Int,
    val userBubbleArgb: Int,
    val onBackgroundArgb: Int,
    val mutedArgb: Int,
    val primaryArgb: Int,
    val accentArgb: Int
)

object SessionShareExporter {

    private const val IMAGE_WIDTH_PX = 1080
    private const val MAX_IMAGE_HEIGHT_PX = 14000
    private const val MAX_IMAGE_LINES = 30
    private const val MAX_LAYOUT_TEXT_CHARS = 2000
    private const val MAX_LAYOUT_TITLE_CHARS = 120
    private const val KEEP_RECENT_EXPORT_MS = 5 * 60_000L
    private val UNSAFE_EXPORT_CHARS = Regex("[^a-zA-Z0-9\\u4e00-\\u9fa5_-]+")

    fun copyPlainText(context: Context, meta: SessionMeta, lines: List<ChatLine>): Result<String> =
        putPlainTextOnClipboard(context, meta.title, formatPlainText(meta, lines))

    internal fun plainTextFor(meta: SessionMeta, lines: List<ChatLine>): String =
        formatPlainText(meta, lines)

    internal fun putPlainTextOnClipboard(context: Context, label: String, text: String): Result<String> =
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            text
        }

    fun shareMarkdownFile(context: Context, meta: SessionMeta, lines: List<ChatLine>): Result<Unit> = runCatching {
        context.startActivity(prepareMarkdownShare(context, meta, lines))
    }

    internal fun prepareMarkdownShare(context: Context, meta: SessionMeta, lines: List<ChatLine>): Intent {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        pruneOldExports(dir)
        val safeTitle = safeExportName(meta.title, "sunaro_chat")
        val unique = UUID.randomUUID().toString().take(8)
        val file = File(dir, "${safeTitle}_${System.currentTimeMillis()}_$unique.md")
        file.writeText(formatMarkdown(meta, lines), Charsets.UTF_8)
        return shareChooser(context, meta.title, "text/markdown", file)
    }

    fun shareStyledLongImage(
        context: Context,
        meta: SessionMeta,
        lines: List<ChatLine>,
        palette: ShareImagePalette
    ): Result<Unit> = runCatching {
        context.startActivity(prepareStyledLongImage(context, meta, lines, palette))
    }

    internal fun prepareStyledLongImage(
        context: Context,
        meta: SessionMeta,
        lines: List<ChatLine>,
        palette: ShareImagePalette
    ): Intent {
        val exportLines = lines.filter { it.kind == ChatLineKind.TEXT && it.text.isNotBlank() }.takeLast(MAX_IMAGE_LINES)
        val padH = 64f
        val bubbleMaxW = (IMAGE_WIDTH_PX - padH * 2f - 64f).toInt()
        val textMaxW = (IMAGE_WIDTH_PX - padH * 2f).toInt()

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onBackgroundArgb
            textSize = 46f
        }
        val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.mutedArgb
            textSize = 28f
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onBackgroundArgb
            textSize = 36f
        }
        val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.userBubbleArgb
        }

        val timeText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(meta.updatedAt))
        val titleText = truncateForLayout(meta.title, MAX_LAYOUT_TITLE_CHARS)
        val titleLayout = StaticLayout.Builder.obtain(titleText, 0, titleText.length, titlePaint, textMaxW).build()

        val blocks = exportLines.map { line ->
            val w = if (line.role == ChatRole.USER) bubbleMaxW else textMaxW
            val cleanText = truncateForLayout(
                MoodTagParser.stripAll(line.text).second,
                MAX_LAYOUT_TEXT_CHARS
            )
            val layout = StaticLayout.Builder.obtain(cleanText, 0, cleanText.length, bodyPaint, w)
                .setLineSpacing(10f, 1f)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .build()
            line to layout
        }

        val headerHeight = 140 + titleLayout.height + 56
        val footerHeight = 110
        var totalHeight = headerHeight + footerHeight
        blocks.forEach { (line, layout) ->
            totalHeight += layout.height + if (line.role == ChatRole.USER) 64 else 44
        }
        val bitmapHeight = totalHeight.coerceIn(480, MAX_IMAGE_HEIGHT_PX)

        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        pruneOldExports(dir)
        val unique = UUID.randomUUID().toString().take(8)
        val imgFile = File(dir, "sunaro_share_${System.currentTimeMillis()}_$unique.png")

        val bitmap = createBitmap(IMAGE_WIDTH_PX, bitmapHeight)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(palette.backgroundArgb)

            val topGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, IMAGE_WIDTH_PX.toFloat(), 240f,
                    intArrayOf(withAlpha(palette.primaryArgb, 56), withAlpha(palette.accentArgb, 36), 0),
                    null, Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, IMAGE_WIDTH_PX.toFloat(), 240f, topGlowPaint)

            canvas.drawText("Sunaro", padH, 86f, metaPaint)
            canvas.withTranslation(padH, 118f) {
                titleLayout.draw(this)
            }
            canvas.drawText(timeText, padH, 118f + titleLayout.height + 40f, metaPaint)

            var y = headerHeight.toFloat()
            for ((line, layout) in blocks) {
                if (y + layout.height + 80f > bitmapHeight - footerHeight) break
                if (line.role == ChatRole.USER) {
                    val bW = (0 until layout.lineCount).maxOfOrNull { layout.getLineWidth(it) } ?: 120f
                    val boxW = (bW + 56f).coerceAtMost(IMAGE_WIDTH_PX - padH * 2f)
                    val boxH = layout.height + 40f
                    val left = IMAGE_WIDTH_PX - padH - boxW
                    canvas.drawRoundRect(RectF(left, y, left + boxW, y + boxH), 34f, 34f, bubblePaint)
                    canvas.withTranslation(left + 28f, y + 20f) {
                        layout.draw(this)
                    }
                    y += boxH + 28f
                } else {
                    canvas.withTranslation(padH, y) {
                        layout.draw(this)
                    }
                    y += layout.height + 42f
                }
            }

            val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.mutedArgb
                textSize = 26f
            }
            canvas.drawText("Generated by Sunaro", padH, bitmapHeight - 44f, footerPaint)

            FileOutputStream(imgFile).use { bitmap.compress(Bitmap.CompressFormat.PNG, 95, it) }
        } finally {
            bitmap.recycle()
        }

        return shareChooser(context, meta.title, "image/png", imgFile)
    }

    private fun shareChooser(context: Context, title: String, mimeType: String, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            clipData = ClipData.newRawUri(title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(intent, title).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun formatPlainText(meta: SessionMeta, lines: List<ChatLine>): String {
        val visible = lines.filter { it.kind == ChatLineKind.TEXT && it.text.isNotBlank() }
        return buildString {
            val title = singleLine(meta.title)
            if (title.isNotEmpty()) {
                append(title)
                if (visible.isNotEmpty()) append("\n\n")
            }
            visible.forEachIndexed { index, line ->
                if (index > 0) append("\n\n")
                val who = if (line.role == ChatRole.USER) uiString(R.string.ui_session_share_exporter_me) else singleLine(line.authorName)
                val clean = MoodTagParser.stripAll(line.text).second
                append(who).append("：").append(clean)
            }
        }
    }

    private fun formatMarkdown(meta: SessionMeta, lines: List<ChatLine>): String {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(meta.updatedAt))
        val visible = lines.filter { it.kind == ChatLineKind.TEXT && it.text.isNotBlank() }
        return buildString {
            append("# ").append(singleLine(meta.title)).append('\n')
            append(uiString(R.string.ui_session_share_exporter_sunaro_chat_export)).append(dateStr).append("\n\n")
            visible.forEach { line ->
                val who = if (line.role == ChatRole.USER) uiString(R.string.ui_session_share_exporter_me_2) else "### ${singleLine(line.authorName)}"
                val clean = MoodTagParser.stripAll(line.text).second
                append(who).append('\n').append(clean).append("\n\n")
            }
        }
    }

    private fun singleLine(text: String): String = buildString(text.length) {
        var pendingSpace = false
        for (c in text) {
            when {
                c == '\r' || c == '\n' || c == '\t' || c == '\u2028' || c == '\u2029' ->
                    pendingSpace = isNotEmpty()
                c.code < 0x20 || c.code == 0x7F -> Unit
                else -> {
                    if (pendingSpace) {
                        append(' ')
                        pendingSpace = false
                    }
                    append(c)
                }
            }
        }
    }

    private fun safeExportName(rawTitle: String, fallback: String): String =
        rawTitle.replace(UNSAFE_EXPORT_CHARS, "_").trim('_').take(24).ifBlank { fallback }

    private fun truncateForLayout(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        var end = maxChars
        if (end > 0 && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        return text.substring(0, end) + "…"
    }

    private fun pruneOldExports(dir: File, keep: Int = 8) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        val cutoff = System.currentTimeMillis() - KEEP_RECENT_EXPORT_MS
        files.drop(keep).forEach { file ->
            if (file.lastModified() < cutoff) runCatching { file.delete() }
        }
    }

    private fun withAlpha(argb: Int, alpha: Int): Int =
        (argb and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)
}
