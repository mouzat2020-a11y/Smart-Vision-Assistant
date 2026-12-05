package com.mostafa.smartvision

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.Camera
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import org.json.JSONObject

// ================== البحث عن اسم المنتج في Open Food Facts ==================
// قاعدة بيانات مفتوحة بترخيص ODbL. بنسأل عن منتج واحد في كل مرة، ومش بنحفظ أي حاجة من قاعدتهم على الجهاز.
object BarcodeLookup {
    // حالة: 1 لقينا الاسم، 0 المنتج مش في القاعدة أو من غير اسم، -1 مفيش إنترنت، -2 اتلغى، -3 الخدمة مش متاحة
    class Result(val state: Int, val name: String, val brand: String, val quantity: String)

    // الاسم الصحيح للتطبيق في ترويسة User-Agent زي ما تطلب Open Food Facts: اسم التطبيق/الإصدار (وسيلة تواصل)
    private const val UA = "SmartVisionAssistant/0.1 (Android; +https://github.com/mouzat2020-a11y/Smart-Vision-Assistant)"
    private const val BASE = "https://world.openfoodfacts.org/api/v3/product/"
    @Volatile private var lastAt = 0L

    // لازم الباركود يكون أرقام بس. UPC-A (12 رقم) بنزوّد له صفر في الأول عشان يبقى 13 رقم
    fun normalize(code: String): String {
        return if (code.length == 12) "0" + code else code
    }

    // يتنفذ في خيط خلفي (مش الخيط الرئيسي)
    fun lookup(code: String): Result {
        // حد Open Food Facts: 15 طلب في الدقيقة للمستخدم، فبنفصل بين الطلبات 4 ثواني على الأقل
        val wait = 4000L - (System.currentTimeMillis() - lastAt)
        if (wait > 0) {
            try { Thread.sleep(wait) } catch (e: InterruptedException) { return Result(-2, "", "", "") }
        }
        lastAt = System.currentTimeMillis()
        val url = BASE + normalize(code) + "?fields=product_name,product_name_ar,generic_name,brands,quantity"
        val r = Http.get(url, mapOf("User-Agent" to UA, "Accept" to "application/json"), 15000)
        if (r.code == -2) return Result(-2, "", "", "")
        if (r.code == -1) {
            return if (r.body == "offline") Result(-1, "", "", "") else Result(-3, "", "", "")
        }
        if (r.code == 404) return Result(0, "", "", "")
        if (r.code !in 200..299) return Result(-3, "", "", "")
        try {
            val o = JSONObject(r.body)
            val p = o.optJSONObject("product") ?: return Result(0, "", "", "")
            var name = p.optString("product_name_ar", "").trim()
            if (name.isEmpty()) name = p.optString("product_name", "").trim()
            if (name.isEmpty()) name = p.optString("generic_name", "").trim()
            if (name.isEmpty()) return Result(0, "", "", "")
            val brand = p.optString("brands", "").split(",")[0].trim()
            val qty = p.optString("quantity", "").trim()
            return Result(1, name.take(150), brand.take(80), qty.take(40))
        } catch (e: Exception) {
            return Result(-3, "", "", "")
        }
    }
}

// ================== شاشة قارئ الباركود ==================
// كاميرا داخلية بتدوّر على الباركود لوحدها باستمرار، وبتقرأه بصوت التطبيق. القراءة بدون إنترنت (ML Kit مدمج في التطبيق).
// الاسم بيتدوّر عليه من الإنترنت بس لو الباركود EAN-13 أو UPC أو EAN-8.
class BarcodeActivity : Activity(), SurfaceHolder.Callback {
    private val ownerTag = "barcode" + System.identityHashCode(this)
    private val ui = Handler(Looper.getMainLooper())
    private var destroyed = false

    private var camera: Camera? = null
    private var surfaceHolder: SurfaceHolder? = null
    private var surfaceReady = false
    private var permOk = false
    private var previewing = false
    private var announcedReady = false
    private var cameraWanted = true
    private var hasFlash = false
    private var torchWanted = false
    private var camId = -1
    private val reqPerm = 52

