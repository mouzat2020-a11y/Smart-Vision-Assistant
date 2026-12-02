package com.mostafa.smartvision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.YuvImage
import java.io.ByteArrayOutputStream
import java.nio.FloatBuffer

// نتيجة التعرف على صورة واحدة: قيمة الفئة بالجنيه (5 أو 10 ...) ودرجة الثقة من 0 إلى 1
class CurrencyHit(val value: Int, val conf: Float)

// محرك التعرف على الورق المصري بدون إنترنت.
// النموذج: YOLO مدرَّب على 12 فئة (5 و10 و20 و50 و100 و200 جنيه، وش وضهر)، متحوّل لصيغة ONNX.
// الأرقام المؤكدة من ملف currency_model_info.txt:
//   المدخل images: [1, 3, 640, 640] أرقام عشرية
//   المخرج output0: [1, 16, 8400] = 4 قيم للمربع + 12 درجة للفئات، لكل مرشّح من 8400
class CurrencyDetector(private val ctx: Context) {
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var inputName = "images"

    // قيمة كل فئة بترتيب النموذج (5_F ثم 5_B ثم 10_F ...)
    private val values = ArrayList<Int>()

    @Volatile
    var ready = false

    @Volatile
    var failed = false

    // تحميل النموذج من داخل التطبيق (بياخد ثواني، فبيتنادى من خيط خلفي)
    fun load() {
        try {
            val labels = ctx.assets.open("currency_labels.txt").bufferedReader().readLines()
            values.clear()
            for (l in labels) {
                val name = l.trim()
                if (name.isEmpty()) continue
                val digits = name.takeWhile { it.isDigit() }
                values.add(digits.toIntOrNull() ?: 0)
            }
            val e = OrtEnvironment.getEnvironment()
            val bytes = ctx.assets.open("currency_model.onnx").use { it.readBytes() }
            val opts = OrtSession.SessionOptions()
            opts.setIntraOpNumThreads(4)
            val s = e.createSession(bytes, opts)
            env = e
            session = s
            inputName = s.inputNames.iterator().next()
            ready = true
        } catch (t: Throwable) {
            failed = true
            ready = false
        }
    }

    fun close() {
        ready = false
        try { session?.close() } catch (t: Throwable) {}
        session = null
    }

    // يحوّل إطار معاينة الكاميرا (NV21) لصورة
    fun nv21ToBitmap(nv21: ByteArray, w: Int, h: Int): Bitmap? {
        return try {
            val yuv = YuvImage(nv21, ImageFormat.NV21, w, h, null)
            val os = ByteArrayOutputStream()
            yuv.compressToJpeg(Rect(0, 0, w, h), 75, os)
            val bytes = os.toByteArray()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (t: Throwable) {
            null
        }
    }

    // تعرّف على صورة ملتقطة بالكاميرا. بنجرّب 4 اتجاهات لحد ما نلاقي ورقة واضحة
    fun detectStill(jpeg: ByteArray): CurrencyHit? {
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        var sample = 1
        while (Math.max(bounds.outWidth, bounds.outHeight) / sample > 1400) sample *= 2
        val o = BitmapFactory.Options()
        o.inSampleSize = sample
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o) ?: return null
        var best: CurrencyHit? = null
        try {
            // نجرّب الورقة بحجمها الكامل، وبعدين مصغّرة للنص (لأن النموذج اتدرّب على ورق صغير نسبيًا في الصورة)
            for (zoom in floatArrayOf(1f, 0.5f)) {
                for (rot in intArrayOf(0, 90, 180, 270)) {
                    val h = detect(bmp, rot, zoom)
                    if (h != null && (best == null || h.conf > best.conf)) best = h
                    if (best != null && best.conf >= STILL_OK) break
                }
                if (best != null && best.conf >= STILL_OK) break
            }
        } finally {
            bmp.recycle()
        }
        return best
    }

