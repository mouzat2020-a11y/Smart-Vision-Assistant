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
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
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

    // النموذج لسه مش متنزّل على الجهاز
    @Volatile
    var missing = false

    // تحميل النموذج من ملفات الجهاز (بعد ما يتنزّل مرة واحدة). بياخد ثواني، فبيتنادى من خيط خلفي
    fun load() {
        failed = false
        missing = false
        ready = false
        try {
            if (!CurrencyModelStore.isReady(ctx)) {
                missing = true
                return
            }
            val dir = CurrencyModelStore.dir(ctx)
            val labels = File(dir, CurrencyModelStore.LABELS).readLines()
            values.clear()
            for (l in labels) {
                val name = l.trim()
                if (name.isEmpty()) continue
                val digits = name.takeWhile { it.isDigit() }
                values.add(digits.toIntOrNull() ?: 0)
            }
            val e = OrtEnvironment.getEnvironment()
            val bytes = File(dir, CurrencyModelStore.MODEL).readBytes()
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

// تنزيل نموذج التعرف مرة واحدة وحفظه على الجهاز. بعد كده التعرف بيشتغل من غير إنترنت.
// الملفات بتتحمّل من مجلد models في مشروع GitHub (بيتجهّز بـ workflow اسمه Convert currency model).
object CurrencyModelStore {
    private const val BASE = "https://raw.githubusercontent.com/mouzat2020-a11y/Smart-Vision-Assistant/main/models/"
    private const val SHA = "currency_model.sha256"
    const val MODEL = "currency_model.onnx"
    const val LABELS = "currency_labels.txt"

    fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, "currency_model")
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun isReady(ctx: Context): Boolean {
        val d = dir(ctx)
        val m = File(d, MODEL)
        val l = File(d, LABELS)
        return m.exists() && m.length() > 1000000L && l.exists() && l.length() > 0L
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "SmartVision")
        val code = c.responseCode
        if (code != 200) throw java.io.IOException("HTTP " + code)
        return c
    }

    private fun readText(url: String): String {
        val c = open(url)
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    // بيرجع null لو التنزيل نجح، أو رسالة الخطأ. الملف بيتتأكد منه بالبصمة (SHA-256) قبل ما يتحفظ
    fun download(ctx: Context, cancelled: () -> Boolean, onProgress: (Int) -> Unit): String? {
        val d = dir(ctx)
        val part = File(d, MODEL + ".part")
        try {
            val expected = readText(BASE + SHA).trim().lowercase().take(64)
            if (expected.length != 64) return "ملف التحقق على GitHub غير صالح"
            val conn = open(BASE + MODEL)
            val total = conn.contentLengthLong
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var lastPct = -1
            conn.inputStream.use { ins ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) {
                            return "تم إلغاء التنزيل"
                        }
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (actual != expected) {
                part.delete()
                return "الملف المنزّل تالف، حاول مرة أخرى"
            }
            val labels = readText(BASE + LABELS)
            if (labels.trim().isEmpty()) {
                part.delete()
                return "ملف أسماء الفئات فاضي"
            }
            File(d, LABELS).writeText(labels)
            val dest = File(d, MODEL)
            if (!part.renameTo(dest)) {
                part.delete()
                return "تعذر حفظ النموذج على الجهاز"
            }
            return null
        } catch (e: Exception) {
            try { part.delete() } catch (x: Exception) {}
            val m = e.message
            if (m != null && m.contains("HTTP 404")) return "النموذج لسه مش مرفوع على GitHub"
            return "تعذر التنزيل، تأكد من الإنترنت وحاول مرة أخرى"
        }
    }
}
