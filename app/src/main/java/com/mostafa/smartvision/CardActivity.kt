package com.mostafa.smartvision

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.Camera
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.ByteArrayOutputStream

// ================== قراءة بطاقات البنك والعضوية من نص الصورة (على الجهاز) ==================
// ملحوظة أمان: لا نكتب أي رقم أو اسم في أي سجل ولا ملف. كل حاجة في الذاكرة بس وبتتمسح لما نخرج من الشاشة.
object CardParse {
    class Found(val luhn: List<String>, val loose: List<String>, val expiry: List<Int>, val names: List<String>)

    private val stop = hashSetOf(
        "VISA", "MASTERCARD", "MASTER", "DEBIT", "CREDIT", "BANK", "VALID", "THRU", "GOOD", "CARD", "PLATINUM",
        "GOLD", "CLASSIC", "BUSINESS", "SIGNATURE", "MEMBER", "SINCE", "EXPIRES", "EXPIRY", "EXPIRE", "DATE", "CUSTOMER",
        "SERVICE", "PREPAID", "ELECTRON", "MAESTRO", "MEEZA", "EGYPT", "EGYPTIAN", "NATIONAL", "COMMERCIAL",
        "INTERNATIONAL", "MISR", "AHLY", "CIB", "NBE", "QNB", "MONTH", "YEAR", "TITANIUM", "INFINITE", "WORLD",
        "CONTACTLESS", "PAYWAVE", "PAYPASS", "CARDHOLDER", "NAME", "NUMBER", "AUTHORIZED", "CORPORATE", "GROUP",
        "LTD", "CLUB", "LOYALTY", "REWARDS", "POINTS", "FROM", "END", "ONLY", "USE", "THIS", "NOT", "TRANSFERABLE"
    )

    fun luhn(s: String): Boolean {
        var sum = 0
        var alt = false
        for (i in s.length - 1 downTo 0) {
            var d = s[i] - '0'
            if (d < 0 || d > 9) return false
            if (alt) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            alt = !alt
        }
        return s.isNotEmpty() && sum % 10 == 0
    }

    // أخطاء القراءة الشائعة جوه الأسطر اللي كلها أرقام تقريبًا (حرف O بدل صفر مثلًا)
    private fun fixDigits(line: String): String {
        var n = 0
        for (c in line) if (c in '0'..'9') n++
        if (n < 6) return line
        val sb = StringBuilder()
        for (c in line) {
            sb.append(
                when (c) {
                    'O', 'o' -> '0'
                    'I', 'l', '|' -> '1'
                    else -> c
                }
            )
        }
        return sb.toString()
    }

    private val expRe = Regex("(?<![0-9])(0[1-9]|1[0-2])\\s*[/\\-]\\s*([0-9]{4}|[0-9]{2})(?![0-9])")
    private val nameRe = Regex("^[A-Z][A-Z .'\\-]{4,34}$")

    fun parse(lines: List<String>): Found {
        val digitLines = ArrayList<String>()
        val expiry = ArrayList<Int>()
        val names = ArrayList<String>()
        for (raw in lines) {
            val line = fixDigits(raw.trim())
            if (line.isEmpty()) continue
            var digits = 0
            var nonSpace = 0
            for (c in line) {
                if (!c.isWhitespace()) nonSpace++
                if (c in '0'..'9') digits++
            }
            if (nonSpace > 0 && digits >= 4 && digits.toDouble() / nonSpace.toDouble() >= 0.8) {
                digitLines.add(line.filter { it in '0'..'9' })
            }
            for (m in expRe.findAll(line)) {
                val mo = m.groupValues[1].toInt()
                var y = m.groupValues[2].toInt()
                if (m.groupValues[2].length == 2) y += 2000
                if (y in 2000..2099) expiry.add(y * 100 + mo)
            }
            val up = raw.trim()
            if (nameRe.matches(up)) {
                val words = up.split(" ").filter { it.isNotEmpty() }
                var letters = 0
                for (c in up) if (c in 'A'..'Z') letters++
                var bad = false
                for (w in words) if (stop.contains(w.trim('.', '\'', '-'))) bad = true
                if (!bad && words.size >= 2 && letters >= 6) names.add(up)
            }
        }
        val luhnList = ArrayList<String>()
        val loose = ArrayList<String>()
        for (i in digitLines.indices) {
            var cat = ""
            for (len in 1..3) {
                if (i + len > digitLines.size) break
                cat += digitLines[i + len - 1]
                if (cat.length in 13..19 && luhn(cat)) luhnList.add(cat)
                if (cat.length in 8..19) loose.add(cat)
            }
        }
        return Found(luhnList, loose, expiry, names)
    }
}

