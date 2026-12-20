// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.share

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

    fun copyPlainText(context: Context, meta: SessionMeta, lines: List<ChatLine>): Result<String> = runCatching {
        val text = formatPlainText(meta, lines)
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(meta.title, text))
        text
    }

    fun shareMarkdownFile(context: Context, meta: SessionMeta, lines: List<ChatLine>): Result<Unit> = runCatching {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        pruneOldExports(dir)
        val safeTitle = meta.title.replace(Regex("[^a-zA-Z0-9\\u4e00-\\u9fa5_-]+"), "_").take(24).ifBlank { "sunaro_chat" }
        val file = File(dir, "${safeTitle}_${System.currentTimeMillis()}.md")
        file.writeText(formatMarkdown(meta, lines), Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, meta.title)
            clipData = ClipData.newRawUri(meta.title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, meta.title).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun shareStyledLongImage(
        context: Context,
        meta: SessionMeta,
        lines: List<ChatLine>,
        palette: ShareImagePalette
    ): Result<Unit> = runCatching {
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
        val titleLayout = StaticLayout.Builder.obtain(meta.title, 0, meta.title.length, titlePaint, textMaxW).build()

        val blocks = exportLines.map { line ->
            val w = if (line.role == ChatRole.USER) bubbleMaxW else textMaxW
            val cleanText = MoodTagParser.stripAll(line.text).second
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
        val imgFile = File(dir, "sunaro_share_${System.currentTimeMillis()}.png")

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

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", imgFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, meta.title)
            clipData = ClipData.newRawUri(meta.title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, meta.title).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    private fun formatPlainText(meta: SessionMeta, lines: List<ChatLine>): String {
        val visible = lines.filter { it.kind == ChatLineKind.TEXT && it.text.isNotBlank() }
        return buildString {
            append(meta.title).append("\n\n")
            visible.forEach { line ->
                val who = if (line.role == ChatRole.USER) "我" else line.authorName
                val clean = MoodTagParser.stripAll(line.text).second
                append(who).append("：").append(clean).append("\n\n")
            }
        }.trim()
    }

    private fun formatMarkdown(meta: SessionMeta, lines: List<ChatLine>): String {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(meta.updatedAt))
        val visible = lines.filter { it.kind == ChatLineKind.TEXT && it.text.isNotBlank() }
        return buildString {
            append("# ").append(meta.title).append('\n')
            append("> Sunaro 对话导出 · ").append(dateStr).append("\n\n")
            visible.forEach { line ->
                val who = if (line.role == ChatRole.USER) "### 我" else "### ${line.authorName}"
                val clean = MoodTagParser.stripAll(line.text).second
                append(who).append('\n').append(clean).append("\n\n")
            }
        }
    }

    private fun pruneOldExports(dir: File, keep: Int = 8) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        files.drop(keep).forEach { runCatching { it.delete() } }
    }

    private fun withAlpha(argb: Int, alpha: Int): Int =
        (argb and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)
}
