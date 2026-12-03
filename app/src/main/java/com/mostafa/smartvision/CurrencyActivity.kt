package com.mostafa.smartvision

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.Camera
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

// ================== إعدادات شاشة العملات (محفوظة على الجهاز) ==================
object CurrencyPrefs {
    private fun p(ctx: Context): android.content.SharedPreferences {
        return ctx.applicationContext.getSharedPreferences("currency_settings", Context.MODE_PRIVATE)
    }

    // فتح الكاميرا تلقائيًا عند دخول الشاشة (الافتراضي: نعم)
    fun autoOpen(ctx: Context): Boolean { return p(ctx).getBoolean("auto_open", true) }
    fun setAutoOpen(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("auto_open", v).apply() }

    // الفلاش: 0 مطفأ، 1 مضيء دائمًا، 2 تلقائي حسب الإضاءة
    fun flash(ctx: Context): Int { return p(ctx).getInt("flash", 0) }
    fun setFlash(ctx: Context, v: Int) { p(ctx).edit().putInt("flash", v).apply() }

    // الكاميرا الأمامية بدل الخلفية (الافتراضي: الخلفية)
    fun front(ctx: Context): Boolean { return p(ctx).getBoolean("front", false) }
    fun setFront(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("front", v).apply() }

    // التعرف التلقائي المستمر من غير إنترنت (الافتراضي: شغال)
    fun continuous(ctx: Context): Boolean { return p(ctx).getBoolean("continuous", true) }
    fun setContinuous(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("continuous", v).apply() }
}

// ================== العداد التراكمي ==================
// محفوظ في الذاكرة فقط: لو خرجت من الشاشة ورجعت يفضل المجموع، ويتصفّر لما التطبيق يتقفل أو لما تصفّره بنفسك
object CurrencyTally {
    val items = ArrayList<Int>()

    fun add(v: Int) { items.add(v) }

    fun undo(): Int {
        if (items.isEmpty()) return -1
        return items.removeAt(items.size - 1)
    }

    fun reset() { items.clear() }

    fun total(): Int {
        var t = 0
        for (v in items) t += v
        return t
    }
}

// ================== الأرقام بالكلمات العربية (عشان النطق يكون واضح مع أي محرك صوت) ==================
object ArabicWords {
    private val ones = arrayOf("", "واحد", "اثنان", "ثلاثة", "أربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة")
    private val teens = arrayOf("عشرة", "أحد عشر", "اثنا عشر", "ثلاثة عشر", "أربعة عشر", "خمسة عشر", "ستة عشر", "سبعة عشر", "ثمانية عشر", "تسعة عشر")
    private val tens = arrayOf("", "", "عشرون", "ثلاثون", "أربعون", "خمسون", "ستون", "سبعون", "ثمانون", "تسعون")
    private val hundreds = arrayOf("", "مائة", "مائتان", "ثلاثمائة", "أربعمائة", "خمسمائة", "ستمائة", "سبعمائة", "ثمانمائة", "تسعمائة")

    // من 1 إلى 999
    private fun below1000(n: Int): String {
        val parts = ArrayList<String>()
        val h = n / 100
        val r = n % 100
        if (h > 0) parts.add(hundreds[h])
        if (r > 0) {
            if (r < 10) {
                parts.add(ones[r])
            } else if (r < 20) {
                parts.add(teens[r - 10])
            } else {
                val t = r / 10
                val o = r % 10
                if (o > 0) parts.add(ones[o] + " و" + tens[t]) else parts.add(tens[t])
            }
        }
        return parts.joinToString(" و")
    }

    // من 0 إلى 999999، وما فوق ذلك يرجع بالأرقام
    fun of(n: Int): String {
        if (n == 0) return "صفر"
        if (n < 0 || n >= 1000000) return n.toString()
        val th = n / 1000
        val rest = n % 1000
        val parts = ArrayList<String>()
        if (th > 0) {
            val w: String
            if (th == 1) {
                w = "ألف"
            } else if (th == 2) {
                w = "ألفان"
            } else if (th <= 10) {
                w = below1000(th) + " آلاف"
            } else {
                w = below1000(th) + " ألف"
            }
            parts.add(w)
        }
        if (rest > 0) parts.add(below1000(rest))
        return parts.joinToString(" و")
    }

    // المبلغ مع كلمة جنيه
    fun amount(n: Int): String {
        if (n == 0) return "صفر جنيه"
        if (n == 1) return "جنيه واحد"
        if (n == 2) return "جنيهان"
        val w = of(n)
        return if (n <= 10) w + " جنيهات" else w + " جنيه"
    }
}

// ================== شاشة التعرف على العملات ==================
// كاميرا داخلية + تعرّف على الورقة + عداد تراكمي بنطق صوتي.
// التعرف بيتم أولًا بنموذج جوه التطبيق (من غير إنترنت): مستمر من الكاميرا، أو بزر "تعرّف على الورقة".
// لو النموذج مش متأكد (زي الجنيه المعدني) زر "تعرّف على الورقة" بيسأل الذكاء الاصطناعي (يحتاج إنترنت).
class CurrencyActivity : Activity(), SurfaceHolder.Callback {
    private val ownerTag = "currency" + System.identityHashCode(this)
    private var token = 0

    private var camera: Camera? = null
    private var surfaceHolder: SurfaceHolder? = null
    private var surfaceReady = false
    private var permOk = false
    private var previewing = false
    private var announcedReady = false
    private var cameraWanted = false
    private var busy = false
    private var hasFlash = false
    private var flashMode = 0
    private var camId = -1
    private val reqPerm = 51

