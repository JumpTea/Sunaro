// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import io.sunaro.app.core.vision.VisualSignature
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.core.graphics.get
import androidx.core.graphics.scale
import androidx.core.net.toUri
import io.sunaro.app.core.brain.ImageAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max

internal class MediaSampler(private val app: Context) {
    suspend fun encodeForVision(
        item: MediaItem,
        maxSidePx: Int = 1024,
        jpegQuality: Int = 82
    ): ImageAttachment? = withContext(Dispatchers.IO) {
        try {
            val uri = item.contentUri.toUri()
            val bitmap = if (item.kind == MediaKind.VIDEO) {
                extractVideoFrame(uri, item, maxSidePx)
            } else {
                decodeDownsampledImage(uri, maxSidePx)
            } ?: return@withContext null

            var scaled: Bitmap? = null
            var upright: Bitmap? = null
            try {
                scaled = scaleIfNeeded(bitmap, maxSidePx)
                upright = rotateIfNeeded(scaled, if (item.kind == MediaKind.IMAGE) item.orientationDeg else 0)
                val out = ByteArrayOutputStream()
                if (!upright.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(50, 95), out)) return@withContext null
                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                ImageAttachment(mimeType = "image/jpeg", base64Data = b64)
            } finally {
                if (upright != null && upright !== scaled && upright !== bitmap) upright.recycle()
                if (scaled != null && scaled !== bitmap) scaled.recycle()
                bitmap.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun signature(item: MediaItem): VisualSignature? = withContext(Dispatchers.IO) {
        if (item.kind != MediaKind.IMAGE) return@withContext null
        try {
            val uri = item.contentUri.toUri()
            val raw = decodeDownsampledImage(uri, maxSidePx = 64) ?: return@withContext null
            var upright: Bitmap? = null
            var tiny: Bitmap? = null
            try {
                upright = rotateIfNeeded(raw, item.orientationDeg)
                tiny = upright.scale(VisualSignature.SIDE, VisualSignature.SIDE)
                VisualSignature.sample { x, y -> tiny[x, y] }
            } finally {
                if (tiny != null && tiny !== upright) tiny.recycle()
                if (upright != null && upright !== raw) upright.recycle()
                raw.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeDownsampledImage(uri: Uri, maxSidePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val maxOrig = max(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (maxOrig / (sample * 2) >= maxSidePx) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun extractVideoFrame(uri: Uri, item: MediaItem, maxSidePx: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(app, uri)
            val targetUs = ((item.durationMs / 2L).coerceAtLeast(0L)) * 1000L
            val ratio = maxSidePx.toFloat() / max(item.width, item.height).coerceAtLeast(1)
            val w = (item.width * ratio.coerceAtMost(1f)).toInt().coerceAtLeast(1)
            val h = (item.height * ratio.coerceAtMost(1f)).toInt().coerceAtLeast(1)
            if (Build.VERSION.SDK_INT >= 27 && w > 1 && h > 1) {
                retriever.getScaledFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
            } else {
                retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun rotateIfNeeded(src: Bitmap, degrees: Int): Bitmap {
        val norm = ((degrees % 360) + 360) % 360
        if (norm == 0) return src
        val matrix = Matrix().apply { postRotate(norm.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    private fun scaleIfNeeded(src: Bitmap, maxSidePx: Int): Bitmap {
        val maxSide = max(src.width, src.height)
        if (maxSide <= maxSidePx) return src
        val ratio = maxSidePx.toFloat() / maxSide.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return src.scale(w, h)
    }
}
