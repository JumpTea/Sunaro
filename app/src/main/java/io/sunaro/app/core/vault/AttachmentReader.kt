// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vault

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import io.sunaro.app.core.letters.ProjectDocument
import io.sunaro.app.core.letters.VisualMaterial
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

internal class AttachmentReader(private val resolver: ContentResolver, private val cache: File) {
    class Source(val uri: Uri, val name: String, val image: Boolean)
    data class Snapshot(val file: LocalAttachment, val stamp: ProjectDocument.SourceStamp)

    fun describe(uri: Uri, photo: Boolean): Source {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
        val type = resolver.getType(uri)?.substringBefore(';')?.lowercase()
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        val image = photo || type?.startsWith("image/") == true ||
            name?.substringAfterLast('.')?.lowercase() in setOf("jpeg", "jpg", "png", "webp", "heic", "heif", "gif", "bmp", "avif")
        val title = name?.takeIf { LocalDocumentParser.validTitle(it) } ?: when {
            image -> "IMG.jpg"
            type == VisualMaterial.PDF -> "PDF.pdf"
            type == "text/plain" -> "TXT.txt"
            else -> throw ProjectDocument.Unsupported()
        }
        return Source(uri, title, image)
    }

    fun open(source: Source): Snapshot {
        val limit = if (source.image) LocalDocumentParser.IMAGE_BYTES
            else LocalDocumentParser.limit(LocalDocumentParser.mime(source.name))
        val bytes = resolver.openInputStream(source.uri)?.use { LocalDocumentParser.readBounded(it, limit) }
            ?: throw IOException()
        val attachment = if (source.image) prepareImage(source.name, bytes)
            else LocalDocumentParser.parse(source.name, bytes, ::pdf)
        return Snapshot(attachment, ProjectDocument.SourceStamp.of(bytes))
    }

    fun verify(uri: Uri, expected: ProjectDocument.SourceStamp) {
        val fresh = resolver.openInputStream(uri)?.use { ProjectDocument.SourceStamp.of(it, expected.size) }
        if (fresh != expected) throw ProjectDocument.SourceChanged()
    }

    fun pdf(bytes: ByteArray): ExtractedText {
        // PdfRenderer needs a seekable FD. Unlink the empty inode before writing any plaintext.
        val scratch = File.createTempFile("pdf-", ".tmp", cache)
        return RandomAccessFile(scratch, "rw").use { file ->
            check(scratch.delete())
            file.write(bytes)
            file.seek(0)
            ParcelFileDescriptor.dup(file.fd).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    val count = renderer.pageCount
                    if (count !in 1..VisualMaterial.MAX_PDF_PAGES) throw ProjectDocument.TooManyPages()
                    if (Build.VERSION.SDK_INT < 35) {
                        val result = try { PortablePdf.read(bytes) } catch (_: IllegalArgumentException) { null }
                        return if (result?.pages == count) result else ExtractedText("", count)
                    }
                    val text = StringBuilder()
                    var partial = false
                    for (i in 0 until count) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                        renderer.openPage(i).use { page ->
                            val before = text.length
                            for (part in page.textContents) {
                                if (part.text.isBlank()) continue
                                if (part.text.length >= ProjectDocument.MAX_BYTES - text.length)
                                    throw ProjectDocument.OutputTooLarge()
                                text.append(VisualMaterial.readingText(part.text)).append('\n')
                            }
                            if (before == text.length) partial = true
                        }
                    }
                    ExtractedText(text.toString().trim(), count, partial)
                }
            }
        }
    }
}

private const val EDGE = 1440

private fun prepareImage(name: String, source: ByteArray): LocalAttachment {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(source, 0, source.size, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    require(width > 0 && height > 0)
    if (width.toLong() * height > VisualMaterial.MAX_IMAGE_PIXELS ||
        maxOf(width, height) > 32768) throw VisualMaterial.PreviewTooLarge()
    val options = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inSampleSize = 1
        while (maxOf(width, height) / inSampleSize > EDGE * 1.5) inSampleSize *= 2
    }
    val exif = ExifInterface(source.inputStream())
    var bitmap = BitmapFactory.decodeByteArray(source, 0, source.size, options) ?: throw IOException()
    fun replace(next: Bitmap) {
        if (next !== bitmap) bitmap.recycle()
        bitmap = next
    }
    try {
        val transform = Matrix()
        // ExifInterface defines rotation as the clockwise rotation after a horizontal flip.
        if (exif.isFlipped) transform.setScale(-1f, 1f)
        transform.postRotate(exif.rotationDegrees.toFloat())
        val scale = minOf(1f, EDGE.toFloat() / maxOf(bitmap.width, bitmap.height))
        transform.postScale(scale, scale)
        if (!transform.isIdentity)
            replace(Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true))
        // Re-encoding drops GPS, embedded thumbnails, EXIF and other original metadata.
        val buffer = ByteArrayOutputStream()
        for (quality in listOf(88, 76, 65, 56, 48)) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            buffer.reset()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, buffer)) throw IOException()
            if (buffer.size() in 1..LocalDocumentParser.JPEG_BYTES) {
                return LocalAttachment(name, "image/jpeg", buffer.toByteArray(),
                    dimensions = "${bitmap.width} × ${bitmap.height}")
            }
            if (quality <= 76) replace(bitmap.scale(maxOf(1, bitmap.width * 3 / 4),
                maxOf(1, bitmap.height * 3 / 4), true))
        }
        throw VisualMaterial.PreviewTooLarge()
    } finally {
        bitmap.recycle()
    }
}