    // يشغّل النموذج على صورة بعد تدويرها بزاوية معيّنة، ويرجع أفضل فئة أو null
    fun detect(src: Bitmap, rotation: Int, zoom: Float = 1f): CurrencyHit? {
        val s = session ?: return null
        val e = env ?: return null
        val input = prepare(src, rotation, zoom)
        var tensor: OnnxTensor? = null
        var result: OrtSession.Result? = null
        try {
            val t = OnnxTensor.createTensor(e, FloatBuffer.wrap(input), longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong()))
            tensor = t
            val r = s.run(mapOf(inputName to t))
            result = r
            val out = r.get(0) as OnnxTensor
            val shape = out.info.shape
            val fb = out.floatBuffer
            val data = FloatArray(fb.remaining())
            fb.get(data)
            return decode(data, shape)
        } catch (t: Throwable) {
            return null
        } finally {
            try { result?.close() } catch (t: Throwable) {}
            try { tensor?.close() } catch (t: Throwable) {}
        }
    }

    // تجهيز الصورة للنموذج: تدوير، ثم تصغير لـ 640×640 مع حواف رمادية (زي ما اتدرّب). zoom أقل من 1 بيصغّر الصورة جوه الإطار
    private fun prepare(src: Bitmap, rotation: Int, zoom: Float): FloatArray {
        var bmp = src
        var rotated = false
        if (rotation % 360 != 0) {
            val m = Matrix()
            m.postRotate(rotation.toFloat())
            bmp = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
            rotated = true
        }
        val scale = Math.min(SIZE.toFloat() / bmp.width, SIZE.toFloat() / bmp.height) * zoom
        val nw = Math.max(1, Math.round(bmp.width * scale))
        val nh = Math.max(1, Math.round(bmp.height * scale))
        val padX = (SIZE - nw) / 2
        val padY = (SIZE - nh) / 2
        val canvasBmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(canvasBmp)
        c.drawColor(Color.rgb(114, 114, 114))
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(bmp, null, Rect(padX, padY, padX + nw, padY + nh), p)
        val px = IntArray(SIZE * SIZE)
        canvasBmp.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
        val plane = SIZE * SIZE
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val v = px[i]
            out[i] = ((v shr 16) and 0xFF) / 255f
            out[plane + i] = ((v shr 8) and 0xFF) / 255f
            out[2 * plane + i] = (v and 0xFF) / 255f
        }
        canvasBmp.recycle()
        if (rotated) bmp.recycle()
        return out
    }

    // قراءة مخرجات النموذج: بنختار أعلى درجة فئة بين كل المرشّحين
    private fun decode(data: FloatArray, shape: LongArray): CurrencyHit? {
        if (shape.size != 3) return null
        val d1 = shape[1].toInt()
        val d2 = shape[2].toInt()
        // الشكل المؤكد [1, 16, 8400]. ولو اتعكس نتعامل معاه برضه
        val channelsFirst = d1 < d2
        val channels = if (channelsFirst) d1 else d2
        val n = if (channelsFirst) d2 else d1
        val nc = channels - 4
        if (nc <= 0 || data.size < channels * n) return null
        var bestScore = -1.0e9f
        var bestCls = -1
        for (i in 0 until n) {
            for (c in 0 until nc) {
                val idx = if (channelsFirst) (4 + c) * n + i else i * channels + (4 + c)
                val sc = data[idx]
                if (sc > bestScore) {
                    bestScore = sc
                    bestCls = c
                }
            }
        }
        if (bestCls < 0 || bestCls >= values.size) return null
        var conf = bestScore
        if (conf < 0f || conf > 1f) {
            // لو الدرجات لسه خام (من غير sigmoid) نحوّلها لنسبة من 0 إلى 1
            conf = (1.0 / (1.0 + Math.exp(-conf.toDouble()))).toFloat()
        }
        val v = values[bestCls]
        if (v <= 0) return null
        return CurrencyHit(v, conf)
    }

    companion object {
        const val SIZE = 640
        const val STILL_OK = 0.5f
    }
}
