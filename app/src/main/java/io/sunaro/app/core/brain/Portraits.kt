// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import android.content.ContentResolver
import android.graphics.Bitmap
import androidx.core.graphics.scale
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Locale

/** Local-only square thumbnails. No URI, EXIF, or full resolution original enters a theme or prompt. */
@Serializable
internal data class Portrait(val jpeg: String)

internal class Portraits(private val store: JsonStore) {
    private val lock = Mutex()
    private val images = MutableStateFlow<Map<HomePersona, Bitmap>>(emptyMap())
    val selected = images.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        lock.withLock {
            images.value = buildMap {
                for (who in HomePersona.entries) {
                    if (who == HomePersona.CARD) continue
                    val data = read(who) ?: continue
                    val bytes = runCatching { Base64.getDecoder().decode(data.jpeg) }.getOrNull() ?: continue
                    if (bytes.size > MAX_JPEG) continue
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth != SIDE || bounds.outHeight != SIDE) continue
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { put(who, it) }
                }
            }
        }
    }

    suspend fun choose(who: HomePersona, resolver: ContentResolver, uri: Uri?): Boolean =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (uri == null) {
                    if (!store.delete(key(who))) return@withLock false
                    images.value = images.value - who
                    return@withLock true
                }
                if (uri.scheme != ContentResolver.SCHEME_CONTENT) return@withLock false
                try {
                    val square = thumbnail(resolver, uri)
                    val encoded = ByteArrayOutputStream().use {
                        check(square.compress(Bitmap.CompressFormat.JPEG, 92, it))
                        it.toByteArray()
                    }
                    if (encoded.size > MAX_JPEG) return@withLock false
                    val portrait = Portrait(Base64.getEncoder().encodeToString(encoded))
                    if (!store.write(key(who), Portrait.serializer(), portrait)) return@withLock false
                    images.value = images.value + (who to square)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
        }

    private fun read(who: HomePersona) = store.read(key(who), Portrait.serializer())

    companion object {
        private const val SIDE = 320
        private const val MAX_JPEG = 320 * 1024
        internal fun key(who: HomePersona) = if (who == HomePersona.DEFAULT) "avatar_solano" else "avatar_" + who.name.lowercase(Locale.ROOT)

        internal fun sample(width: Int, height: Int): Int {
            require(width in 1..65536 && height in 1..65536)
            var factor = 1
            while (maxOf(width, height) / factor > 1280) factor *= 2
            return factor
        }

        internal fun cardImage(resolver: ContentResolver, uri: Uri): String {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            return encodeCardImage(thumbnail(resolver, uri))
        }

        // Use the exact bytes whose PNG metadata was checked. A content URI may change between reads.
        internal fun cardImage(png: ByteArray): String {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(png, 0, png.size, opts)
            opts.inSampleSize = sample(opts.outWidth, opts.outHeight)
            opts.inJustDecodeBounds = false
            val image = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size, opts))
            return encodeCardImage(squareCrop(image))
        }

        private fun encodeCardImage(image: Bitmap): String {
            return try {
                val bytes = ByteArrayOutputStream().use {
                    check(image.compress(Bitmap.CompressFormat.JPEG, 85, it))
                    it.toByteArray()
                }
                Base64.getEncoder().encodeToString(bytes).also { require(it.length <= 160_000) }
            } finally { image.recycle() }
        }

        internal fun cardBitmap(value: String): Bitmap? {
            if (value.isEmpty() || value.length > 160_000) return null
            return runCatching {
                val bytes = Base64.getDecoder().decode(value)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth == SIDE && bounds.outHeight == SIDE)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        }

        private fun thumbnail(resolver: ContentResolver, uri: Uri): Bitmap {
            val bitmap = if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, header, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(sample(header.size.width, header.size.height))
                }
            } else {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                opts.inSampleSize = sample(opts.outWidth, opts.outHeight)
                opts.inJustDecodeBounds = false
                requireNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) })
            }
            return squareCrop(bitmap)
        }

        private fun squareCrop(bitmap: Bitmap): Bitmap {
            val edge = minOf(bitmap.width, bitmap.height)
            val center = Bitmap.createBitmap(bitmap, (bitmap.width - edge) / 2, (bitmap.height - edge) / 2, edge, edge)
            val square = center.scale(SIDE, SIDE)
            if (center != square && center != bitmap) center.recycle()
            if (bitmap != square) bitmap.recycle()
            return square
        }
    }
}