    // التعرف التلقائي المستمر من غير إنترنت
    private val detector = CurrencyDetector(this)
    private val executor = Executors.newSingleThreadExecutor()
    private var continuous = true
    // توفير البطارية: آخر نشاط، وآخر مرة شفنا فيها ورقة، وعدد مرات الإيقاف التلقائي
    private var lastActivityAt = System.currentTimeMillis()
    private var lastSeenAt = 0L
    private var idleCheckScheduled = false
    private var autoStops = 0
    private lateinit var diagView: TextView
    @Volatile
    private var downloading = false
    @Volatile
    private var cancelDownload = false
    private var frameRequested = false
    private var frameW = 0
    private var frameH = 0
    private var frameRotation = 0
    // الحالات الثلاثة دي بتتعدّل من الخيط الخلفي بس
    private var rotationLock = -1
    private var cycleIndex = 0
    private var zoomLock = 1f
    private var missCount = 0
    // أرقام التشخيص (بتتكتب من الخيط الخلفي وبتتقري من زر حالة التعرف)
    @Volatile
    private var diagFrames = 0
    @Volatile
    private var diagTotalMs = 0L
    @Volatile
    private var diagLastValue = 0
    @Volatile
    private var diagLastConf = 0f
    @Volatile
    private var diagBestValue = 0
    @Volatile
    private var diagBestConf = 0f
    // تأكيد الورقة: لازم تتكرر في كذا إطار، وبعد ما تتعدّ لازم تشيلها من قدّام الكاميرا قبل الورقة اللي بعدها
    private val recent = ArrayList<Int>()
    private var waitingClear = false
    private var clearCount = 0
    private val oneShot = Camera.PreviewCallback { data, _ -> onOneShot(data) }

    // الإضاءة (للفلاش التلقائي)
    private var sensorManager: SensorManager? = null
    private var lightSensor: Sensor? = null
    private var lightRegistered = false
    private var lastLux = -1f
    private var torchOn = false

    private lateinit var content: LinearLayout
    private lateinit var surface: SurfaceView
    private lateinit var status: TextView
    private lateinit var totalText: TextView
    private lateinit var camBtn: Button
    private lateinit var autoBtn: Button
    private lateinit var flashBtn: Button
    private lateinit var lensBtn: Button
    private lateinit var contBtn: Button
    private lateinit var dlBtn: Button