// ================== بطاقة الرقم القومي: تفسير الرقم نفسه (بدون إنترنت) ==================
object EgyptId {
    private val gov = hashMapOf(
        "01" to "القاهرة", "02" to "الإسكندرية", "03" to "بورسعيد", "04" to "السويس",
        "11" to "دمياط", "12" to "الدقهلية", "13" to "الشرقية", "14" to "القليوبية", "15" to "كفر الشيخ",
        "16" to "الغربية", "17" to "المنوفية", "18" to "البحيرة", "19" to "الإسماعيلية",
        "21" to "الجيزة", "22" to "بني سويف", "23" to "الفيوم", "24" to "المنيا", "25" to "أسيوط",
        "26" to "سوهاج", "27" to "قنا", "28" to "أسوان", "29" to "الأقصر",
        "31" to "البحر الأحمر", "32" to "الوادي الجديد", "33" to "مطروح", "34" to "شمال سيناء", "35" to "جنوب سيناء",
        "88" to "مولود خارج مصر"
    )
    private val months = arrayOf(
        "يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو",
        "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"
    )

    private fun daysIn(m: Int, y: Int): Int {
        return when (m) {
            2 -> if ((y % 4 == 0 && y % 100 != 0) || y % 400 == 0) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
    }

    // يرجّع تاريخ الميلاد بالكلمات، أو null لو الرقم مش منطقي
    fun birth(n: String): String? {
        if (n.length != 14) return null
        val c = when (n[0]) {
            '2' -> 1900
            '3' -> 2000
            else -> return null
        }
        val yy = n.substring(1, 3).toIntOrNull() ?: return null
        val mm = n.substring(3, 5).toIntOrNull() ?: return null
        val dd = n.substring(5, 7).toIntOrNull() ?: return null
        val y = c + yy
        if (mm < 1 || mm > 12 || dd < 1 || dd > daysIn(mm, y)) return null
        val now = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        if (y > now) return null
        return dd.toString() + " " + months[mm - 1] + " " + y
    }

    // المحافظة اللي اتسجل فيها الميلاد (الخانتين الثامنة والتاسعة)
    fun governorate(n: String): String? {
        if (n.length != 14) return null
        return gov[n.substring(7, 9)]
    }
}

// ================== شاشة قراءة البطاقات ==================
// بطاقة بنك أو عضوية: تعرّف على النص على الجهاز نفسه (ML Kit) من الكاميرا مباشرة.
// بطاقة الرقم القومي: صورة واحدة تتقري بـ Gemini (عشان الاسم عربي)، والتاريخ والمحافظة بيتحسبوا من الرقم.
// الصورة والأرقام في الذاكرة بس: ما بتتكتبش في ملف ولا سجل ولا رسالة خطأ.
class CardActivity : Activity(), SurfaceHolder.Callback {
    private val ownerTag = "card" + System.identityHashCode(this)
    private val ui = Handler(Looper.getMainLooper())
    private var destroyed = false

    private var camera: Camera? = null
    private var surfaceHolder: SurfaceHolder? = null
    private var surfaceReady = false
    private var permOk = false
    private var previewing = false
    private var hasFlash = false
    private var torchWanted = false
    private var camId = -1
    private val reqPerm = 54
    private var frameRequested = false
    private var frameW = 0
    private var frameH = 0
    private var frameRotation = 90
    private var pendingStart: (() -> Unit)? = null
    private var lastActivityAt = System.currentTimeMillis()
    private var idleScheduled = false

    private var recognizer: TextRecognizer? = null

    // الحالة: 0 مفيش حاجة شغالة، 1 قراءة بطاقة بنك، 2 عد تنازلي لتصوير الرقم القومي، 3 جاري قراءة الرقم القومي
    private var mode = 0
    private var session = 0

