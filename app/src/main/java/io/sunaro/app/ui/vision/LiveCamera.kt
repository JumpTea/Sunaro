// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Build
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.get
import androidx.core.graphics.scale
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.vision.*
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

private data class Lens(
    val id: String, val size: PreviewSize, val sensor: Int, val front: Boolean, val canFlip: Boolean,
    val torch: Boolean, val max: Float, val ratioControl: Boolean, val array: Rect?
)

/** A single preview surface. No recording, still captures, storage or background services. */
internal class LiveCamera(
    private val view: TextureView,
    private val wantFront: Boolean,
    private val onReady: (front: Boolean, canFlip: Boolean) -> Unit,
    private val onFrame: (LiveFrameSource, Long) -> Unit,
    private val onError: () -> Unit
) : TextureView.SurfaceTextureListener, LiveFrameSource {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager = view.context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var lens: Lens? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var output: Surface? = null
    private var closed = false
    private var lastFrame = 0L
    private var lastRotation = -1
    private var ready = false

    private var snapshot by mutableStateOf<Bitmap?>(null)
    val frozen get() = snapshot != null
    val hasTorch get() = !closed && lens?.torch == true
    val maxZoom get() = if (closed) 1f else lens?.max ?: 1f
    var torchEnabled by mutableStateOf(false)
        private set
    var zoomRatio by mutableFloatStateOf(1f)
        private set

    // A failed optional control must leave the last good repeating request in place.
    fun setTorch(enabled: Boolean): Boolean {
        if (!hasTorch || !repeatPreview(enabled, zoomRatio)) return false
        torchEnabled = enabled
        return true
    }

    fun setZoom(ratio: Float): Float {
        val next = OmnimodalCallEngine.clampZoomRatio(ratio, maxZoom = maxZoom)
        if (next != zoomRatio && repeatPreview(torchEnabled, next)) zoomRatio = next
        return zoomRatio
    }

    private fun repeatPreview(torch: Boolean, zoom: Float): Boolean {
        val device = camera ?: return false
        val active = session ?: return false
        val surface = output ?: return false
        val selected = lens ?: return false
        if (closed || !surface.isValid) return false
        return runCatching {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(surface)
            if (hasTorch) builder.set(CaptureRequest.FLASH_MODE,
                if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            if (Build.VERSION.SDK_INT >= 30 && selected.ratioControl) {
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
            } else if (zoom > 1f) selected.array?.let { area ->
                val crop = Rect(area)
                crop.inset(((area.width() - area.width() / zoom) / 2).toInt(),
                    ((area.height() - area.height() / zoom) / 2).toInt())
                builder.set(CaptureRequest.SCALER_CROP_REGION, crop)
            }
            active.setRepeatingRequest(builder.build(), null, main)
        }.isSuccess
    }

    // Only the UI thread owns the inspection bitmap. Workers receive independent pixels.
    fun setFrozen(frozen: Boolean) {
        if (frozen == this.frozen) return
        if (frozen) {
            if (closed || view.width <= 0 || view.height <= 0) return
            snapshot = sample(PreviewSize(view.width, view.height).fit(1280))
        } else {
            val old = snapshot
            snapshot = null
            old?.recycle()
        }
    }

    fun drawFrozen(scope: DrawScope) = with(scope) {
        val image = snapshot ?: return@with
        drawImage(image.asImageBitmap(), dstSize = IntSize(size.width.toInt(), size.height.toInt()))
    }

    fun attach() {
        view.surfaceTextureListener = this
        if (view.isAvailable) view.surfaceTexture?.let { onSurfaceTextureAvailable(it, view.width, view.height) }
    }

    private fun choose(viewSize: PreviewSize): Lens {
        val ids = manager.cameraIdList.mapNotNull { id ->
            val info = manager.getCameraCharacteristics(id)
            val facing = info[CameraCharacteristics.LENS_FACING]
            if (facing != CameraCharacteristics.LENS_FACING_FRONT && facing != CameraCharacteristics.LENS_FACING_BACK) null
            else id to (facing == CameraCharacteristics.LENS_FACING_FRONT)
        }
        val (id, front) = ids.firstOrNull { it.second == wantFront } ?: ids.first()
        val info = manager.getCameraCharacteristics(id)
        val map = checkNotNull(info[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP])
        val sizes = map.getOutputSizes(SurfaceTexture::class.java).map { PreviewSize(it.width, it.height) }
        val array = info[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]?.takeUnless { it.isEmpty }
        val range = if (Build.VERSION.SDK_INT >= 30) info[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE] else null
        val ratio = range != null && range.contains(1f) && range.upper.isFinite()
        val max = when {
            ratio -> range?.upper
            array != null -> info[CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM]
            else -> null
        }?.takeIf { it.isFinite() && it >= 1f } ?: 1f
        return Lens(id, viewSize.select(sizes), info[CameraCharacteristics.SENSOR_ORIENTATION] ?: 0,
            front, ids.any { it.second != front }, info[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true,
            max, ratio, array)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (closed || output != null) return
        lastFrame = SystemClock.elapsedRealtime()
        main.postDelayed(watchdog, STALL_MS)
        prepare {
            val selected = withContext(Dispatchers.IO) { choose(PreviewSize(width, height)) }
            if (closed) return@prepare
            lens = selected
            transform()
            texture.setDefaultBufferSize(selected.size.width, selected.size.height)
            output = Surface(texture)
            withContext(Dispatchers.IO) {
                if (view.context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                    throw SecurityException()
                ensureActive()
                manager.openCamera(selected.id, deviceEvents, main)
            }
        }
    }

    private fun prepare(block: suspend () -> Unit) {
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { fail() }
        }
    }

    private val deviceEvents = object : CameraDevice.StateCallback() {
        override fun onDisconnected(device: CameraDevice) { device.close(); fail() }
        override fun onError(device: CameraDevice, error: Int) { device.close(); fail() }

        @Suppress("DEPRECATION") // API 26 and 27 use this overload.
        override fun onOpened(device: CameraDevice) {
            val surface = output
            if (closed || surface == null) return device.close()
            camera = device
            prepare {
                withContext(Dispatchers.IO) { device.createCaptureSession(listOf(surface), captureEvents, main) }
            }
        }
    }

    private val captureEvents = object : CameraCaptureSession.StateCallback() {
        override fun onConfigureFailed(session: CameraCaptureSession) { session.close(); fail() }

        override fun onConfigured(value: CameraCaptureSession) {
            val device = camera
            val surface = output
            if (closed || surface == null || device == null) return value.close()
            session = value
            prepare {
                withContext(Dispatchers.IO) {
                    val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    request.addTarget(surface)
                    ensureActive()
                    value.setRepeatingRequest(request.build(), null, main)
                }
            }
        }
    }

    private fun transform() {
        val l = lens ?: return
        val (w, h) = view.width to view.height
        if (w <= 0 || h <= 0) return
        lastRotation = view.display?.rotation ?: 0
        val t = previewTransform(PreviewSize(w, h), l.size, l.sensor, lastRotation * 90)
        view.setTransform(Matrix().apply {
            setScale(t.scaleX, t.scaleY, w / 2f, h / 2f)
            postRotate(t.rotation.toFloat(), w / 2f, h / 2f)
        })
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = transform()

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        val selected = lens ?: return
        if (closed || session == null) return
        if (view.display?.rotation != lastRotation) transform()
        lastFrame = SystemClock.elapsedRealtime()
        if (!ready) {
            ready = true
            onReady(selected.front, selected.canFlip)
        }
        onFrame(this, lastFrame)
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (closed) return
            val remaining = STALL_MS - (SystemClock.elapsedRealtime() - lastFrame)
            if (remaining <= 0) fail() else main.postDelayed(this, remaining)
        }
    }

    private fun sample(size: PreviewSize): Bitmap? {
        if (closed || !view.isAvailable || !ready || !view.isShown ||
            view.context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) return null
        return runCatching {
            val held = snapshot
            when {
                held == null -> view.getBitmap(size.width, size.height)
                held.width == size.width && held.height == size.height -> held.copy(Bitmap.Config.ARGB_8888, false)
                else -> held.scale(size.width, size.height)
            }
        }.getOrNull()
    }

    override fun trackingPixels(): IntArray? {
        val w = RegionTracker.WIDTH
        val h = RegionTracker.HEIGHT
        val bitmap = sample(PreviewSize(w, h)) ?: return null
        return try {
            IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
        } finally {
            bitmap.recycle()
        }
    }

    override fun signature(): VisualSignature? {
        val side = VisualSignature.SIDE
        val pixels = sample(PreviewSize(side, side)) ?: return null
        return try { VisualSignature.sample { x, y -> pixels[x, y] } }
        finally { pixels.recycle() }
    }

    override suspend fun compress(): ImageAttachment? {
        val bitmap = sample(PreviewSize(view.width, view.height).fit(896)) ?: return null
        return try {
            withContext(Dispatchers.Default) {
                val bytes = ByteArrayOutputStream()
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 78, bytes)) return@withContext null
                ensureActive()
                ImageAttachment(base64Data = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP))
            }
        } finally {
            bitmap.recycle()
        }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (!closed) fail()
        return true
    }

    private fun fail() {
        if (closed) return
        close()
        onError()
    }

    fun close() {
        if (closed) return
        closed = true
        setFrozen(false)
        torchEnabled = false
        zoomRatio = 1f
        scope.cancel()
        main.removeCallbacks(watchdog)
        view.surfaceTextureListener = null
        runCatching { session?.close() }
        runCatching { camera?.close() }
        output?.release()
        session = null
        camera = null
        output = null
    }

    companion object {
        private const val STALL_MS = 6_000L
    }
}
