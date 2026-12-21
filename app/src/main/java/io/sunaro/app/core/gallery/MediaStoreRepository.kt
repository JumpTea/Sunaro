// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import io.sunaro.app.core.vision.VisualSignature
import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import io.sunaro.app.core.brain.ImageAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** A visible window is never evidence that an older file was deleted. */
class MediaStoreRepository(context: Context) : GalleryMedia {
    private val app = context.applicationContext
    private val sampler = MediaSampler(app)
    private val _items = MutableStateFlow<List<MediaItem>>(emptyList())
    override val items = _items.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()
    private val _failed = MutableStateFlow(false)
    val failed = _failed.asStateFlow()
    private var generation = 0L

    fun access(): GalleryAccess {
        fun granted(permission: String) =
            ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT < 33) {
            val all = granted(Manifest.permission.READ_EXTERNAL_STORAGE)
            return GalleryAccess(all, all, false)
        }
        return GalleryAccess(
            granted(Manifest.permission.READ_MEDIA_IMAGES),
            granted(Manifest.permission.READ_MEDIA_VIDEO),
            Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        )
    }

    @Synchronized
    fun invalidate() {
        generation++
        _items.value = emptyList()
        _failed.value = false
        _loading.value = false
    }

    suspend fun refresh() {
        val token = synchronized(this) {
            invalidate()
            _loading.value = true
            generation
        }
        try {
            val grants = access()
            val combined = coroutineScope {
                MediaKind.entries.filter(grants::allows).map { kind ->
                    async(Dispatchers.IO) { query(kind) }
                }.flatMap { it.await() }.sortedByDescending { it.dateModifiedSec }.take(MAX_QUERY_ITEMS)
            }
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                if (generation == token) {
                    if (grants == access()) {
                        _items.value = combined
                    } else {
                        // Permission changed while querying: discard mixed results and expose the failure.
                        _failed.value = true
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            synchronized(this) { if (generation == token) _failed.value = true }
        } finally {
            synchronized(this) { if (generation == token) _loading.value = false }
        }
    }

    override suspend fun isCurrent(item: MediaItem): Boolean = withContext(Dispatchers.IO) {
        if (!access().allows(item.kind) || item !in items.value) return@withContext false
        try {
            val row = query(item.kind, item.contentUri.toUri()).singleOrNull()
                ?: return@withContext false
            row.id == item.id && row.kind == item.kind &&
                row.dateModifiedSec == item.dateModifiedSec && row.sizeBytes == item.sizeBytes
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun encodeForVision(item: MediaItem, indexing: Boolean): ImageAttachment? =
        if (indexing) sampler.encodeForVision(item, 768, 75) else sampler.encodeForVision(item)

    override suspend fun signature(item: MediaItem): VisualSignature? = sampler.signature(item)

    private suspend fun query(kind: MediaKind, single: Uri? = null): List<MediaItem> {
        val image = kind == MediaKind.IMAGE
        val collection = if (image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaColumns.MIME_TYPE, MediaColumns.DATE_MODIFIED, MediaColumns.SIZE,
            MediaColumns.WIDTH, MediaColumns.HEIGHT,
            if (image) MediaStore.Images.Media.ORIENTATION else MediaStore.Video.Media.DURATION
        )
        val rows = ArrayList<MediaItem>()
        val cursor = app.contentResolver.query(
            single ?: collection, projection, null, null, "${MediaColumns.DATE_MODIFIED} DESC"
        ) ?: error("MediaStore unavailable")
        cursor.use { c ->
            val col = projection.map { c.getColumnIndexOrThrow(it) }
            while (rows.size < MAX_QUERY_ITEMS && c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val id = c.getLong(col[0])
                if (id < 0L) continue
                rows.add(
                    MediaItem(
                        id = id,
                        contentUri = ContentUris.withAppendedId(collection, id).toString(),
                        displayName = c.getString(col[1]).orEmpty(),
                        bucketName = c.getString(col[2]).orEmpty(),
                        mimeType = c.getString(col[3]).orEmpty(),
                        kind = kind,
                        dateModifiedSec = c.getLong(col[4]),
                        sizeBytes = c.getLong(col[5]).coerceAtLeast(0L),
                        width = c.getInt(col[6]).coerceAtLeast(0),
                        height = c.getInt(col[7]).coerceAtLeast(0),
                        durationMs = if (image) 0L else c.getLong(col[8]).coerceAtLeast(0L),
                        orientationDeg = if (image) c.getInt(col[8]) else 0
                    )
                )
            }
        }
        return rows
    }

    companion object {
        const val MAX_QUERY_ITEMS = 500
    }
}
