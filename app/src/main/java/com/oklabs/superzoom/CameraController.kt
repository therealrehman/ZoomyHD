package com.oklabs.superzoom

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlin.math.min

/** Camera2: live preview, hardware zoom, burst capture of full-res JPEGs, multi-zoom sets. */
class CameraController(private val ctx: Context) {
    private val manager = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var chars: CameraCharacteristics? = null
    @Volatile private var sink: ((ByteArray) -> Unit)? = null

    var zoomMin by mutableFloatStateOf(1f); private set
    var zoomMax by mutableFloatStateOf(1f); private set
    var zoom by mutableFloatStateOf(1f); private set
    var info by mutableStateOf("Camera not opened"); private set
    var status by mutableStateOf(""); private set
    var previewSize by mutableStateOf(Size(4, 3)); private set
    var ready by mutableStateOf(false); private set

    private fun maxZoomOf(c: CameraCharacteristics): Float =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper
                ?: c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        else c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f

    private fun pickBackCamera(): String? {
        var best: String? = null
        var bestZoom = 0f
        for (id in manager.cameraIdList) {
            val c = manager.getCameraCharacteristics(id)
            if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
            val z = maxZoomOf(c)
            if (z > bestZoom) { bestZoom = z; best = id }
        }
        return best
    }

    @SuppressLint("MissingPermission")
    fun open(tv: TextureView) {
        if (device != null) return
        val id = pickBackCamera() ?: run { status = "No back camera found"; return }
        val st = tv.surfaceTexture ?: return
        val c = manager.getCameraCharacteristics(id)
        chars = c
        thread = HandlerThread("cam").also { it.start() }
        handler = Handler(thread!!.looper)

        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val jpeg = map.getOutputSizes(ImageFormat.JPEG).maxByOrNull { it.width.toLong() * it.height }!!
        val ratio = jpeg.width.toFloat() / jpeg.height
        val all = map.getOutputSizes(SurfaceTexture::class.java)
        val prev = all.filter { abs(it.width.toFloat() / it.height - ratio) < 0.02f && it.width <= 1920 }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: all.filter { it.width <= 1920 }.maxByOrNull { it.width.toLong() * it.height }!!
        previewSize = prev
        reader = ImageReader.newInstance(jpeg.width, jpeg.height, ImageFormat.JPEG, 8)
        reader!!.setOnImageAvailableListener({ r ->
            val img = try { r.acquireNextImage() } catch (e: Exception) { null }
            if (img != null) {
                try {
                    val buf = img.planes[0].buffer
                    val b = ByteArray(buf.remaining())
                    buf.get(b)
                    sink?.invoke(b)
                } finally { img.close() }
            }
        }, handler)

        zoomMin = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.lower ?: 1f else 1f
        zoomMax = maxZoomOf(c)
        zoom = zoom.coerceIn(zoomMin, zoomMax)
        val physical = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) c.physicalCameraIds.joinToString() else ""
        info = "cam $id | JPEG ${jpeg.width}x${jpeg.height} | zoom ${"%.1f".format(zoomMin)}-${"%.1f".format(zoomMax)}x" +
            (if (physical.isNotEmpty()) " | physical lenses: $physical" else " | single lens")

