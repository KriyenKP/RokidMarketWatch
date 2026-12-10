package com.rokid.marketwatch.setup

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * Reads QR codes with the glasses camera, headless (no preview: the display is see-through).
 * Frames are decoded at most every [FRAME_INTERVAL_MS]; each decoded text goes to [onText] on the
 * camera thread. Adapted from the Rokid Zapper scanner, simplified to plain callbacks.
 */
class QrScanner(private val context: Context, private val onText: (String) -> Unit) {

    private var thread: HandlerThread? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    @Volatile private var running = false
    @Volatile private var lastDecodeMs = 0L
    private val qr = QRCodeReader()
    private val hints = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    )

    /** Opens the camera (retrying while the system holds it). Call [stop] when done. */
    @SuppressLint("MissingPermission")
    fun start(attempt: Int = 0) {
        if (running && attempt == 0) return
        running = true
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val t = thread ?: HandlerThread("qr-scanner").also { it.start(); thread = it }
        val handler = Handler(t.looper)
        try {
            val id = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull() ?: run { Log.w(TAG, "no camera"); return }
            val size = captureSize(manager, id)
            val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
            r.setOnImageAvailableListener({ onFrame(it) }, handler)
            reader = r
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!running) { camera.close(); return }
                    device = camera
                    startSession(camera, r, handler)
                }
                override fun onDisconnected(camera: CameraDevice) { camera.close() }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    Log.w(TAG, "camera error $error (attempt $attempt)")
                    // The Rokid system service can hold the camera briefly; retry a few times.
                    if (running && attempt < OPEN_ATTEMPTS) handler.postDelayed({ closeCamera(); start(attempt + 1) }, RETRY_MS)
                }
            }, handler)
        } catch (e: Exception) {
            Log.w(TAG, "camera start failed", e)
            if (running && attempt < OPEN_ATTEMPTS) handler.postDelayed({ closeCamera(); start(attempt + 1) }, RETRY_MS)
        }
    }

    fun stop() {
        running = false
        closeCamera()
        thread?.quitSafely()
        thread = null
    }

    private fun closeCamera() {
        runCatching { session?.close() }; session = null
        runCatching { device?.close() }; device = null
        runCatching { reader?.close() }; reader = null
    }

    private fun startSession(camera: CameraDevice, r: ImageReader, handler: Handler) {
        try {
            @Suppress("DEPRECATION")
            camera.createCaptureSession(listOf(r.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (!running) { s.close(); return }
                    session = s
                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(r.surface)
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    }.build()
                    runCatching { s.setRepeatingRequest(req, null, handler) }
                    Log.i(TAG, "scanning")
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { Log.w(TAG, "session config failed") }
            }, handler)
        } catch (e: Exception) {
            Log.w(TAG, "createCaptureSession failed", e)
        }
    }

    private fun onFrame(r: ImageReader) {
        val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return
        try {
            val now = System.currentTimeMillis()
            if (!running || now - lastDecodeMs < FRAME_INTERVAL_MS) return
            lastDecodeMs = now
            val plane = image.planes[0]
            val w = image.width
            val h = image.height
            val stride = plane.rowStride
            val buf = plane.buffer
            // Luma rows can be padded past the width; compact them.
            val luma = ByteArray(w * h)
            if (stride == w) buf.get(luma, 0, minOf(buf.remaining(), luma.size))
            else for (y in 0 until h) {
                buf.position(y * stride)
                buf.get(luma, y * w, minOf(w, buf.remaining()))
            }
            val text = runCatching {
                qr.decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(luma, w, h, 0, 0, w, h, false))), hints).text
            }.getOrNull()
            qr.reset()
            if (text != null) onText(text)
        } catch (e: Exception) {
            Log.d(TAG, "frame skipped: ${e.message}")
        } finally {
            runCatching { image.close() }
        }
    }

    /** Supported YUV size closest to 1280x720: enough detail for a dense QR without slow decodes. */
    private fun captureSize(manager: CameraManager, id: String): Size {
        val sizes = runCatching {
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.YUV_420_888)
        }.getOrNull()
        return sizes?.minByOrNull { kotlin.math.abs(it.width * it.height - 1280 * 720) } ?: Size(1280, 720)
    }

    private companion object {
        const val TAG = "QrScanner"
        const val FRAME_INTERVAL_MS = 250L
        const val OPEN_ATTEMPTS = 5
        const val RETRY_MS = 1_000L
    }
}
