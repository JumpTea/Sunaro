// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri
import android.view.Surface
import android.view.TextureView
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lightweight zero-dependency animated background engine supporting both:
 * 1. Looping silent video (`video/mp4`, `video/webm`) via center-cropped [TextureView] + [MediaPlayer].
 * 2. Animated images (`image/gif`, `image/webp`) via platform [ImageDecoder] / [AnimatedImageDrawable] (API 28+),
 *    gracefully degrading to sampled static frame on API 26–27.
 */
@Composable
fun LocalAnimatedBackground(
    uriString: String,
    dim: Float,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isVideo = remember(uriString) {
        val uri = runCatching { uriString.toUri() }.getOrNull()
        val mime = uri?.let { runCatching { context.contentResolver.getType(it) }.getOrNull() }.orEmpty()
        val lower = uriString.lowercase()
        mime.startsWith("video/") ||
            lower.endsWith(".mp4") ||
            lower.endsWith(".webm") ||
            lower.endsWith(".mov")
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (isVideo) {
            SilentVideoLoopView(uriString = uriString, modifier = Modifier.fillMaxSize())
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            AnimatedDrawableLoopView(uriString = uriString, modifier = Modifier.fillMaxSize())
        } else {
            LocalImageBackground(uriString = uriString, dim = 0f, modifier = Modifier.fillMaxSize())
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background.copy(alpha = dim.coerceIn(0f, 0.85f)))
        )
    }
}

@Composable
private fun AnimatedDrawableLoopView(
    uriString: String,
    modifier: Modifier = Modifier
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val drawable by produceState<Drawable?>(initialValue = null, key1 = uriString) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val uri = uriString.toUri()
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                    val maxDim = maxOf(info.size.width, info.size.height)
                    if (maxDim > 1440) {
                        val scale = 1440f / maxDim
                        decoder.setTargetSize(
                            (info.size.width * scale).toInt().coerceAtLeast(1),
                            (info.size.height * scale).toInt().coerceAtLeast(1)
                        )
                    }
                }
            }.getOrNull()
        }
    }

    DisposableEffect(drawable, lifecycleOwner) {
        val anim = drawable as? AnimatedImageDrawable
        anim?.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
        anim?.start()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> anim?.start()
                Lifecycle.Event.ON_STOP -> anim?.stop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            anim?.stop()
        }
    }

    val current = drawable ?: return
    AndroidView(
        factory = { ctx ->
            ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
        },
        update = { imageView ->
            if (imageView.drawable !== current) {
                imageView.setImageDrawable(current)
                (current as? AnimatedImageDrawable)?.start()
            }
        },
        modifier = modifier
    )
}

@Composable
private fun SilentVideoLoopView(
    uriString: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val holder = remember(uriString) { VideoPlayerHolder() }

    DisposableEffect(uriString, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> holder.resume()
                Lifecycle.Event.ON_STOP -> holder.pause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            holder.release()
        }
    }

    key(uriString) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = false
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            holder.attach(context, uriString.toUri(), Surface(st), this@apply, w, h)
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                            holder.applyCenterCrop(this@apply, w, h)
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            holder.release()
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            },
            modifier = modifier
        )
    }
}

private class VideoPlayerHolder {
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var videoW: Int = 0
    private var videoH: Int = 0
    private var prepared: Boolean = false
    private var started: Boolean = true

    fun attach(
        context: android.content.Context,
        uri: Uri,
        surface: Surface,
        view: TextureView,
        viewW: Int,
        viewH: Int
    ) {
        release()
        this.surface = surface
        started = true
        runCatching {
            val mp = MediaPlayer()
            player = mp
            mp.setSurface(surface)
            mp.setDataSource(context, uri)
            mp.setVolume(0f, 0f)
            mp.isLooping = true
            mp.setOnVideoSizeChangedListener { _, w, h ->
                videoW = w
                videoH = h
                applyCenterCrop(view, view.width.coerceAtLeast(viewW), view.height.coerceAtLeast(viewH))
            }
            mp.setOnPreparedListener {
                prepared = true
                applyCenterCrop(view, view.width.coerceAtLeast(viewW), view.height.coerceAtLeast(viewH))
                if (started && player === it) {
                    runCatching { it.start() }
                }
            }
            mp.prepareAsync()
        }.onFailure {
            release()
        }
    }

    fun applyCenterCrop(view: TextureView, viewW: Int, viewH: Int) {
        if (videoW <= 0 || videoH <= 0 || viewW <= 0 || viewH <= 0) return
        val scaleX = videoW.toFloat() / viewW.toFloat()
        val scaleY = videoH.toFloat() / viewH.toFloat()
        val maxScale = maxOf(1f / scaleX, 1f / scaleY)
        val finalScaleX = scaleX * maxScale
        val finalScaleY = scaleY * maxScale
        val matrix = Matrix().apply {
            setScale(finalScaleX, finalScaleY, viewW / 2f, viewH / 2f)
        }
        view.setTransform(matrix)
    }

    fun pause() {
        started = false
        if (prepared) runCatching { if (player?.isPlaying == true) player?.pause() }
    }

    fun resume() {
        started = true
        if (prepared) runCatching { if (player?.isPlaying == false) player?.start() }
    }

    fun release() {
        val wasPrepared = prepared
        prepared = false
        val mp = player
        player = null
        val surf = surface
        surface = null
        runCatching {
            if (wasPrepared) mp?.stop()
            mp?.release()
        }
        runCatching { surf?.release() }
    }
}
