// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.live

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference

/** Owns exactly one virtual display for one Android grant. No frames go to disk. */
internal class LiveProjection(
    private val context: Context,
    private val projection: MediaProjection,
    private val onStopped: () -> Unit,
    private val onFrame: (ByteArray, Long) -> Unit,
    private val onUnavailable: () -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("SunaroScreen").apply { start() }
    private val worker = Handler(thread.looper)
    private var display: VirtualDisplay? = null
    private var size: LiveFrameSize? = null
    private var reader: ImageReader? = null
    private var visible = true
    private var ended = false
    private var unavailable = false
    private val watchdog = Runnable { reportUnavailable() }
    // Android may stop producing buffers when the selected page is still.
    // Ask the compositor for a new frame on the existing display. Never pass
    // off a cached bitmap as a fresh view, even if the last frame looked safe.
    private val refreshStillPage = Runnable {
        val current = display ?: return@Runnable
        val input = reader ?: return@Runnable
        if (ended || !visible || unavailable) return@Runnable
        if (runCatching { current.surface = null }.isFailure) {
            onStopped()
            return@Runnable
        }
        main.postDelayed({
            if (!ended && display === current && reader === input) {
                if (runCatching { current.surface = input.surface }.isFailure) onStopped()
            }
        }, 48L)
    }

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (!ended) onStopped()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            val next = LiveFrameSize.fit(width, height) ?: return
            if (!ended && next != size) replaceReader(next)
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            if (ended || visible == isVisible) return
            visible = isVisible
            if (isVisible) freshFrame() else reportUnavailable()
        }
    }

    fun start() {
        projection.registerCallback(callback, main)
        val first = displaySize()
        val input = newReader(first)
        reader = input
        size = first
        display = requireNotNull(projection.createVirtualDisplay(
            "Sunaro Live", first.width, first.height, density(),
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input.surface, null, main
        ))
        armWatchdog()
    }

    fun configurationChanged() {
        if (!ended && Build.VERSION.SDK_INT < 34) {
            val next = displaySize()
            if (next != size) replaceReader(next)
        }
    }

    /** A new reader prevents an in-flight frame predating a screenshot request from satisfying it. */
    fun freshFrame() {
        unavailable = false
        if (visible) size?.let(::replaceReader) else reportUnavailable()
    }

    private fun replaceReader(next: LiveFrameSize) {
        val current = display ?: return
        val previous = reader
        val changed = runCatching {
            val replacement = newReader(next)
            reader = replacement
            current.surface = null
            if (next != size) current.resize(next.width, next.height, density())
            current.surface = replacement.surface
            size = next
        }
        if (previous !== reader) retire(previous)
        if (changed.isFailure) onStopped() else armWatchdog()
    }

    private fun newReader(size: LiveFrameSize): ImageReader {
        val input = ImageReader.newInstance(size.width, size.height, PixelFormat.RGBA_8888, 2)
        input.setOnImageAvailableListener(FramePump(input), worker)
        return input
    }

    /** Coalesce bursts by reading the latest image at the deadline. Dropping early arrivals
     * outright would miss the final change before a page stops moving. */
    private inner class FramePump(private val input: ImageReader) : ImageReader.OnImageAvailableListener, Runnable {
        private var scheduled = false
        private var nextAt = 0L
        private val pending = AtomicReference<Pair<Long, ByteArray?>?>()
        private val deliver = Runnable {
            val newest = pending.getAndSet(null) ?: return@Runnable
            val jpeg = newest.second
            if (ended || reader !== input || !visible) {
                jpeg?.fill(0)
                return@Runnable
            }
            if (jpeg == null || SystemClock.elapsedRealtime() - newest.first !in 0L..1_000L) {
                jpeg?.fill(0)
                reportUnavailable()
            } else {
                unavailable = false
                armWatchdog()
                main.postDelayed(refreshStillPage, 1_050L)
                onFrame(jpeg, newest.first)
            }
        }

        override fun onImageAvailable(reader: ImageReader) {
            if (scheduled) return
            scheduled = true
            worker.postAtTime(this, maxOf(nextAt, SystemClock.uptimeMillis()))
        }

        override fun run() {
            scheduled = false
            val image = runCatching { input.acquireLatestImage() }.getOrNull() ?: return
            val stamp = SystemClock.elapsedRealtime()
            // Use the realtime service's cadence. Screenshot requests use a new
            // reader and are therefore never held behind the periodic timer.
            nextAt = SystemClock.uptimeMillis() + 1_000L
            val jpeg = image.use { runCatching { encode(it) }.getOrNull() }
            val replaced = pending.getAndSet(stamp to jpeg)
            if (replaced == null) main.post(deliver) else replaced.second?.fill(0)
        }
    }

    private fun encode(image: Image): ByteArray? {
        val plane = image.planes.singleOrNull() ?: return null
        val pixels = plane.buffer
        if (plane.pixelStride != 4 ||
            !LiveFramePixels.readable(pixels, image.width, image.height, plane.rowStride)
        ) return null
        val bitmap = createBitmap(image.width, image.height)
        try {
            bitmap.copyPixelsFromBuffer(LiveFramePixels.pack(pixels, image.width, image.height, plane.rowStride))
            val bytes = ByteArrayOutputStream()
            return if (bitmap.compress(Bitmap.CompressFormat.JPEG, 86, bytes)) bytes.toByteArray() else null
        } finally {
            bitmap.recycle()
        }
    }

    private fun armWatchdog() {
        main.removeCallbacks(refreshStillPage)
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, 3_000)
    }

    private fun reportUnavailable() {
        if (ended || unavailable) return
        unavailable = true
        main.removeCallbacks(refreshStillPage)
        onUnavailable()
    }

    fun close() {
        if (ended) return
        ended = true
        main.removeCallbacks(refreshStillPage)
        main.removeCallbacks(watchdog)
        runCatching { projection.unregisterCallback(callback) }
        runCatching { display?.release() }
        display = null
        retire(reader)
        reader = null
        runCatching { projection.stop() }
        thread.quitSafely()
    }

    private fun retire(input: ImageReader?) {
        if (input == null) return
        input.setOnImageAvailableListener(null, null)
        // ImageReader.close invalidates the byte buffers. Serialize with any encoding in progress.
        worker.post { input.close() }
    }

    private fun density() = context.resources.configuration.densityDpi.coerceAtLeast(1)

    @Suppress("DEPRECATION")
    private fun displaySize(): LiveFrameSize {
        val displayContext = if (Build.VERSION.SDK_INT >= 30) {
            val screen = requireNotNull(context.getSystemService(DisplayManager::class.java))
                .getDisplay(android.view.Display.DEFAULT_DISPLAY)
            context.createDisplayContext(requireNotNull(screen))
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION, null)
        } else context
        val windows = requireNotNull(displayContext.getSystemService(WindowManager::class.java))
        return requireNotNull(if (Build.VERSION.SDK_INT >= 30) {
            val bounds = windows.maximumWindowMetrics.bounds
            LiveFrameSize.fit(bounds.width(), bounds.height())
        } else {
            val point = Point().also { windows.defaultDisplay.getRealSize(it) }
            LiveFrameSize.fit(point.x, point.y)
        })
    }
}
