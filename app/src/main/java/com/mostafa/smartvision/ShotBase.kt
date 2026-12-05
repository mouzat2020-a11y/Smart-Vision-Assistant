package com.mostafa.smartvision

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.Camera
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// ================== شاشة تصوير مشتركة ==================
// كل الأدوات اللي بتصوّر صورة واحدة بتستخدم الشاشة دي: كاميرا واحدة، تصوير بعد عد تنازلي
// بالصوت، والكاميرا بتتقفل أول ما نسيب الشاشة أو تسيب إيدينا فترة، عشان البطارية.
abstract class ShotBase : Activity(), SurfaceHolder.Callback {
    protected val ui = Handler(Looper.getMainLooper())
    protected val ownerTag = "shot" + System.identityHashCode(this)
    protected var destroyed = false

    protected lateinit var status: TextView
    protected lateinit var content: LinearLayout
    protected lateinit var surface: SurfaceView
    protected lateinit var shotBtn: Button
    protected lateinit var flashBtn: Button

    private var camera: Camera? = null
    private var holder: SurfaceHolder? = null
    private var surfaceReady = false
    private var permOk = false
    private var previewing = false
    private var camId = -1
    private var hasFlash = false
    private var torchWanted = false
    private var busy = false
    private var cameraWanted = true
    private var pendingShot = false
    private var idleScheduled = false
    private var lastActivityAt = System.currentTimeMillis()
    private var tone: ToneGenerator? = null
    private val reqPerm = 71

    // اللي كل شاشة بتحدده
    protected abstract fun screenTitle(): String
    protected abstract fun startText(): String
    protected abstract fun shotLabel(): String
    protected open fun shotPrompt(): String = "هصوّر بعد خمس ثواني. ثبّت الموبايل."
    protected open fun surfaceHeightDp(): Int = 200
    protected open fun secureScreen(): Boolean = false
    protected abstract fun onPhoto(jpeg: ByteArray)

    // الصورة وصلت (JPEG في الذاكرة بس، مش بتتحفظ). الشاشة تخلص شغلها وتنادي setBusy(false)
    protected open fun buildExtra() {}
    protected open fun onScreenPause() {}
    protected open fun onScreenDestroy() {}

    protected fun setBusy(b: Boolean) {
        busy = b
        shotBtn.isEnabled = !b
    }

    protected fun setShotLabel(s: String) {
        shotBtn.text = s
        shotBtn.contentDescription = s
    }

    protected fun setStatus(msg: String) {
        status.text = msg
    }

    protected fun say(msg: String) {
        status.text = msg
        Speaker.speak(msg)
    }

    protected fun addButton(parent: LinearLayout, label: String, size: Float, action: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.textSize = size
        b.isAllCaps = false
        b.setOnClickListener { action() }
        parent.addView(b, LinearLayout.LayoutParams(-1, -2))
        return b
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (secureScreen()) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        Store.init(this)
        Speaker.init(this)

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
        title.text = screenTitle()
        title.textSize = 22f
        title.gravity = android.view.Gravity.CENTER
        title.setPadding(pad, pad, pad, pad)
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true)
        content.addView(title, LinearLayout.LayoutParams(-1, -2))

        status = TextView(this)
        status.textSize = 18f
        status.setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
        status.text = startText()
        content.addView(status, LinearLayout.LayoutParams(-1, -2))

        surface = SurfaceView(this)
        surface.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        content.addView(surface, LinearLayout.LayoutParams(-1, (surfaceHeightDp() * density).toInt()))