    private val lightListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            onLight(e.values[0])
        }

        override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Speaker.init(this)
        flashMode = CurrencyPrefs.flash(this)
        continuous = CurrencyPrefs.continuous(this)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        lightSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)

        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()

        val scroll = ScrollView(this)
        scroll.layoutDirection = View.LAYOUT_DIRECTION_RTL
        content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.layoutDirection = View.LAYOUT_DIRECTION_RTL
        content.setPadding(pad, pad, pad, pad)
        scroll.addView(content)

        val title = TextView(this)
        title.text = "التعرف على العملات والعداد"
        title.textSize = 22f
        title.gravity = android.view.Gravity.CENTER
        title.setPadding(pad, pad, pad, pad)
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true)
        content.addView(title, LinearLayout.LayoutParams(-1, -2))

        status = TextView(this)
        status.textSize = 17f
        status.setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
        content.addView(status, LinearLayout.LayoutParams(-1, -2))

        totalText = TextView(this)
        totalText.textSize = 20f
        totalText.setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
        content.addView(totalText, LinearLayout.LayoutParams(-1, -2))

        // زر تنزيل النموذج (بيظهر بس لو النموذج مش متنزّل)
        dlBtn = addButton("", 17f) { startDownload() }
        dlBtn.visibility = View.GONE

        surface = SurfaceView(this)
        surface.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        content.addView(surface, LinearLayout.LayoutParams(-1, (260 * density).toInt()))

        addButton("تعرّف على الورقة", 20f) { scan() }
        addButton("قول المجموع", 18f) { speakTotal() }
        addButton("حذف آخر ورقة", 16f) { undoLast() }
        addButton("تصفير العداد", 16f) { askReset() }
        addButton("حالة التعرف", 16f) { speakDiag() }
        diagView = TextView(this)
        diagView.textSize = 15f
        diagView.setTextIsSelectable(true)
        diagView.visibility = View.GONE
        diagView.setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
        content.addView(diagView, LinearLayout.LayoutParams(-1, -2))

        val sec = TextView(this)
        sec.text = "إعدادات الكاميرا"
        sec.textSize = 20f
        sec.gravity = android.view.Gravity.CENTER
        sec.setPadding(pad, pad * 2, pad, pad)
        if (Build.VERSION.SDK_INT >= 28) sec.setAccessibilityHeading(true)
        content.addView(sec, LinearLayout.LayoutParams(-1, -2))

        camBtn = addButton("تشغيل الكاميرا", 16f) { toggleCamera() }
        autoBtn = addButton("", 16f) { toggleAutoOpen() }
        flashBtn = addButton("", 16f) { cycleFlash() }
        lensBtn = addButton("", 16f) { toggleLens() }
        contBtn = addButton("", 16f) { toggleContinuous() }
        addButton("تحديث نموذج التعرف (إعادة تنزيل)", 16f) { startDownload() }
        addButton("رجوع", 16f) { finish() }

        setContentView(scroll)
        surface.holder.addCallback(this)

        updateAutoButton()
        updateFlashButton()
        updateLensButton()
        updateContButton()
        updateCamButton()
        refreshTotal()

        cameraWanted = CurrencyPrefs.autoOpen(this)

        // تحميل نموذج التعرف (بياخد ثواني في الخلفية)
        executor.execute {
            detector.load()
            runOnUiThread { onModelLoaded() }
        }
        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            if (cameraWanted) {
                status.text = "التطبيق يطلب إذن استخدام الكاميرا. اضغط سماح"
                requestPermissions(arrayOf(Manifest.permission.CAMERA), reqPerm)
            } else {
                status.text = "الكاميرا مغلقة. اضغط تشغيل الكاميرا عندما تكون جاهزًا"
            }
        } else {
            permOk = true
            if (!cameraWanted) status.text = "الكاميرا مغلقة. اضغط تشغيل الكاميرا عندما تكون جاهزًا"
            else status.text = "جاري تشغيل الكاميرا"
        }
    }

    private fun addButton(text: String, size: Float, action: () -> Unit): Button {
        val b = Button(this)
        b.textSize = size
        b.isAllCaps = false
        b.text = text
        b.setOnClickListener { action() }
        content.addView(b, LinearLayout.LayoutParams(-1, -2))
        return b
    }

    // ---------------- الصلاحية ودورة الحياة ----------------
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqPerm) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                permOk = true
                if (cameraWanted && surfaceReady) openCamera()
            } else {
                cameraWanted = false
                updateCamButton()
                say("لم يتم السماح باستخدام الكاميرا")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (cameraWanted && permOk && surfaceReady) openCamera()
    }

    override fun onPause() {
        releaseCamera()
        super.onPause()
    }

    override fun onDestroy() {
        token++
        cancelDownload = true
        Http.cancelOwner(ownerTag)
        // نقفل النموذج من نفس الخيط الخلفي عشان ما يتقفلش وهو شغال
        try {
            executor.execute { detector.close() }
            executor.shutdown()
        } catch (e: Exception) {
        }
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceHolder = holder
        surfaceReady = true
        if (cameraWanted && permOk) openCamera()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (camera != null) startPreview(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        releaseCamera()
    }

    // ---------------- رسائل ----------------
    // نكتب الرسالة على الشاشة وننطقها بصوت التطبيق
    private fun say(msg: String) {
        touch()
        status.text = msg
        Speaker.speak(msg)
    }

    // تسجيل إن في نشاط (عشان الإيقاف التلقائي للكاميرا ما يحصلش والمستخدم شغال)
    private fun touch() {
        lastActivityAt = System.currentTimeMillis()
    }

    private fun refreshTotal() {
        val n = CurrencyTally.items.size
        if (n == 0) {
            totalText.text = "المجموع الحالي: صفر"
        } else {
            totalText.text = "المجموع الحالي: " + CurrencyTally.total() + " جنيه (" + n + " عملة)"
        }
    }

    private fun nameOf(v: Int): String {
        return when (v) {
            1 -> "جنيه معدني"
            5 -> "خمسة جنيه"
            10 -> "عشرة جنيه"
            20 -> "عشرين جنيه"
            50 -> "خمسين جنيه"
            100 -> "مائة جنيه"
            200 -> "مائتين جنيه"
            else -> v.toString() + " جنيه"
        }
    }

    // ---------------- الأزرار: العداد ----------------
    private fun speakTotal() {
        if (CurrencyTally.items.isEmpty()) {
            say("العداد صفر")
        } else {
            say("المجموع " + ArabicWords.amount(CurrencyTally.total()))
        }
    }

    private fun undoLast() {
        val v = CurrencyTally.undo()
        refreshTotal()
        if (v < 0) {
            say("العداد فاضي، مفيش حاجة تتحذف")
        } else {
            say("تم حذف " + nameOf(v) + ". المجموع " + ArabicWords.amount(CurrencyTally.total()))
        }
    }

    private fun askReset() {
        if (CurrencyTally.items.isEmpty()) {
            say("العداد صفر أصلًا")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("تصفير العداد")
            .setMessage("المجموع الحالي " + ArabicWords.amount(CurrencyTally.total()) + ". هل تريد تصفير العداد؟")
            .setPositiveButton("نعم، صفّر العداد") { _, _ ->
                CurrencyTally.reset()
                refreshTotal()
                say("تم تصفير العداد")
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    // ---------------- الأزرار: الإعدادات ----------------
    private fun updateCamButton() {
        camBtn.text = if (cameraWanted) "إيقاف الكاميرا" else "تشغيل الكاميرا"
    }

    private fun updateAutoButton() {
        val on = CurrencyPrefs.autoOpen(this)
        autoBtn.text = if (on) "فتح الكاميرا عند دخول الشاشة: تلقائي. اضغط للتغيير إلى يدوي"
        else "فتح الكاميرا عند دخول الشاشة: يدوي. اضغط للتغيير إلى تلقائي"
    }

    private fun updateFlashButton() {
        val label = when (flashMode) {
            1 -> "الفلاش: مضيء دائمًا"
            2 -> "الفلاش: تلقائي حسب الإضاءة"
            else -> "الفلاش: مطفأ"
        }
        flashBtn.text = label + ". اضغط للتغيير"
    }

    private fun updateLensButton() {
        val front = CurrencyPrefs.front(this)
        lensBtn.text = if (front) "الكاميرا: أمامية. اضغط للتبديل إلى الخلفية"
        else "الكاميرا: خلفية. اضغط للتبديل إلى الأمامية"
    }

    private fun toggleAutoOpen() {
        val on = !CurrencyPrefs.autoOpen(this)
        CurrencyPrefs.setAutoOpen(this, on)
        updateAutoButton()
        autoBtn.announceForAccessibility(if (on) "الكاميرا ستفتح تلقائيًا عند دخول الشاشة" else "الكاميرا ستفتح يدويًا عند الطلب")
    }

    private fun toggleCamera() {
        if (cameraWanted) {
            cameraWanted = false
            releaseCamera()
            updateCamButton()
            say("تم إيقاف الكاميرا")
            return
        }
        cameraWanted = true
        updateCamButton()
        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), reqPerm)
            return
        }
        permOk = true
        status.text = "جاري تشغيل الكاميرا"
        if (surfaceReady) openCamera()
    }

    private fun cycleFlash() {
        flashMode = (flashMode + 1) % 3
        CurrencyPrefs.setFlash(this, flashMode)
        updateFlashButton()
        var label = when (flashMode) {
            1 -> "الفلاش: مضيء دائمًا"
            2 -> "الفلاش: تلقائي حسب الإضاءة"
            else -> "الفلاش: مطفأ"
        }
        if (camera != null && !hasFlash) label = label + ". لكن الكاميرا الحالية بدون فلاش"
        flashBtn.announceForAccessibility(label)
        applyFlash()
        updateLightListener()
    }

    private fun toggleLens() {
        val wantFront = !CurrencyPrefs.front(this)
        if (wantFront && findCam(true) < 0) {
            say("لا توجد كاميرا أمامية في هذا الجهاز")
            return
        }
        CurrencyPrefs.setFront(this, wantFront)
        updateLensButton()
        lensBtn.announceForAccessibility(if (wantFront) "الكاميرا الأمامية" else "الكاميرا الخلفية")
        if (camera != null) {
            releaseCamera()
            if (cameraWanted && permOk && surfaceReady) openCamera()
        }
    }

    // ---------------- الكاميرا ----------------
    private fun findCam(front: Boolean): Int {
        val n = Camera.getNumberOfCameras()
        val want = if (front) Camera.CameraInfo.CAMERA_FACING_FRONT else Camera.CameraInfo.CAMERA_FACING_BACK
        for (i in 0 until n) {
            val info = Camera.CameraInfo()
            Camera.getCameraInfo(i, info)
            if (info.facing == want) return i
        }
        return -1
    }

    private fun openCamera() {
        if (camera != null) return
        try {
            val front = CurrencyPrefs.front(this)
            var id = findCam(front)
            if (id < 0 && front) {
                // مفيش أمامية: نرجع للخلفية
                CurrencyPrefs.setFront(this, false)
                updateLensButton()
                id = findCam(false)
            }
            if (id < 0 && Camera.getNumberOfCameras() > 0) id = 0
            camId = id
            if (camId < 0) {
                cameraWanted = false
                updateCamButton()
                say("لا توجد كاميرا في هذا الجهاز")
                return
            }
            camera = Camera.open(camId)
            startPreview(surface.width, surface.height)
        } catch (e: Exception) {
            releaseCamera()
            cameraWanted = false
            updateCamButton()
            say("تعذر فتح الكاميرا")
        }
    }

    private fun releaseCamera() {
        unregisterLight()
        try { camera?.stopPreview() } catch (e: Exception) {}
        try { camera?.release() } catch (e: Exception) {}
        camera = null
        previewing = false
        announcedReady = false
        torchOn = false
        frameRequested = false
    }

    private fun bestSize(list: List<Camera.Size>, vw: Int, vh: Int, maxW: Int): Camera.Size {
        var target = 4.0 / 3.0
        if (vw > 0 && vh > 0) target = maxOf(vw, vh).toDouble() / minOf(vw, vh).toDouble()
        var best: Camera.Size? = null
        var bestDiff = 1000.0
        for (s in list) {
            if (s.width > maxW) continue
            val d = Math.abs(s.width.toDouble() / s.height.toDouble() - target)
            val b = best
            if (b == null || d < bestDiff - 0.01 || (Math.abs(d - bestDiff) <= 0.01 && s.width * s.height > b.width * b.height)) {
                best = s
                bestDiff = d
            }
        }
        return best ?: list[0]
    }

    private fun bestPicture(list: List<Camera.Size>, ps: Camera.Size): Camera.Size {
        val ratio = ps.width.toDouble() / ps.height.toDouble()
        var best: Camera.Size? = null
        for (s in list) {
            val d = Math.abs(s.width.toDouble() / s.height.toDouble() - ratio)
            // صورة التعرف مش محتاجة دقة عالية جدًا، فنكتفي بحد أقصى حوالي 8 ميجابكسل
            if (d > 0.02 || s.width * s.height > 8000000) continue
            val b = best
            if (b == null || s.width * s.height > b.width * b.height) best = s
        }
        return best ?: ps
    }

    private fun screenDegrees(): Int {
        val rot = windowManager.defaultDisplay.rotation
        if (rot == Surface.ROTATION_90) return 90
        if (rot == Surface.ROTATION_180) return 180
        if (rot == Surface.ROTATION_270) return 270
        return 0
    }

    // اتجاه المعاينة على الشاشة (يختلف بين الخلفية والأمامية)
    private fun displayRotation(): Int {
        val info = Camera.CameraInfo()
        Camera.getCameraInfo(camId, info)
        val degrees = screenDegrees()
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            val r = (info.orientation + degrees) % 360
            return (360 - r) % 360
        }
        return (info.orientation - degrees + 360) % 360
    }

    // اتجاه الصورة الملتقطة
    private fun pictureRotation(): Int {
        val info = Camera.CameraInfo()
        Camera.getCameraInfo(camId, info)
        return (info.orientation - screenDegrees() + 360) % 360
    }

    private fun startPreview(vw: Int, vh: Int) {
        val cam = camera ?: return
        val holder = surfaceHolder ?: return
        try {
            if (previewing) {
                cam.stopPreview()
                previewing = false
            }
            val params = cam.parameters
            val ps = bestSize(params.supportedPreviewSizes, vw, vh, 1280)
            params.setPreviewSize(ps.width, ps.height)
            params.previewFormat = ImageFormat.NV21
            frameW = ps.width
            frameH = ps.height
            frameRotation = pictureRotation()
            val pic = bestPicture(params.supportedPictureSizes, ps)
            params.setPictureSize(pic.width, pic.height)
            params.jpegQuality = 90
            val fm = params.supportedFocusModes
            if (fm != null && fm.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            }
            cam.setDisplayOrientation(displayRotation())
            params.setRotation(pictureRotation())
            cam.parameters = params
            val flashes = cam.parameters.supportedFlashModes
            hasFlash = flashes != null && flashes.contains(Camera.Parameters.FLASH_MODE_TORCH)
            cam.setPreviewDisplay(holder)
            cam.startPreview()
            previewing = true
            applyFlash()
            updateLightListener()
            if (!announcedReady) {
                announcedReady = true
                val lens = if (CurrencyPrefs.front(this)) "الكاميرا الأمامية جاهزة" else "الكاميرا الخلفية جاهزة"
                if (continuous && detector.ready) {
                    say(lens + ". وجّه الكاميرا للورقة وهتتعرف عليها تلقائيًا")
                } else {
                    say(lens + ". ضع الورقة أمام الكاميرا ثم اضغط تعرّف على الورقة")
                }
            }
            lastSeenAt = System.currentTimeMillis()
            touch()
            scheduleIdleCheck()
            requestFrame()
        } catch (e: Exception) {
            releaseCamera()
            cameraWanted = false
            updateCamButton()
            say("تعذر تشغيل المعاينة")
        }
    }

    // ---------------- الفلاش ----------------
    private fun setFlashParam(want: String) {
        val cam = camera ?: return
        try {
            val p = cam.parameters
            val modes = p.supportedFlashModes
            if (modes == null || !modes.contains(want)) return
            p.flashMode = want
            cam.parameters = p
            torchOn = (want == Camera.Parameters.FLASH_MODE_TORCH)
        } catch (e: Exception) {
        }
    }

    private fun applyFlash() {
        if (camera == null || !hasFlash) return
        if (flashMode == 1) {
            setFlashParam(Camera.Parameters.FLASH_MODE_TORCH)
        } else if (flashMode == 2) {
            if (lightSensor != null) {
                // لو لسه ما جاتش قراءة إضاءة، نسيبه مطفي لحد ما تيجي
                if (lastLux >= 0f && lastLux < LUX_ON) setFlashParam(Camera.Parameters.FLASH_MODE_TORCH)
                else setFlashParam(Camera.Parameters.FLASH_MODE_OFF)
            } else {
                // مفيش حساس إضاءة في الجهاز: الفلاش التلقائي بتاع الكاميرا (بيضوي وقت التصوير بس)
                setFlashParam(Camera.Parameters.FLASH_MODE_AUTO)
            }
        } else {
            setFlashParam(Camera.Parameters.FLASH_MODE_OFF)
        }
    }

    // قراءة الإضاءة: نشغّل الفلاش لما الإضاءة تضعف، ونطفيه لما ترجع كويسة (فرق بين الحدّين عشان ما يرمّش)
    private fun onLight(lux: Float) {
        lastLux = lux
        if (flashMode != 2 || camera == null || !hasFlash || !previewing) return
        if (lux < LUX_ON && !torchOn) {
            setFlashParam(Camera.Parameters.FLASH_MODE_TORCH)
        } else if (lux > LUX_OFF && torchOn) {
            setFlashParam(Camera.Parameters.FLASH_MODE_OFF)
        }
    }

    private fun updateLightListener() {
        if (flashMode == 2 && camera != null && lightSensor != null) registerLight() else unregisterLight()
    }

    private fun registerLight() {
        if (lightRegistered) return
        val sm = sensorManager ?: return
        val s = lightSensor ?: return
        try {
            lightRegistered = sm.registerListener(lightListener, s, SensorManager.SENSOR_DELAY_NORMAL)
        } catch (e: Exception) {
            lightRegistered = false
        }
    }

    private fun unregisterLight() {
        if (!lightRegistered) return
        try { sensorManager?.unregisterListener(lightListener) } catch (e: Exception) {}
        lightRegistered = false
    }

    // ---------------- التصوير والتعرف (بالزر) ----------------
    private fun scan() {
        val cam = camera
        if (cam == null || !previewing) {
            say("الكاميرا مش شغالة. اضغط تشغيل الكاميرا الأول")
            return
        }
        if (busy) return
        busy = true
        status.text = "جاري التصوير، ثبّت الهاتف"
        try {
            cam.autoFocus(Camera.AutoFocusCallback { _, _ -> takeNow() })
        } catch (e: Exception) {
            takeNow()
        }
    }

    private fun takeNow() {
        val cam = camera
        if (cam == null) {
            finishScan()
            return
        }
        try {
            cam.takePicture(null, null, Camera.PictureCallback { data, _ -> onJpeg(data) })
        } catch (e: Exception) {
            finishScan()
            say("تعذر التصوير، حاول مرة أخرى")
        }
    }

    // نهاية التصوير بالزر: نرجّع التعرف المستمر
    private fun finishScan() {
        busy = false
        requestFrame()
    }

    private fun onJpeg(data: ByteArray?) {
        // الكاميرا بتوقف المعاينة بعد الالتقاط، فنرجّعها عشان الورقة اللي بعدها
        try {
            camera?.startPreview()
            previewing = true
        } catch (e: Exception) {
        }
        if (data == null) {
            finishScan()
            say("لم تصل صورة، حاول مرة أخرى")
            return
        }
        say("جاري التعرف على الورقة")
        token++
        val my = token
        Http.thread(ownerTag) {
            // 1) من غير إنترنت: نجرّب النموذج اللي جوه التطبيق الأول
            var offline: CurrencyHit? = null
            if (detector.ready) {
                try {
                    offline = detector.detectStill(data)
                } catch (t: Throwable) {
                    offline = null
                }
            }
            val off = offline
            if (off != null && off.conf >= STILL_CONF) {
                runOnUiThread {
                    if (my == token) {
                        busy = false
                        registerNote(off.value)
                        requestFrame()
                    }
                }
                return@thread
            }
            // 2) النموذج مش متأكد: نسأل الذكاء الاصطناعي (يحتاج إنترنت)
            if (off != null) {
                runOnUiThread {
                    if (my == token) say("النموذج المحلي مش متأكد، شايف " + candText(off.value, off.conf) + ". هسأل الإنترنت")
                }
            }
            var b64: String? = null
            try {
                val f = File(cacheDir, "cur_" + Files.stamp() + ".jpg")
                try {
                    f.writeBytes(data)
                    b64 = Img.loadB64(this, Uri.fromFile(f), 1280)
                } finally {
                    // الصورة مؤقتة وبتتمسح فورًا
                    try { f.delete() } catch (e: Exception) {}
                }
            } catch (e: Exception) {
                b64 = null
            }
            if (b64 == null) {
                runOnUiThread {
                    if (my == token) {
                        finishScan()
                        say("تعذر تجهيز الصورة، حاول مرة أخرى")
                    }
                }
                return@thread
            }
            val h = listOf(Msg("user", PROMPT, listOf(b64)))
            val r = Ai.ask(h, { my != token }, { m -> runOnUiThread { if (my == token) status.text = m } })
            runOnUiThread {
                if (my == token) {
                    busy = false
                    handleAnswer(r)
                    requestFrame()
                }
            }
        }
    }

    private fun handleAnswer(r: AiResult) {
        val t = r.text
        if (t == null) {
            say("تعذر التعرف على الورقة. " + (r.error ?: "") + " تأكد من الإنترنت وحاول مرة أخرى")
            return
        }
        val v = parseValue(t)
        if (v < 0) {
            say("مقدرتش أتعرف على الورقة. قرّبها من الكاميرا وخلّيها واضحة وحاول مرة أخرى")
            return
        }
        registerNote(v)
    }

    // تسجيل ورقة اتعرّف عليها: نضيفها للعداد وننطق الفئة والمجموع
    private fun registerNote(v: Int) {
        CurrencyTally.add(v)
        refreshTotal()
        // لازم تتشال الورقة من قدّام الكاميرا قبل ما نعدّ ورقة تانية (عشان ما تتعدش مرتين)
        waitingClear = true
        clearCount = 0
        recent.clear()
        say(nameOf(v) + ". المجموع " + ArabicWords.amount(CurrencyTally.total()))
    }

    // يحوّل رد الذكاء الاصطناعي لقيمة: 1 للجنيه المعدني، أو الفئة، أو -1 لو مش واضح
    private fun parseValue(t: String): Int {
        val u = t.uppercase()
        if (u.contains("UNKNOWN") || u.contains("NONE")) return -1
        if (u.contains("COIN")) return 1
        val m = Regex("(?<![0-9])(200|100|50|20|10|5)(?![0-9])").find(u) ?: return -1
        return m.groupValues[1].toInt()
    }

    // ---------------- التعرف التلقائي المستمر (من غير إنترنت) ----------------
    private fun updateContButton() {
        if (detector.missing) {
            contBtn.text = "التعرف التلقائي المستمر: محتاج تنزيل النموذج الأول"
        } else if (detector.failed) {
            contBtn.text = "التعرف التلقائي المستمر: غير متاح، النموذج لم يتحمّل"
        } else if (!detector.ready) {
            contBtn.text = "التعرف التلقائي المستمر: النموذج بيتحمّل، استنى ثواني"
        } else if (continuous) {
            contBtn.text = "التعرف التلقائي المستمر بدون إنترنت: شغال. اضغط للإيقاف"
        } else {
            contBtn.text = "التعرف التلقائي المستمر بدون إنترنت: متوقف. اضغط للتشغيل"
        }
    }

    private fun toggleContinuous() {
        if (!detector.ready) {
            if (detector.missing) {
                say("نموذج التعرف لسه مش متنزّل. اضغط تنزيل نموذج التعرف")
            } else if (detector.failed) {
                say("نموذج التعرف بدون إنترنت غير متاح")
            } else {
                say("النموذج لسه بيتحمّل، استنى ثواني")
            }
            return
        }
        continuous = !continuous
        CurrencyPrefs.setContinuous(this, continuous)
        updateContButton()
        waitingClear = false
        clearCount = 0
        recent.clear()
        contBtn.announceForAccessibility(if (continuous) "التعرف التلقائي شغال" else "التعرف التلقائي متوقف")
        if (continuous) requestFrame()
    }

    // لما النموذج يخلّص تحميل (أو يتبيّن إنه مش متنزّل)
    private fun onModelLoaded() {
        if (isFinishing) return
        updateContButton()
        updateDownloadButton()
        if (detector.ready) {
            if (continuous && previewing) {
                say("التعرف التلقائي بدون إنترنت جاهز. وجّه الكاميرا للورقة")
                requestFrame()
            }
        } else if (detector.missing) {
            say("نموذج التعرف بدون إنترنت لسه مش متنزّل على الجهاز. اضغط تنزيل نموذج التعرف، وده مرة واحدة بس. ولحد ما تنزّله زر تعرّف على الورقة بيستخدم الإنترنت")
        } else {
            say("نموذج التعرف بدون إنترنت ما اشتغلش. اضغط إعادة تنزيل نموذج التعرف. ولحد ما تنزّله زر تعرّف على الورقة بيستخدم الإنترنت")
        }
    }

    // ---------------- تنزيل النموذج (مرة واحدة) ----------------
    private fun updateDownloadButton() {
        if (downloading) return
        if (detector.missing) {
            dlBtn.visibility = View.VISIBLE
            dlBtn.text = "تنزيل نموذج التعرف بدون إنترنت (مرة واحدة)"
        } else if (detector.failed) {
            dlBtn.visibility = View.VISIBLE
            dlBtn.text = "إعادة تنزيل نموذج التعرف (النموذج الحالي لم يعمل)"
        } else {
            dlBtn.visibility = View.GONE
        }
    }

    private fun startDownload() {
        if (downloading) return
        downloading = true
        cancelDownload = false
        dlBtn.isEnabled = false
        say("بدأ تنزيل نموذج التعرف. ممكن ياخد دقيقة. بعد كده مش هتحتاج إنترنت للتعرف")
        val appCtx = applicationContext
        Thread {
            var lastStep = 0
            val err = CurrencyModelStore.download(appCtx, { cancelDownload }, { pct ->
                runOnUiThread { status.text = "جاري تنزيل نموذج التعرف: " + pct + " بالمئة" }
                // ننطق التقدم كل 25 بالمئة
                val step = pct / 25
                if (step > lastStep && pct < 100) {
                    lastStep = step
                    runOnUiThread { Speaker.speak("تم " + (step * 25) + " بالمئة") }
                }
            })
            runOnUiThread { onDownloadFinished(err) }
        }.start()
    }

    private fun onDownloadFinished(err: String?) {
        downloading = false
        dlBtn.isEnabled = true
        if (isFinishing) return
        if (err != null) {
            updateDownloadButton()
            say(err)
            return
        }
        say("تم تنزيل نموذج التعرف. جاري تجهيزه")
        try {
            executor.execute {
                // لو كان في نموذج قديم شغال نقفله الأول، وبعدين نحمّل الجديد
                detector.close()
                detector.load()
                runOnUiThread { onModelLoaded() }
            }
        } catch (e: Exception) {
        }
    }

    // نطلب إطار واحد من المعاينة. وبعد ما نحلله بنطلب اللي بعده، وهكذا
    private fun requestFrame() {
        val cam = camera ?: return
        if (frameRequested || !continuous || !detector.ready || !previewing || busy || isFinishing) return
        frameRequested = true
        try {
            cam.setOneShotPreviewCallback(oneShot)
        } catch (e: Exception) {
            frameRequested = false
        }
    }

    private fun onOneShot(data: ByteArray?) {
        if (data == null || busy || !continuous || !detector.ready || !previewing || isFinishing) {
            frameRequested = false
            return
        }
        val w = frameW
        val h = frameH
        val base = frameRotation
        try {
            executor.execute { analyze(data, w, h, base) }
        } catch (e: Exception) {
            frameRequested = false
        }
    }

    // بيتنفذ في الخيط الخلفي: يحلل إطار واحد
    private fun analyze(frame: ByteArray, w: Int, h: Int, base: Int) {
        var hit: CurrencyHit? = null
        try {
            val bmp = detector.nv21ToBitmap(frame, w, h)
            if (bmp != null) {
                // الورقة ممكن تكون ماسكها بأي اتجاه وبأي حجم: نجرّب 4 اتجاهات × حجمين بالتناوب، ولما نلاقيها نثبّت عليهم
                val k: Int
                val z: Float
                if (rotationLock >= 0) {
                    k = rotationLock
                    z = zoomLock
                } else {
                    cycleIndex = (cycleIndex + 1) % 8
                    k = cycleIndex % 4
                    z = if (cycleIndex < 4) 1f else 0.5f
                }
                val t0 = System.nanoTime()
                val found = detector.detect(bmp, (base + k * 90) % 360, z)
                val ms = (System.nanoTime() - t0) / 1000000L
                bmp.recycle()
                diagFrames = diagFrames + 1
                diagTotalMs = diagTotalMs + ms
                if (found != null) {
                    diagLastValue = found.value
                    diagLastConf = found.conf
                    if (found.conf > diagBestConf) {
                        diagBestConf = found.conf
                        diagBestValue = found.value
                    }
                } else {
                    diagLastValue = 0
                    diagLastConf = 0f
                }
                if (found != null && found.conf >= FRAME_CONF) {
                    hit = found
                    rotationLock = k
                    zoomLock = z
                    missCount = 0
                } else if (rotationLock >= 0) {
                    missCount++
                    if (missCount >= 4) {
                        rotationLock = -1
                        missCount = 0
                    }
                }
            }
        } catch (t: Throwable) {
        }
        val value = if (hit != null) hit.value else 0
        runOnUiThread { handleFrame(value) }
    }

    // على الخيط الرئيسي: نتيجة إطار (0 = مفيش ورقة)
    private fun handleFrame(value: Int) {
        frameRequested = false
        if (isFinishing || !continuous) return
        val now = System.currentTimeMillis()
        if (value != 0) {
            lastSeenAt = now
            touch()
        }
        processVotes(value)
        // لو مفيش ورقة بقالنا فترة نهدّي سرعة التحليل عشان البطارية، وبنرجع للسرعة العادية أول ما نشوف ورقة
        val gap = if (now - lastSeenAt > IDLE_AFTER_MS) IDLE_GAP_MS else FRAME_GAP_MS
        status.postDelayed({ requestFrame() }, gap)
    }

    // ---------------- إيقاف الكاميرا تلقائيًا لو مفيش نشاط (توفير بطارية) ----------------
    private fun scheduleIdleCheck() {
        if (idleCheckScheduled) return
        idleCheckScheduled = true
        status.postDelayed({ idleCheck() }, IDLE_CHECK_MS)
    }

    private fun idleCheck() {
        idleCheckScheduled = false
        if (isFinishing || camera == null) return
        if (busy || downloading) {
            scheduleIdleCheck()
            return
        }
        if (System.currentTimeMillis() - lastActivityAt >= AUTO_STOP_MS) {
            autoStops++
            cameraWanted = false
            releaseCamera()
            updateCamButton()
            say("الكاميرا اتقفلت لتوفير البطارية. اضغط تشغيل الكاميرا لما تحتاجها")
            return
        }
        scheduleIdleCheck()
    }

    private fun processVotes(value: Int) {
        if (value == 0) clearCount++ else clearCount = 0
        recent.add(value)
        while (recent.size > VOTE_WINDOW) recent.removeAt(0)
        if (waitingClear) {
            if (clearCount >= CLEAR_FRAMES) {
                waitingClear = false
                recent.clear()
            }
            return
        }
        if (value == 0) return
        var votes = 0
        for (r in recent) {
            if (r == value) votes++
        }
        if (votes >= VOTES_NEEDED) registerNote(value)
    }

    // ---------------- تشخيص: النموذج شايف إيه؟ ----------------
    private fun candText(v: Int, conf: Float): String {
        if (v == 0) return "مفيش حاجة"
        return nameOf(v) + " بثقة " + (conf * 100).toInt() + " بالمئة"
    }

    private fun flashLabel(): String {
        return when (flashMode) {
            1 -> "مضيء دائمًا"
            2 -> "تلقائي"
            else -> "مطفأ"
        }
    }

    // تقرير كامل بيتنسخ للحافظة عشان تلصقه في المحادثة
    private fun buildReport(): String {
        val sb = StringBuilder()
        sb.append("تقرير التعرف على العملات\n")
        val modelState = if (detector.ready) "جاهز" else if (detector.missing) "غير متنزّل" else if (detector.failed) "لم يعمل" else "بيتحمّل"
        sb.append("النموذج: ").append(modelState).append("\n")
        try {
            val f = File(CurrencyModelStore.dir(this), CurrencyModelStore.MODEL)
            sb.append("حجم ملف النموذج: ").append(f.length()).append(" بايت\n")
        } catch (e: Exception) {
        }
        val frames = diagFrames
        sb.append("لقطات اتحللت: ").append(frames).append("\n")
        if (frames > 0) sb.append("متوسط زمن اللقطة: ").append(diagTotalMs / frames).append(" ملي ثانية\n")
        sb.append("آخر نتيجة: ").append(candText(diagLastValue, diagLastConf)).append("\n")
        sb.append("أعلى نتيجة: ").append(candText(diagBestValue, diagBestConf)).append("\n")
        sb.append("التعرف المستمر: ").append(if (continuous) "شغال" else "متوقف").append("\n")
        sb.append("الفلاش: ").append(flashLabel()).append("\n")
        sb.append("الكاميرا: ").append(if (CurrencyPrefs.front(this)) "أمامية" else "خلفية").append("\n")
        sb.append("الأوراق المعدودة: ")
        if (CurrencyTally.items.isEmpty()) sb.append("لا شيء") else sb.append(CurrencyTally.items.joinToString("، "))
        sb.append("\nالمجموع: ").append(CurrencyTally.total()).append(" جنيه\n")
        sb.append("مرات إيقاف الكاميرا التلقائي: ").append(autoStops).append("\n")
        sb.append("حدود: ثقة الإطار ").append(FRAME_CONF).append("، ثقة الصورة ").append(STILL_CONF).append("\n")
        return sb.toString()
    }

    private fun copyToClipboard(text: String) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("تقرير التعرف", text))
        } catch (e: Exception) {
        }
    }

    private fun speakDiag() {
        val report = buildReport()
        copyToClipboard(report)
        diagView.text = report
        diagView.visibility = View.VISIBLE
        // الكلام مختصر، والتقرير الكامل اتنسخ للحافظة وظاهر تحت زر حالة التعرف
        if (!detector.ready) {
            say("نموذج التعرف مش جاهز. تم نسخ التقرير. الصقه في المحادثة")
            return
        }
        val frames = diagFrames
        if (frames == 0) {
            say("لسه ولا لقطة اتحللت. تم نسخ التقرير. الصقه في المحادثة")
            return
        }
        say("تم تحليل " + frames + " لقطة. آخر نتيجة: " + candText(diagLastValue, diagLastConf) + ". تم نسخ التقرير الكامل. الصقه في المحادثة")
    }

    companion object {
        // حدود الإضاءة للفلاش التلقائي (قيم تقديرية، تحتاج تجربة على الجهاز)
        private const val LUX_ON = 20f
        private const val LUX_OFF = 120f

        // إعدادات التعرف المستمر (قيم تقديرية، تحتاج تجربة على الجهاز)
        private const val FRAME_CONF = 0.40f   // أقل ثقة يتحسب بيها الإطار (اتخفّضت للتجربة)
        private const val STILL_CONF = 0.45f   // أقل ثقة لقبول الصورة الملتقطة بالزر (اتخفّضت للتجربة)
        private const val VOTE_WINDOW = 4      // نبص على آخر 4 إطارات
        private const val VOTES_NEEDED = 2     // لازم نفس الفئة تتكرر مرتين منهم
        private const val CLEAR_FRAMES = 4     // عدد الإطارات الفاضية المطلوبة بعد شيل الورقة
        private const val FRAME_GAP_MS = 120L
        // توفير البطارية (قيم تقديرية، تحتاج تجربة)
        private const val IDLE_GAP_MS = 300L        // الفاصل بين اللقطات لما مفيش ورقة
        private const val IDLE_AFTER_MS = 10000L    // بعد 10 ثواني من غير ورقة نهدّي التحليل
        private const val AUTO_STOP_MS = 120000L    // بعد دقيقتين من غير نشاط نقفل الكاميرا
        private const val IDLE_CHECK_MS = 15000L    // كل قد إيه نفحص الخمول

        private const val PROMPT =
            "You are a currency reader for a blind user. The photo shows ONE Egyptian pound banknote or coin. " +
            "Identify the Egyptian banknote denomination (5, 10, 20, 50, 100 or 200 pounds) or the one pound coin. " +
            "Reply with exactly ONE token and nothing else: 5, 10, 20, 50, 100, 200, COIN (for the one pound coin), " +
            "or UNKNOWN if it is not clearly visible or not Egyptian currency. " +
            "Use English digits only. Never guess."
    }
}