    // قراءة بطاقة البنك
    private var rotationLock = -1
    private var cycleIndex = 0
    private var missCount = 0
    private var scanStartedAt = 0L
    private var acceptedAt = 0L
    private var acceptedNumber = ""
    private var hintsGiven = 0
    private val luhnVotes = HashMap<String, Int>()
    private val looseVotes = HashMap<String, Int>()
    private val expVotes = HashMap<Int, Int>()
    private val nameVotes = HashMap<String, Int>()

    // آخر نتيجة منطوقة (في الذاكرة بس، بتتمسح لما نخرج من الشاشة)
    private var lastSpoken = ""

    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private lateinit var surface: SurfaceView
    private lateinit var stopBtn: Button
    private lateinit var bankBtn: Button
    private lateinit var flashBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // منع لقطات الشاشة وصورة التطبيق في قائمة التطبيقات الأخيرة، لأن الشاشة ممكن تعرض أرقام بطاقة
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        Store.init(this)
        Speaker.init(this)
        try {
            recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        } catch (e: Throwable) {
            recognizer = null
        }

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
        title.text = "قراءة البطاقات"
        title.textSize = 22f
        title.gravity = android.view.Gravity.CENTER
        title.setPadding(pad, pad, pad, pad)
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true)
        content.addView(title, LinearLayout.LayoutParams(-1, -2))

        status = TextView(this)
        status.textSize = 18f
        status.setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
        status.text = IDLE_TEXT
        content.addView(status, LinearLayout.LayoutParams(-1, -2))

        surface = SurfaceView(this)
        surface.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        content.addView(surface, LinearLayout.LayoutParams(-1, (200 * density).toInt()))

        stopBtn = addButton("إيقاف القراءة", 18f) { stopWork(true) }
        stopBtn.visibility = View.GONE
        bankBtn = addButton("بطاقة بنك أو عضوية", 20f) { startBank() }
        addButton("بطاقة الرقم القومي", 20f) { startId() }
        addButton("قول تاني", 18f) { repeatLast() }
        flashBtn = addButton("تشغيل الفلاش", 16f) { toggleFlash() }
        addButton("رجوع", 16f) { finish() }