        st.setDefaultBufferSize(prev.width, prev.height)
        previewSurface = Surface(st)
        manager.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) { device = d; startSession(d) }
            override fun onDisconnected(d: CameraDevice) { d.close(); device = null; ready = false }
            override fun onError(d: CameraDevice, e: Int) { d.close(); device = null; ready = false; status = "Camera error $e" }
        }, handler)
    }

    @Suppress("DEPRECATION")
    private fun startSession(d: CameraDevice) {
        val surfaces = listOf(previewSurface!!, reader!!.surface)
        d.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) { session = s; ready = true; updatePreview() }
            override fun onConfigureFailed(s: CameraCaptureSession) { status = "Session config failed" }
        }, handler)
    }

    private fun applyZoom(b: CaptureRequest.Builder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        } else {
            val r = chars!!.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)!!
            val w = (r.width() / zoom).toInt()
            val h = (r.height() / zoom).toInt()
            val x = r.centerX() - w / 2
            val y = r.centerY() - h / 2
            b.set(CaptureRequest.SCALER_CROP_REGION, Rect(x, y, x + w, y + h))
        }
    }

    private fun updatePreview() {
        val s = session ?: return
        val d = device ?: return
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(previewSurface!!)
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            applyZoom(b)
            s.setRepeatingRequest(b.build(), null, handler)
        } catch (e: Exception) { status = "Preview: ${e.message}" }
    }

    fun zoomTo(z: Float) { zoom = z.coerceIn(zoomMin, zoomMax); updatePreview() }

    private fun stillRequest(d: CameraDevice): CaptureRequest {
        val sensor = chars!!.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val b = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        b.addTarget(reader!!.surface)
        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        b.set(CaptureRequest.JPEG_ORIENTATION, sensor)
        b.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
        applyZoom(b)
        return b.build()
    }

    /** Captures n JPEGs at the current zoom. onDone is called on the camera thread. */
    fun captureBurst(n: Int, onDone: (List<ByteArray>) -> Unit) {
        val s = session ?: run { status = "Camera not ready"; return }
        val d = device ?: return
        val got = ArrayList<ByteArray>()
        var finished = false
        val h = handler ?: return
        val timeout = Runnable {
            if (!finished) { finished = true; sink = null; status = "Burst timeout, got ${got.size}"; onDone(got) }
        }
        sink = { b ->
            got.add(b)
            if (got.size >= n && !finished) { finished = true; sink = null; h.removeCallbacks(timeout); onDone(got) }
        }
        h.postDelayed(timeout, 25000)
        try {
            val reqs = ArrayList<CaptureRequest>()
            for (i in 0 until n) reqs.add(stillRequest(d))
            s.captureBurst(reqs, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    status = "Capture failed (reason ${failure.reason})"
                }
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {}
            }, handler)
        } catch (e: Exception) {
            finished = true; sink = null; status = "Burst error: ${e.message}"; onDone(got)
        }
    }

    /** One JPEG at each zoom level (camera held still). */
    fun captureZoomSet(zooms: List<Float>, onEach: (Float, ByteArray) -> Unit, onDone: () -> Unit) {
        val h = handler ?: return
        val original = zoom
        fun step(i: Int) {
            if (i >= zooms.size) { zoomTo(original); onDone(); return }
            zoomTo(zooms[i])
            h.postDelayed({
                captureBurst(1) { list ->
                    if (list.isNotEmpty()) onEach(zooms[i], list[0])
                    step(i + 1)
                }
            }, 700)
        }
        step(0)
    }

    /** Burst at the current zoom, then one shot at each zoom*ratio (camera held still). */
    fun captureHybridMulti(n: Int, ratios: List<Float>, onDone: (List<ByteArray>, List<Pair<ByteArray, Float>>) -> Unit) {
        val h = handler ?: return
        val z0 = zoom
        val hzs = ArrayList<Pair<ByteArray, Float>>()
        fun step(i: Int, base: List<ByteArray>) {
            if (i >= ratios.size) { zoomTo(z0); onDone(base, hzs); return }
            val zh = min(z0 * ratios[i], zoomMax)
            val dup = hzs.isNotEmpty() && abs(hzs[hzs.size - 1].second - zh / z0) < 0.05f
            if (zh < z0 * 1.2f || dup) { step(i + 1, base); return }
            zoomTo(zh)
            h.postDelayed({
                captureBurst(1) { l ->
                    if (l.isNotEmpty()) hzs.add(Pair(l[0], zh / z0))
                    step(i + 1, base)
                }
            }, 800)
        }
        captureBurst(n) { base -> if (base.isEmpty()) onDone(base, hzs) else step(0, base) }
    }

    fun close() {
        try { session?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { previewSurface?.release() } catch (_: Exception) {}
        thread?.quitSafely()
        session = null; device = null; reader = null; previewSurface = null; thread = null; handler = null
        ready = false
    }
}
