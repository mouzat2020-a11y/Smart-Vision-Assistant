package com.mostafa.smartvision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.Camera
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

// كاميرا الوصف المستمر: نفس كاميرا التطبيق القديمة (android.hardware.Camera) من غير شاشة معاينة.
// بتبعت صورة واحدة كحد أقصى كل ثانية، وبتقف فورًا لما نناديها stop.
class LiveCamera(private val onFrame: (String) -> Unit, private val onError: (String) -> Unit) {
    private var cam: Camera? = null
    private var tex: SurfaceTexture? = null
    private var rotation = 90
    @Volatile private var active = false
    @Volatile private var busy = false
    private var lastSent = 0L
    private val worker = Executors.newSingleThreadExecutor()

    val isOn: Boolean get() = active

    fun start(): Boolean {
        if (active) return true
        try {
            val c = Camera.open()
            val info = Camera.CameraInfo()
            Camera.getCameraInfo(0, info)
            rotation = info.orientation
            val p = c.parameters
            var best: Camera.Size? = null
            for (s in p.supportedPreviewSizes) {
                if (s.width <= 1280 && (best == null || s.width * s.height > best.width * best.height)) best = s
            }
            if (best != null) p.setPreviewSize(best.width, best.height)
            p.previewFormat = ImageFormat.NV21
            if (p.supportedFocusModes?.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO) == true) {
                p.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
            }
            c.parameters = p
            val t = SurfaceTexture(10)
            c.setPreviewTexture(t)
            c.setPreviewCallback { data, camera -> handle(data, camera) }
            c.startPreview()
            cam = c
            tex = t
            active = true
            return true
        } catch (e: Throwable) {
            release()
            return false
        }
    }

    private fun handle(data: ByteArray?, camera: Camera?) {
        if (!active || data == null || camera == null) return
        val now = System.currentTimeMillis()
        if (busy || now - lastSent < 1000) return
        busy = true
        lastSent = now
        val size = try { camera.parameters.previewSize } catch (e: Throwable) { busy = false; return }
        val copy = data.copyOf()
        val w = size.width
        val hh = size.height
        worker.execute {
            try {
                if (active) {
                    val yuv = YuvImage(copy, ImageFormat.NV21, w, hh, null)
                    val o1 = ByteArrayOutputStream()
                    yuv.compressToJpeg(Rect(0, 0, w, hh), 80, o1)
                    val raw = o1.toByteArray()
                    var bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                    if (bmp != null) {
                        if (rotation != 0) {
                            val m = Matrix()
                            m.postRotate(rotation.toFloat())
                            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                        }
                        val big = maxOf(bmp.width, bmp.height)
                        if (big > 1024) {
                            val r = 1024f / big
                            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * r).toInt(), (bmp.height * r).toInt(), true)
                        }
                        val o2 = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 75, o2)
                        val b64 = Base64.encodeToString(o2.toByteArray(), Base64.NO_WRAP)
                        if (active) onFrame(b64)
                    }
                }
            } catch (e: Throwable) {
            } finally {
                busy = false
            }
        }
    }

    fun stop() {
        active = false
        release()
    }

    private fun release() {
        active = false
        try { cam?.setPreviewCallback(null) } catch (e: Throwable) { }
        try { cam?.stopPreview() } catch (e: Throwable) { }
        try { cam?.release() } catch (e: Throwable) { }
        cam = null
        try { tex?.release() } catch (e: Throwable) { }
        tex = null
    }
}