        setContentView(scroll)
        surface.holder.addCallback(this)

        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            status.text = "التطبيق يطلب إذن استخدام الكاميرا. اضغط سماح."
            requestPermissions(arrayOf(Manifest.permission.CAMERA), reqPerm)
        } else {
            permOk = true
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

    // ---------------- دورة الحياة ----------------
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqPerm) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                permOk = true
                status.text = IDLE_TEXT
                if (surfaceReady) openCamera()
            } else {
                status.text = "لم يتم السماح باستخدام الكاميرا. من غير الكاميرا مش هقدر أقرأ البطاقات."
                Speaker.speak(status.text.toString())
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (permOk && surfaceReady) openCamera()
    }

    override fun onPause() {
        // نمسح كل حاجة من الذاكرة ونوقف الشغل بمجرد ما نسيب الشاشة
        stopWork(false)
        releaseCamera()
        clearResult()
        Speaker.stop()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        session++
        Http.cancelOwner(ownerTag)
        ui.removeCallbacksAndMessages(null)
        clearResult()
        try { recognizer?.close() } catch (e: Throwable) { }
        recognizer = null
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceHolder = holder
        surfaceReady = true
        if (permOk) openCamera()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (camera != null) startPreview(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        releaseCamera()
    }

    private fun clearResult() {
        lastSpoken = ""
        luhnVotes.clear()
        looseVotes.clear()
        expVotes.clear()
        nameVotes.clear()
        acceptedNumber = ""
        status.text = IDLE_TEXT
    }

    // ---------------- رسائل ----------------
    // الكلام والنص على الشاشة بس، من غير أي تسجيل في سجل التطبيق
    private fun say(msg: String) {
        lastActivityAt = System.currentTimeMillis()
        status.text = msg
        Speaker.speak(msg)
    }

    private fun sayResult(msg: String) {
        lastSpoken = msg
        say(msg)
    }

    private fun repeatLast() {
        lastActivityAt = System.currentTimeMillis()
        if (lastSpoken.isEmpty()) {
            say("لسه ماقرأتش أي بطاقة. اختار نوع البطاقة الأول.")
            return
        }
        status.text = lastSpoken
        Speaker.speak(lastSpoken)
    }

    private fun groups4(d: String): String {
        val sb = StringBuilder()
        for (i in d.indices) {
            if (i > 0) sb.append(if (i % 4 == 0) "، " else " ")
            sb.append(d[i])
        }
        return sb.toString()
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 120)
            ui.postDelayed({ try { tg.release() } catch (e: Exception) { } }, 400L)
        } catch (e: Throwable) { }
    }

    private fun setWorking(b: Boolean) {
        // لو التركيز كان على زر الإيقاف وهو بيتخفي، نرجّعه لزر البطاقة عشان ما يضيعش
        val hadFocus = stopBtn.isAccessibilityFocused
        stopBtn.visibility = if (b) View.VISIBLE else View.GONE
        if (!b && hadFocus) {
            bankBtn.post {
                bankBtn.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
    }

    private fun stopWork(speakIt: Boolean) {
        val was = mode != 0
        mode = 0
        session++
        Http.cancelOwner(ownerTag)
        pendingStart = null
        frameRequested = false
        try { camera?.setOneShotPreviewCallback(null) } catch (e: Exception) { }
        setWorking(false)
        if (was && speakIt) say("تم إيقاف القراءة.")
    }

    // ---------------- الفلاش والكاميرا ----------------
    private fun toggleFlash() {
        lastActivityAt = System.currentTimeMillis()
        if (camera == null || !previewing) {
            say("الكاميرا مش شغالة دلوقتي.")
            return
        }
        if (!hasFlash) {
            say("الجهاز ده مفيهوش فلاش.")
            return
        }
        torchWanted = !torchWanted
        applyTorch()
        flashBtn.text = if (torchWanted) "إطفاء الفلاش" else "تشغيل الفلاش"
        flashBtn.contentDescription = if (torchWanted) "الفلاش شغال. اضغط لإطفائه" else "الفلاش متوقف. اضغط لتشغيله"
        Speaker.speak(if (torchWanted) "الفلاش اشتغل" else "الفلاش اتطفى")
    }

    private fun applyTorch() {
        val cam = camera ?: return
        if (!hasFlash) return
        try {
            val p = cam.parameters
            p.flashMode = if (torchWanted) Camera.Parameters.FLASH_MODE_TORCH else Camera.Parameters.FLASH_MODE_OFF
            cam.parameters = p
        } catch (e: Exception) { }
    }

    private fun findBackCam(): Int {
        val n = Camera.getNumberOfCameras()
        for (i in 0 until n) {
            val info = Camera.CameraInfo()
            Camera.getCameraInfo(i, info)
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return i
        }
        return if (n > 0) 0 else -1
    }

    private fun openCamera() {
        if (camera != null) return
        try {
            camId = findBackCam()
            if (camId < 0) {
                say("لا توجد كاميرا في هذا الجهاز.")
                return
            }
            camera = Camera.open(camId)
            startPreview(surface.width, surface.height)
        } catch (e: Exception) {
            releaseCamera()
            say("تعذر فتح الكاميرا. ممكن تكون مستخدمة في تطبيق تاني.")
        }
    }

    // إغلاق الكاميرا لوحده لو الشاشة اتسابت فترة من غير أي استخدام، لتوفير البطارية
    private fun scheduleIdleCheck() {
        if (idleScheduled) return
        idleScheduled = true
        ui.postDelayed({ idleCheck() }, 15000L)
    }

    private fun idleCheck() {
        idleScheduled = false
        if (destroyed || camera == null) return
        if (mode == 0 && System.currentTimeMillis() - lastActivityAt >= 120000L) {
            releaseCamera()
            say("الكاميرا اتقفلت لتوفير البطارية. اختار نوع البطاقة لما تحتاج تقراها.")
            return
        }
        scheduleIdleCheck()
    }

    private fun releaseCamera() {
        try { camera?.setOneShotPreviewCallback(null) } catch (e: Exception) { }
        try { camera?.stopPreview() } catch (e: Exception) { }
        try { camera?.release() } catch (e: Exception) { }
        camera = null
        previewing = false
        frameRequested = false
        hasFlash = false
        torchWanted = false
        flashBtn.text = "تشغيل الفلاش"
        flashBtn.contentDescription = "الفلاش متوقف. اضغط لتشغيله"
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

    private fun imageRotation(): Int {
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
            val ps = bestSize(params.supportedPreviewSizes, vw, vh, 1920)
            params.setPreviewSize(ps.width, ps.height)
            params.previewFormat = ImageFormat.NV21
            frameW = ps.width
            frameH = ps.height
            frameRotation = imageRotation()
            val pic = bestPicture(params.supportedPictureSizes, ps)
            params.setPictureSize(pic.width, pic.height)
            params.jpegQuality = 90
            params.setRotation(imageRotation())
            val fm = params.supportedFocusModes
            if (fm != null && fm.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            }
            cam.setDisplayOrientation(displayRotation())
            cam.parameters = params
            val flashes = cam.parameters.supportedFlashModes
            hasFlash = flashes != null && flashes.contains(Camera.Parameters.FLASH_MODE_TORCH)
            cam.setPreviewDisplay(holder)
            cam.startPreview()
            previewing = true
            applyTorch()
            lastActivityAt = System.currentTimeMillis()
            scheduleIdleCheck()
            val p = pendingStart
            pendingStart = null
            if (p != null) p()
        } catch (e: Exception) {
            releaseCamera()
            say("تعذر تشغيل المعاينة.")
        }
    }

    // نتأكد إن الكاميرا شغالة وبعدين نبدأ
    private fun withCamera(then: () -> Unit) {
        lastActivityAt = System.currentTimeMillis()
        if (camera != null && previewing) {
            then()
            return
        }
        pendingStart = then
        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), reqPerm)
            return
        }
        permOk = true
        if (surfaceReady) openCamera()
    }

    // ================== بطاقة بنك أو عضوية ==================
    private fun startBank() {
        if (mode != 0) stopWork(false)
        if (recognizer == null) {
            say("قارئ النصوص مش متاح على الجهاز ده.")
            return
        }
        clearResult()
        withCamera { beginBank() }
    }

    private fun beginBank() {
        mode = 1
        session++
        val my = session
        luhnVotes.clear()
        looseVotes.clear()
        expVotes.clear()
        nameVotes.clear()
        acceptedNumber = ""
        acceptedAt = 0L
        rotationLock = -1
        cycleIndex = 0
        missCount = 0
        hintsGiven = 0
        scanStartedAt = System.currentTimeMillis()
        setWorking(true)
        say("وجّه الكاميرا للبطاقة وثبّتها على بعد حوالي عشرين سنتيمتر، وقلّبها ببطء. هقولك لما أقرأها.")
        ui.postDelayed({ bankHint(my) }, 12000L)
        requestFrame(my)
    }

    private fun bankHint(my: Int) {
        if (destroyed || mode != 1 || my != session) return
        if (hintsGiven < 2 && acceptedNumber.isEmpty()) {
            hintsGiven++
            say("لسه ماقدرتش أقرأ الأرقام. قرّب البطاقة وثبّتها، وقلّبها ببطء، وجرّب الفلاش لو المكان ضلمة.")
        }
        if (hintsGiven < 2) ui.postDelayed({ bankHint(my) }, 12000L)
    }

    private fun requestFrame(my: Int) {
        val cam = camera ?: return
        if (frameRequested || mode != 1 || my != session || !previewing || destroyed) return
        frameRequested = true
        try {
            cam.setOneShotPreviewCallback(Camera.PreviewCallback { data, _ -> onFrame(data, my) })
        } catch (e: Exception) {
            frameRequested = false
        }
    }

    private fun onFrame(data: ByteArray?, my: Int) {
        val rec = recognizer
        if (data == null || rec == null || mode != 1 || my != session || destroyed) {
            frameRequested = false
            return
        }
        // البطاقة ممكن تكون ماسكها بأي اتجاه: نجرّب 4 اتجاهات بالتناوب، ولما نلاقي أرقام نثبّت عليه
        val k: Int
        if (rotationLock >= 0) {
            k = rotationLock
        } else {
            cycleIndex = (cycleIndex + 1) % 4
            k = cycleIndex
        }
        try {
            val img = InputImage.fromByteArray(data, frameW, frameH, (frameRotation + k * 90) % 360, InputImage.IMAGE_FORMAT_NV21)
            rec.process(img)
                .addOnSuccessListener { t -> handleText(t, k, my) }
                .addOnFailureListener { handleText(null, k, my) }
        } catch (e: Throwable) {
            frameRequested = false
        }
    }

    private fun handleText(t: Text?, k: Int, my: Int) {
        frameRequested = false
        if (destroyed || mode != 1 || my != session) return
        var sawDigits = false
        if (t != null) {
            val lines = ArrayList<com.google.mlkit.vision.text.Text.Line>()
            for (b in t.textBlocks) lines.addAll(b.lines)
            lines.sortBy { it.boundingBox?.top ?: 0 }
            val f = CardParse.parse(lines.map { it.text })
            sawDigits = f.loose.isNotEmpty()
            for (n in f.luhn.toSet()) luhnVotes[n] = (luhnVotes[n] ?: 0) + 1
            for (n in f.loose.toSet()) looseVotes[n] = (looseVotes[n] ?: 0) + 1
            for (e in f.expiry.toSet()) expVotes[e] = (expVotes[e] ?: 0) + 1
            for (nm in f.names.toSet()) nameVotes[nm] = (nameVotes[nm] ?: 0) + 1
        }
        if (sawDigits) {
            rotationLock = k
            missCount = 0
        } else if (rotationLock >= 0) {
            missCount++
            if (missCount >= 4) {
                rotationLock = -1
                missCount = 0
            }
        }
        val now = System.currentTimeMillis()
        if (acceptedNumber.isEmpty()) {
            // نفس الرقم (اللي بيعدّي فحص لوهن) لازم يتقرا مرتين عشان نصدّقه
            var best = ""
            var bv = 0
            for ((n, v) in luhnVotes) if (v >= 2 && v > bv) {
                best = n
                bv = v
            }
            if (best.isNotEmpty()) {
                acceptedNumber = best
                acceptedAt = now
                beep()
            } else if (now - scanStartedAt > 15000L) {
                // بطاقات العضوية غالبًا أرقامها مش بتعدّي فحص لوهن: نقبل رقم اتقرا 3 مرات بعد 15 ثانية
                var lb = ""
                var lv = 0
                for ((n, v) in looseVotes) if (v >= 3 && (v > lv || (v == lv && n.length > lb.length))) {
                    lb = n
                    lv = v
                }
                if (lb.isNotEmpty()) {
                    acceptedNumber = lb
                    acceptedAt = now
                    beep()
                }
            }
        }
        if (acceptedNumber.isNotEmpty() && (expVotes.isNotEmpty() || now - acceptedAt > 3500L)) {
            finishBank()
            return
        }
        if (acceptedNumber.isEmpty() && now - scanStartedAt > 50000L) {
            stopWork(false)
            say("ماقدرتش أقرأ البطاقة. حاول تاني: ثبّت البطاقة مسطحة في ضوء كويس، وجرّب الفلاش.")
            return
        }
        ui.postDelayed({ requestFrame(my) }, 250L)
    }

    private fun finishBank() {
        val number = acceptedNumber
        var exp = 0
        var ev = 0
        for ((e, v) in expVotes) if (v > ev || (v == ev && e > exp)) {
            exp = e
            ev = v
        }
        var name = ""
        var nv = 0
        for ((n, v) in nameVotes) if (v > nv || (v == nv && n.length > name.length)) {
            name = n
            nv = v
        }
        val sb = StringBuilder("رقم البطاقة: " + groups4(number) + ".")
        if (exp > 0) {
            sb.append(" تاريخ الانتهاء: شهر " + (exp % 100) + " سنة " + (exp / 100) + ".")
        } else {
            sb.append(" ماقدرتش أقرأ تاريخ الانتهاء.")
        }
        if (name.isNotEmpty()) sb.append(" الاسم: " + name + ".")
        stopWork(false)
        luhnVotes.clear()
        looseVotes.clear()
        expVotes.clear()
        nameVotes.clear()
        acceptedNumber = ""
        sayResult(sb.toString())
    }

    // ================== بطاقة الرقم القومي ==================
    private fun startId() {
        if (mode != 0) stopWork(false)
        lastActivityAt = System.currentTimeMillis()
        if (!Store.hasKey("gemini")) {
            Ui.message(this, "مفتاح Gemini", "قراءة بطاقة الرقم القومي بالعربي تحتاج مفتاح Gemini. أضفه من الإعدادات أولًا.")
            return
        }
        // موافقة مرة واحدة: صورة البطاقة بتتبعت لجوجل
        val p = getSharedPreferences("card_consent", Context.MODE_PRIVATE)
        if (!p.getBoolean("id_ok", false)) {
            AlertDialog.Builder(this)
                .setTitle("إرسال صورة البطاقة")
                .setMessage("عشان أقرأ الاسم بالعربي، صورة بطاقة الرقم القومي هتتبعت لجوجل (Gemini) مرة واحدة لكل قراءة. التطبيق مش بيحفظ الصورة. موافق؟")
                .setPositiveButton("موافق") { _, _ ->
                    p.edit().putBoolean("id_ok", true).apply()
                    beginIdFlow()
                }
                .setNegativeButton("لا", null)
                .show()
            return
        }
        beginIdFlow()
    }

    private fun beginIdFlow() {
        clearResult()
        withCamera { countdown() }
    }

    private fun countdown() {
        mode = 2
        session++
        val my = session
        setWorking(true)
        say("حط بطاقة الرقم القومي قدام الكاميرا، الوش اللي فيه الاسم والرقم. هصوّر بعد خمس ثواني.")
        for (i in 1..5) {
            ui.postDelayed({
                if (!destroyed && mode == 2 && my == session) {
                    if (i < 5) {
                        beep()
                    } else {
                        capture(my)
                    }
                }
            }, 1000L * i + 4000L)
        }
    }

    private fun capture(my: Int) {
        val cam = camera
        if (cam == null || !previewing) {
            stopWork(false)
            say("الكاميرا مش شغالة. حاول تاني.")
            return
        }
        val shoot = Camera.PictureCallback { data, c ->
            try { c.startPreview() } catch (e: Exception) { }
            if (data != null && !destroyed && mode == 2 && my == session) {
                mode = 3
                say("جاري قراءة البطاقة.")
                readId(data, my)
            }
        }
        try {
            cam.autoFocus { _, c ->
                try {
                    c.takePicture(null, null, shoot)
                } catch (e: Exception) {
                    stopWork(false)
                    say("ماقدرتش أصوّر. حاول تاني.")
                }
            }
        } catch (e: Exception) {
            try {
                cam.takePicture(null, null, shoot)
            } catch (e2: Exception) {
                stopWork(false)
                say("ماقدرتش أصوّر. حاول تاني.")
            }
        }
    }

    // ننقص حجم الصورة ونحوّلها لـ base64 في الذاكرة بس
    private fun shrink(jpeg: ByteArray): String? {
        try {
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / sample > 2400) sample *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            var bmp: Bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o2) ?: return null
            val longSide = maxOf(bmp.width, bmp.height)
            if (longSide > 1600) {
                val s = 1600f / longSide.toFloat()
                val nb = Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true)
                if (nb !== bmp) bmp.recycle()
                bmp = nb
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            bmp.recycle()
            val bytes = out.toByteArray()
            return Base64.encodeToString(bytes, Base64.NO_WRAP)
        } catch (e: Throwable) {
            return null
        }
    }

    private fun readId(jpeg: ByteArray, my: Int) {
        Http.thread(ownerTag) {
            val b64 = shrink(jpeg)
            java.util.Arrays.fill(jpeg, 0.toByte())
            if (b64 == null) {
                runOnUiThread { if (!destroyed && my == session) idFail("ماقدرتش أجهّز الصورة. حاول تاني.") }
            } else if (!Net.isOnline()) {
                runOnUiThread { if (!destroyed && my == session) idFail("مفيش إنترنت دلوقتي. قراءة الرقم القومي بالعربي تحتاج إنترنت.") }
            } else {
                val r: AiResult = try {
                    Ai.askGeminiModel("", listOf(Msg("user", ID_PROMPT, listOf(b64))), { my != session || destroyed }, { })
                } catch (e: Throwable) {
                    AiResult(null, "")
                }
                runOnUiThread { if (!destroyed && my == session) onIdAnswer(r) }
            }
        }
    }

    private fun idFail(msg: String) {
        stopWork(false)
        say(msg)
    }

    private fun toAscii(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            sb.append(
                when (c) {
                    in '\u0660'..'\u0669' -> ('0' + (c - '\u0660'))
                    in '\u06F0'..'\u06F9' -> ('0' + (c - '\u06F0'))
                    else -> c
                }
            )
        }
        return sb.toString()
    }

    private fun onIdAnswer(r: AiResult) {
        val text = r.text
        if (text == null) {
            // رسالة عامة بس: ما بنعرض أي نص راجع من الخدمة عشان ما يظهرش فيه شيء من البطاقة
            val e = r.error ?: ""
            val msg = if (e.startsWith("مفتاح") || e.contains("الحصة") || e.contains("لا يوجد اتصال") || e.contains("مهلة")) e
            else "ماقدرتش أقرأ البطاقة دلوقتي. جرّب تاني بعد شوية."
            idFail(msg)
            return
        }
        val t = toAscii(text)
        if (t.contains("ليست بطاقة")) {
            idFail("مش باين في الصورة بطاقة رقم قومي. ثبّت البطاقة مسطحة قدام الكاميرا وحاول تاني.")
            return
        }
        var name = ""
        for (line in t.split("\n")) {
            val m = Regex("^\\s*الاسم\\s*[:：]\\s*(.+)$").find(line)
            if (m != null) {
                name = m.groupValues[1].trim()
                break
            }
        }
        if (name.contains("غير واضح")) name = ""
        var number = ""
        val m2 = Regex("الرقم[^0-9\\n]*([0-9][0-9 ]{9,22})").find(t)
        if (m2 != null) number = m2.groupValues[1].replace(" ", "")
        if (number.length != 14) {
            val m3 = Regex("(?<![0-9])[0-9]{14}(?![0-9])").find(t.replace(" ", ""))
            number = m3?.value ?: ""
        }
        val sb = StringBuilder()
        if (name.isNotEmpty()) sb.append("الاسم: " + name + ". ")
        if (number.length == 14) {
            sb.append("الرقم القومي: " + groups4(number) + ".")
            val bd = EgyptId.birth(number)
            val gv = EgyptId.governorate(number)
            if (bd != null) sb.append(" تاريخ الميلاد: " + bd + ".")
            if (gv != null) sb.append(" محافظة الميلاد: " + gv + ".")
            if (bd == null || gv == null) {
                sb.append(" الرقم ده شكله غير مظبوط، فراجعه أو صوّر تاني.")
            }
        } else {
            sb.append("ماقدرتش أقرأ الرقم القومي بوضوح. صوّر تاني والبطاقة مسطحة وفي ضوء كويس.")
        }
        if (name.isEmpty() && number.length != 14) {
            idFail("ماقدرتش أقرأ البطاقة. صوّر تاني والبطاقة مسطحة وفي ضوء كويس.")
            return
        }
        stopWork(false)
        sayResult(sb.toString())
    }

    companion object {
        private const val IDLE_TEXT = "اختار نوع البطاقة: بنك أو عضوية، أو الرقم القومي."
        private const val ID_PROMPT = "اقرأ بطاقة الرقم القومي المصرية الظاهرة في الصورة. اكتب سطرين بالضبط بدون أي كلام زيادة. " +
            "السطر الأول يبدأ بكلمة الاسم ثم نقطتين ثم الاسم الكامل كما هو مكتوب بالعربية على وجه البطاقة. " +
            "السطر الثاني يبدأ بكلمة الرقم ثم نقطتين ثم الرقم القومي المكوّن من أربعة عشر رقمًا، اكتبه بالأرقام الإنجليزية من 0 إلى 9 وبدون مسافات، حتى لو كان مطبوعًا بالأرقام العربية. " +
            "لو الاسم أو الرقم غير واضح اكتب بدلًا منه: غير واضح. ولا تخمّن أي رقم. " +
            "ولو الصورة ليست بطاقة رقم قومي اكتب فقط: ليست بطاقة."
    }
}