    private var frameRequested = false
    private var frameW = 0
    private var frameH = 0
    private var frameRotation = 90

    private var scanner: BarcodeScanner? = null

    // منع تكرار نفس الباركود: بعد ما نقراه ما نقراهوش تاني إلا بعد ما تشيله من قدام الكاميرا شوية
    private var currentValue = ""
    private var waitingClear = false
    private var clearCount = 0

    // آخر نتيجة (للتكرار والنسخ)
    private var lastFull = ""
    private var lastRaw = ""
    private var lookupGen = 0

    // توفير البطارية والتلميحات
    private var lastActivityAt = System.currentTimeMillis()
    private var lastSeenAt = System.currentTimeMillis()
    private var hintCount = 0
    private var idleScheduled = false

    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private lateinit var surface: SurfaceView
    private lateinit var flashBtn: Button
    private lateinit var camBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Speaker.init(this)
        try {
            scanner = BarcodeScanning.getClient(
                BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build()
            )
        } catch (e: Throwable) {
            scanner = null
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
        title.text = "قارئ الباركود"
        title.textSize = 22f
        title.gravity = android.view.Gravity.CENTER
        title.setPadding(pad, pad, pad, pad)
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true)
        content.addView(title, LinearLayout.LayoutParams(-1, -2))

        status = TextView(this)
        status.textSize = 18f
        status.setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
        status.text = "جاري تجهيز الكاميرا."
        content.addView(status, LinearLayout.LayoutParams(-1, -2))

        surface = SurfaceView(this)
        surface.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        content.addView(surface, LinearLayout.LayoutParams(-1, (240 * density).toInt()))

        addButton("كرر آخر نتيجة", 20f) { repeatLast() }
        addButton("انسخ الباركود", 17f) { copyLast() }
        flashBtn = addButton("تشغيل الفلاش", 17f) { toggleFlash() }
        camBtn = addButton("إيقاف الكاميرا", 17f) { toggleCamera() }