        shotBtn = addButton(content, shotLabel(), 20f) { onShotPressed() }
        shotBtn.contentDescription = shotLabel()
        flashBtn = addButton(content, "تشغيل الفلاش", 17f) { toggleFlash() }
        updateFlashButton()
        buildExtra()
        addButton(content, "رجوع", 16f) { finish() }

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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != reqPerm) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            permOk = true
            setStatus(startText())
            if (surfaceReady && cameraWanted) openCamera()
        } else {
            say("من غير إذن الكاميرا مش هقدر أشوف حاجة. تقدر تسمح بالكاميرا من إعدادات التطبيق في الهاتف.")
        }
    }

    // ---------------- دورة الحياة ----------------
    override fun onResume() {
        super.onResume()
        if (cameraWanted && permOk && surfaceReady) openCamera()
    }

    override fun onPause() {
        onScreenPause()
        releaseCamera()
        busy = false
        shotBtn.isEnabled = true
        pendingShot = false
        ui.removeCallbacksAndMessages(null)
        try { tone?.release() } catch (e: Exception) { }
        tone = null
        Speaker.stop()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        onScreenDestroy()
        Http.cancelOwner(ownerTag)
        ui.removeCallbacksAndMessages(null)
        releaseCamera()
        try { tone?.release() } catch (e: Exception) { }
        tone = null
        Speaker.stop()
        super.onDestroy()
    }

    override fun surfaceCreated(h: SurfaceHolder) {
        holder = h
        surfaceReady = true
        if (permOk && cameraWanted) openCamera()
    }

    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (camera != null) startPreview(width, height)
    }

    override fun surfaceDestroyed(h: SurfaceHolder) {
        surfaceReady = false
        releaseCamera()
    }

    // ---------------- زر التصوير ----------------
    private fun onShotPressed() {
        lastActivityAt = System.currentTimeMillis()
        if (busy) return
        if (camera == null || !previewing) {
            pendingShot = true
            cameraWanted = true
            say("بجهز الكاميرا. هصوّر بعد خمس ثواني.")
            if (permOk && surfaceReady) openCamera()
            return
        }
        startCountdown()
    }

    private fun startCountdown() {
        busy = true
        shotBtn.isEnabled = false
        say(shotPrompt())
        for (i in 1..4) ui.postDelayed({ if (!destroyed) beep() }, 1000L * i + 1000L)
        ui.postDelayed({ if (!destroyed) capture() }, 6000L)
    }

    private fun capture() {
        val cam = camera
        if (cam == null || !previewing) {
            setBusy(false)
            say("الكاميرا مش شغالة دلوقتي. اضغط الزر تاني.")
            return
        }
        val shoot = Camera.PictureCallback { data, c ->
            try { c.startPreview() } catch (e: Exception) { }
            lastActivityAt = System.currentTimeMillis()
            if (data != null && !destroyed) {
                onPhoto(data)
            } else {
                setBusy(false)
                say("ماقدرتش أصوّر. جرّب تاني.")
            }
        }
        val fail = {
            setBusy(false)
            say("ماقدرتش أصوّر. جرّب تاني.")
        }
        try {
            cam.autoFocus { _, c ->
                try {
                    c.takePicture(null, null, shoot)
                } catch (e: Exception) {
                    fail()
                }
            }
        } catch (e: Exception) {
            try {
                cam.takePicture(null, null, shoot)
            } catch (e2: Exception) {
                fail()
            }
        }
    }

    private fun beep() {
        try {
            val tg = tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 70).also { tone = it }
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 110)
        } catch (e: Throwable) { }
    }

    // ---------------- الكاميرا ----------------
    private fun openCamera() {
        if (camera != null) return
        try {
            camId = findBackCam()
            if (camId < 0) {
                cameraWanted = false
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

    private fun releaseCamera() {
        try { camera?.setOneShotPreviewCallback(null) } catch (e: Exception) { }
        try { camera?.stopPreview() } catch (e: Exception) { }
        try { camera?.release() } catch (e: Exception) { }
        camera = null
        previewing = false
        hasFlash = false
        torchWanted = false
        flashBtn.text = "تشغيل الفلاش"
        flashBtn.contentDescription = "الفلاش متوقف. اضغط لتشغيله"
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

    private fun startPreview(vw: Int, vh: Int) {
        val cam = camera ?: return
        val h = holder ?: return
        try {
            if (previewing) {
                cam.stopPreview()
                previewing = false
            }
            val params = cam.parameters
            val ps = bestSize(params.supportedPreviewSizes, vw, vh, 1920)
            params.setPreviewSize(ps.width, ps.height)
            params.previewFormat = ImageFormat.NV21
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
            cam.setPreviewDisplay(h)
            cam.startPreview()
            previewing = true
            applyTorch()
            updateFlashButton()
            lastActivityAt = System.currentTimeMillis()
            scheduleIdleCheck()
            if (pendingShot) {
                pendingShot = false
                startCountdown()
            }
        } catch (e: Exception) {
            releaseCamera()
            say("تعذر تشغيل الكاميرا. جرّب تقفل التطبيق وتفتحه تاني.")
        }
    }

    private fun updateFlashButton() {
        flashBtn.text = if (torchWanted) "إطفاء الفلاش" else "تشغيل الفلاش"
        flashBtn.contentDescription = if (torchWanted) "الفلاش شغال. اضغط لإطفائه" else "الفلاش متوقف. اضغط لتشغيله"
    }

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
        updateFlashButton()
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

    // ---------------- توفير البطارية ----------------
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
            say("الكاميرا اتقفلت لتوفير البطارية. اضغط " + shotLabel() + " لما تحتاجها.")
            return
        }
        scheduleIdleCheck()
    }
}