        val attr = TextView(this)
        attr.text = "أسماء المنتجات من Open Food Facts، قاعدة بيانات مفتوحة بترخيص ODbL. بيانات تطوعية وممكن تكون ناقصة أو غلط."
        attr.textSize = 14f
        attr.setPadding(pad / 2, pad, pad / 2, pad)
        content.addView(attr, LinearLayout.LayoutParams(-1, -2))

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
                say("لم يتم السماح باستخدام الكاميرا. من غير الكاميرا مش هقدر أقرأ الباركود.", false)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (cameraWanted && permOk && surfaceReady) openCamera()
    }

    override fun onPause() {
        releaseCamera()
        Speaker.stop()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        lookupGen++
        Http.cancelOwner(ownerTag)
        ui.removeCallbacksAndMessages(null)
        try { scanner?.close() } catch (e: Throwable) { }
        scanner = null
        Speaker.stop()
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
    private fun say(msg: String, touchIt: Boolean) {
        if (touchIt) lastActivityAt = System.currentTimeMillis()
        status.text = msg
        Speaker.speak(msg)
    }

    // ---------------- الأزرار ----------------
    private fun repeatLast() {
        lastActivityAt = System.currentTimeMillis()
        if (lastFull.isEmpty()) {
            say("لسه ماقرأتش أي باركود. وجّه الكاميرا للباركود.", true)
            return
        }
        status.text = lastFull.take(1500)
        Speaker.speak(lastFull.take(1500))
    }

    private fun copyLast() {
        lastActivityAt = System.currentTimeMillis()
        if (lastRaw.isEmpty()) {
            say("لسه ماقرأتش أي باركود عشان أنسخه.", true)
            return
        }
        Ui.copy(this, lastRaw)
        Speaker.speak("تم نسخ الباركود")
    }

    private fun updateCamButton() {
        camBtn.text = if (cameraWanted) "إيقاف الكاميرا" else "تشغيل الكاميرا"
        camBtn.contentDescription = if (cameraWanted) "الكاميرا شغالة. اضغط لإيقافها" else "الكاميرا متوقفة. اضغط لتشغيلها"
    }

    private fun updateFlashButton() {
        flashBtn.text = if (torchWanted) "إطفاء الفلاش" else "تشغيل الفلاش"
        flashBtn.contentDescription = if (torchWanted) "الفلاش شغال. اضغط لإطفائه" else "الفلاش متوقف. اضغط لتشغيله"
    }

    private fun toggleFlash() {
        lastActivityAt = System.currentTimeMillis()
        if (camera == null || !previewing) {
            say("شغّل الكاميرا الأول.", true)
            return
        }
        if (!hasFlash) {
            say("الجهاز ده مفيهوش فلاش.", true)
            return
        }
        torchWanted = !torchWanted
        applyTorch()
        updateFlashButton()
        Speaker.speak(if (torchWanted) "الفلاش اشتغل" else "الفلاش اتطفى")
    }

    private fun toggleCamera() {
        lastActivityAt = System.currentTimeMillis()
        if (cameraWanted) {
            cameraWanted = false
            releaseCamera()
            updateCamButton()
            say("تم إيقاف الكاميرا.", true)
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
        status.text = "جاري تشغيل الكاميرا."
        if (surfaceReady) openCamera()
    }

    // ---------------- الكاميرا ----------------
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
                cameraWanted = false
                updateCamButton()
                say("لا توجد كاميرا في هذا الجهاز.", false)
                return
            }
            camera = Camera.open(camId)
            startPreview(surface.width, surface.height)
        } catch (e: Exception) {
            releaseCamera()
            cameraWanted = false
            updateCamButton()
            say("تعذر فتح الكاميرا. ممكن تكون مستخدمة في تطبيق تاني.", false)
        }
    }

    private fun releaseCamera() {
        try { camera?.setOneShotPreviewCallback(null) } catch (e: Exception) { }
        try { camera?.stopPreview() } catch (e: Exception) { }
        try { camera?.release() } catch (e: Exception) { }
        camera = null
        previewing = false
        announcedReady = false
        frameRequested = false
        hasFlash = false
        updateFlashButton()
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
            // دقة عالية نسبيًا عشان الخطوط الرفيعة في الباركود تبان
            val ps = bestSize(params.supportedPreviewSizes, vw, vh, 1920)
            params.setPreviewSize(ps.width, ps.height)
            params.previewFormat = ImageFormat.NV21
            frameW = ps.width
            frameH = ps.height
            frameRotation = imageRotation()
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
            updateFlashButton()
            lastSeenAt = System.currentTimeMillis()
            lastActivityAt = lastSeenAt
            if (!announcedReady) {
                announcedReady = true
                say("الكاميرا جاهزة. وجّه الكاميرا للباركود على بعد حوالي عشرين سنتيمتر، وهقرأه لوحدي.", false)
                hintCount = 0
                ui.postDelayed({ hintCheck() }, 12000L)
            }
            scheduleIdleCheck()
            requestFrame()
        } catch (e: Exception) {
            releaseCamera()
            cameraWanted = false
            updateCamButton()
            say("تعذر تشغيل المعاينة.", false)
        }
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

    // ---------------- تلميحات وتوفير البطارية ----------------
    // لو بقالنا فترة ما لقيناش باركود نلمّح مرتين بس، بجملة قصيرة
    private fun hintCheck() {
        if (destroyed || camera == null || !previewing) return
        val now = System.currentTimeMillis()
        if (now - lastSeenAt >= 11000L && hintCount < 2) {
            hintCount++
            say("لسه مش لاقي باركود. قرّب العلبة أو بعّدها شوية، وقلّبها ببطء، وجرّب الفلاش لو المكان ضلمة.", false)
        }
        if (hintCount < 2) ui.postDelayed({ hintCheck() }, 12000L)
    }

    private fun scheduleIdleCheck() {
        if (idleScheduled) return
        idleScheduled = true
        ui.postDelayed({ idleCheck() }, 15000L)
    }

    private fun idleCheck() {
        idleScheduled = false
        if (destroyed || camera == null) return
        if (System.currentTimeMillis() - lastActivityAt >= 120000L) {
            cameraWanted = false
            releaseCamera()
            updateCamButton()
            say("الكاميرا اتقفلت لتوفير البطارية. اضغط تشغيل الكاميرا لما تحتاجها.", false)
            return
        }
        scheduleIdleCheck()
    }

    // ---------------- تحليل الإطارات ----------------
    private fun requestFrame() {
        val cam = camera ?: return
        if (frameRequested || !previewing || destroyed || isFinishing) return
        frameRequested = true
        try {
            cam.setOneShotPreviewCallback(Camera.PreviewCallback { data, _ -> onFrame(data) })
        } catch (e: Exception) {
            frameRequested = false
        }
    }

    private fun onFrame(data: ByteArray?) {
        val sc = scanner
        if (data == null || sc == null || !previewing || destroyed || isFinishing) {
            frameRequested = false
            return
        }
        try {
            val img = InputImage.fromByteArray(data, frameW, frameH, frameRotation, InputImage.IMAGE_FORMAT_NV21)
            sc.process(img)
                .addOnSuccessListener { list -> handleFrame(list) }
                .addOnFailureListener { handleFrame(emptyList()) }
        } catch (e: Throwable) {
            frameRequested = false
        }
    }

    private fun handleFrame(list: List<Barcode>) {
        frameRequested = false
        if (destroyed || isFinishing) return
        var found: Barcode? = null
        for (b in list) {
            val v = b.rawValue
            if (v != null && v.isNotEmpty()) {
                found = b
                break
            }
        }
        if (found != null) {
            val v = found.rawValue ?: ""
            val now = System.currentTimeMillis()
            lastSeenAt = now
            lastActivityAt = now
            hintCount = 0
            clearCount = 0
            if (!waitingClear || v != currentValue) {
                currentValue = v
                waitingClear = true
                announce(found)
            }
        } else {
            clearCount++
            if (waitingClear && clearCount >= 8) {
                waitingClear = false
                currentValue = ""
            }
        }
        // لو بقالنا فترة مش لاقيين حاجة، نبطّأ الإطارات للنص لتوفير البطارية
        val gap = if (System.currentTimeMillis() - lastActivityAt > 8000L) 300L else 150L
        ui.postDelayed({ requestFrame() }, gap)
    }

    // ---------------- نطق النتيجة ----------------
    // الأرقام واحد واحد، وكل ثلاثة أرقام بينهم وقفة صغيرة، عشان تتسمع بوضوح
    private fun digitsSpoken(code: String): String {
        val sb = StringBuilder()
        for (i in code.indices) {
            if (i > 0) sb.append(if (i % 3 == 0) "، " else " ")
            sb.append(code[i])
        }
        return sb.toString()
    }

    private fun allDigits(s: String): Boolean {
        if (s.isEmpty()) return false
        for (c in s) if (c !in '0'..'9') return false
        return true
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 120)
            ui.postDelayed({ try { tg.release() } catch (e: Exception) { } }, 400L)
        } catch (e: Throwable) { }
    }

    private fun shorten(s: String, max: Int): String {
        val t = s.trim()
        return if (t.length <= max) t else t.take(max) + "... والنص أطول من كده. اضغط كرر آخر نتيجة تسمعه كامل."
    }

    private fun hostOf(url: String): String {
        return try {
            Uri.parse(url).host ?: url
        } catch (e: Exception) {
            url
        }
    }

    private fun announce(b: Barcode) {
        val raw = b.rawValue ?: return
        lookupGen++
        val gen = lookupGen
        beep()
        lastRaw = raw
        val fmt = b.format
        val isProduct = allDigits(raw) && ((fmt == Barcode.FORMAT_EAN_13 && raw.length == 13) ||
            (fmt == Barcode.FORMAT_UPC_A && raw.length == 12) ||
            (fmt == Barcode.FORMAT_EAN_8 && raw.length == 8))
        val isIsbn = fmt == Barcode.FORMAT_EAN_13 && (raw.startsWith("978") || raw.startsWith("979"))

        if (isProduct && !isIsbn) {
            val msg = "باركود منتج. الرقم: " + digitsSpoken(raw)
            lastFull = msg
            say(msg, true)
            startLookup(raw, gen, msg)
            return
        }
        if (isIsbn) {
            val msg = "ده رقم كتاب. الرقم: " + digitsSpoken(raw)
            lastFull = msg
            say(msg, true)
            return
        }
        if (fmt == Barcode.FORMAT_UPC_E && allDigits(raw)) {
            val msg = "باركود منتج قصير. الرقم: " + digitsSpoken(raw) + ". النوع ده مقدرش أدور على اسمه."
            lastFull = msg
            say(msg, true)
            return
        }
        if (fmt == Barcode.FORMAT_QR_CODE || fmt == Barcode.FORMAT_AZTEC || fmt == Barcode.FORMAT_DATA_MATRIX) {
            val kind = if (fmt == Barcode.FORMAT_QR_CODE) "رمز كيو آر" else "رمز مربع"
            var full: String
            var short: String
            if (b.valueType == Barcode.TYPE_URL && b.url?.url != null) {
                val u = b.url?.url ?: raw
                full = kind + " فيه رابط: " + u
                short = kind + " فيه رابط لموقع " + hostOf(u) + "."
            } else if (b.valueType == Barcode.TYPE_WIFI && b.wifi?.ssid != null) {
                full = kind + " لشبكة واي فاي اسمها " + (b.wifi?.ssid ?: "")
                short = full
            } else {
                full = kind + ". المحتوى: " + raw
                short = kind + ". المحتوى: " + shorten(raw, 150)
            }
            lastFull = full
            say(short, true)
            return
        }
        val digits = allDigits(raw)
        val msg = "باركود. المحتوى: " + (if (digits) digitsSpoken(raw) else shorten(raw, 150))
        lastFull = "باركود. المحتوى: " + (if (digits) digitsSpoken(raw) else raw)
        say(msg, true)
    }

    // ---------------- اسم المنتج ----------------
    private fun startLookup(code: String, gen: Int, base: String) {
        Http.thread(ownerTag) {
            val r = try {
                BarcodeLookup.lookup(code)
            } catch (e: Throwable) {
                BarcodeLookup.Result(-3, "", "", "")
            }
            runOnUiThread { if (!destroyed && gen == lookupGen) onLookup(r, base, gen) }
        }
    }

    private fun onLookup(r: BarcodeLookup.Result, base: String, gen: Int) {
        if (r.state == -2) return
        val extra: String
        if (r.state == 1) {
            val sb = StringBuilder("الاسم حسب Open Food Facts: " + r.name)
            if (r.brand.isNotEmpty()) sb.append("، الماركة: " + r.brand)
            if (r.quantity.isNotEmpty()) sb.append("، الكمية: " + r.quantity)
            extra = sb.toString()
        } else if (r.state == 0) {
            extra = "ماقدرتش ألاقي اسم المنتج ده في قاعدة Open Food Facts. المنتجات المصرية ناقصة فيها كتير."
        } else if (r.state == -1) {
            extra = "مفيش إنترنت دلوقتي، فماقدرتش أدور على اسم المنتج."
        } else {
            extra = "خدمة أسماء المنتجات مش متاحة دلوقتي، فماقدرتش أجيب الاسم."
        }
        lastFull = base + ". " + extra
        status.text = base + "\n" + extra
        ui.postDelayed({ speakAfter(extra, gen, 0) }, 700L)
    }

    // ننتظر لحد ما نطق الرقم يخلص، عشان الاسم ما يقطعوش في النص
    private fun speakAfter(msg: String, gen: Int, tries: Int) {
        if (destroyed || gen != lookupGen) return
        if (Speaker.isSpeaking() && tries < 40) {
            ui.postDelayed({ speakAfter(msg, gen, tries + 1) }, 300L)
        } else {
            Speaker.speak(msg)
        }
    }
}
