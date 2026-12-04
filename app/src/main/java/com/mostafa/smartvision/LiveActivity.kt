package com.mostafa.smartvision

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import com.mostafa.smartvision.radio.RadioService
import java.io.File

// المحادثة الصوتية الحية مع Gemini: تتكلم فيرد عليك بالصوت فورًا، وتقدر تقاطعه.
// الاتصال في LiveClient، والميكروفون والسماعة في LiveAudio، وهنا ربط الشاشة والحالات.
class LiveActivity : Activity() {

    private class Attempt(val model: String, val withLang: Boolean)

    companion object {
        // من الأحدث للأقدم. لو نموذج رفضته الخدمة بنجرب اللي بعده تلقائيًا
        val MODELS = listOf(
            "gemini-4-live",
            "gemini-3.8-live",
            "gemini-3.1-flash-live-preview",
            "gemini-2.5-flash-native-audio-preview-12-2025"
        )
        const val HELP_TEXT = "تكلّم بصوتك والذكاء الاصطناعي بيرد عليك بالصوت فورًا، وتقدر تقاطعه في نص كلامه. " +
                "زر ابدأ المحادثة في أسفل الشاشة، وتحته زر كتم الميكروفون، وتحته زر اسكت الرد، وتحته زر شوف اللي قدامي، وتحته زر أوصف ما أمامي للوصف المستمر، وتحتهم زر المزيد فيه الإعدادات ونص المحادثة. " +
                "الأفضل تلبس سماعة عشان الصدى."
        val VOICES = listOf("Kore", "Puck", "Zephyr", "Aoede", "Charon", "Fenrir", "Leda", "Orus")
        private const val REQ_MIC = 77
        private const val REQ_CAM = 78
        private const val REQ_SHOT = 88
        private const val REQ_CAM2 = 79
        private const val S_IDLE = 0
        private const val S_CONNECTING = 1
        private const val S_LISTENING = 2
        private const val S_THINKING = 3
        private const val S_SPEAKING = 4
        private const val S_RECONNECTING = 5
        private const val S_ERROR = 6
    }

    private val h = Handler(Looper.getMainLooper())
    private lateinit var page: Page
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var btnStart: Button
    private lateinit var btnMute: Button
    private lateinit var btnQuiet: Button
    private lateinit var btnSee: Button
    private lateinit var btnWatch: Button
    private var liveCam: LiveCamera? = null
    private var contWanted = false
    private var focusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var halfOn = false
    private lateinit var btnMore: Button
    private val ctrls = ArrayList<Button>()

    private val prefs by lazy { getSharedPreferences("live_voice", MODE_PRIVATE) }

    private var audio: LiveAudio? = null
    @Volatile private var client: LiveClient? = null
    private var state = S_IDLE
    private var wantRunning = false
    private var curGen = 0
    private var reconToken = 0
    private var everReady = false
    private var greeted = false
    private var ignoreAudio = false
    private var resumeHandle = ""
    private var reconnects = 0
    private var netTries = 0
    private var attempts: List<Attempt> = emptyList()
    private var attemptIdx = 0
    private var lastInputAt = 0L
    private val lines = ArrayList<String>()
    private var lastRole = 0
    private var cameraOpen = false
    private var lastImageAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        page = Page(this, "محادثة صوتية حية")
        status = page.text("", 20f)
        transcript = TextView(this)
        transcript.text = "لسه مفيش كلام."
        val defHalf = !LiveAudio(this).headsetConnected()
        val half = prefs.getInt("half", -1)
        halfOn = if (half == -1) defHalf else half == 1
        btnStart = page.pinnedButton("ابدأ المحادثة") { onStartPressed() }
        btnStart.textSize = 22f
        btnStart.minHeight = (96 * resources.displayMetrics.density).toInt()
        btnMute = page.pinnedButton("كتم الميكروفون") { onMutePressed() }
        btnQuiet = page.pinnedButton("اسكت الرد الحالي") { onQuietPressed() }
        btnSee = page.pinnedButton("شوف اللي قدامي") { onSeePressed() }
        btnWatch = page.pinnedButton("أوصف ما أمامي: متوقف") { onWatchPressed() }
        btnWatch.contentDescription = "أوصف ما أمامي. زر تشغيل وإيقاف. بيشغّل الكاميرا وتفضل توصفلك اللي قدامك. حالته دلوقتي متوقف."
        btnSee.contentDescription = "شوف اللي قدامي. بيصوّر صورة واحدة ويقولك إيه اللي قدامك. المحادثة لازم تكون شغالة."
        btnMore = page.bottomButton("المزيد: الإعدادات ونص المحادثة وشرح الشاشة") { onMorePressed() }
        page.bottomButton("رجوع") {
            if (wantRunning) stopAll("", LiveAudio.TONE_STOP)
            finish()
        }
        setState(S_IDLE, null, false)
        ctrls.addAll(listOf(btnStart, btnMute, btnQuiet, btnSee, btnWatch, btnMore))
        for (k in ctrls.indices) {
            ctrls[k].accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun sendAccessibilityEvent(host: View, eventType: Int) {
                    if (eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
                        prefs.edit().putInt("last_ctl", k).apply()
                    }
                    super.sendAccessibilityEvent(host, eventType)
                }
            }
        }
        focusControl(prefs.getInt("last_ctl", 0), 700)
    }

    // ---------- الإعدادات ----------

    // ---------- المزيد (الإعدادات ونص المحادثة والشرح) ----------

    private fun focusControl(i: Int, delay: Long) {
        val t = ctrls.getOrNull(i) ?: ctrls.getOrNull(0) ?: return
        t.postDelayed({
            if (t.isAttachedToWindow) t.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }, delay)
    }

    private fun onMorePressed() {
        Ui.choose(this, "المزيد", listOf("الإعدادات", "نص المحادثة", "شرح الشاشة")) { i ->
            when (i) {
                0 -> showSettings()
                1 -> showTranscript()
                else -> Ui.message(this, "شرح الشاشة", HELP_TEXT)
            }
        }
    }

    private fun showTranscript() {
        if (lines.isEmpty()) {
            Ui.message(this, "نص المحادثة", "لسه مفيش كلام.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("نص المحادثة")
            .setMessage(lines.joinToString("\n\n"))
            .setPositiveButton("نسخ") { _, _ -> Ui.copy(this, lines.joinToString("\n\n")) }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showSettings() {
        val ar = prefs.getString("lang", "ar") == "ar"
        val m = prefs.getString("model", "auto") ?: "auto"
        val items = listOf(
            "وقف الميكروفون وقت كلام الذكاء الاصطناعي: " + (if (halfOn) "شغال" else "متوقف"),
            "اللغة: " + (if (ar) "عربي مصري" else "English"),
            "الصوت: " + (prefs.getString("voice", "Kore") ?: "Kore"),
            "النموذج: " + (if (m == "auto" || !MODELS.contains(m)) "تلقائي" else m)
        )
        Ui.choose(this, "الإعدادات", items) { i ->
            when (i) {
                0 -> {
                    halfOn = !halfOn
                    prefs.edit().putInt("half", if (halfOn) 1 else 0).apply()
                    audio?.halfDuplex = halfOn
                    Ui.toast(this, "وقف الميكروفون وقت كلام الذكاء الاصطناعي: " + (if (halfOn) "شغال" else "متوقف"))
                }
                1 -> {
                    prefs.edit().putString("lang", if (ar) "en" else "ar").apply()
                    Ui.toast(this, "اللغة: " + (if (ar) "English" else "عربي مصري") + ". هتشتغل في المحادثة الجاية")
                }
                2 -> Ui.choose(this, "اختار الصوت", VOICES) { v ->
                    prefs.edit().putString("voice", VOICES[v]).apply()
                    Ui.toast(this, "الصوت: " + VOICES[v] + ". هيشتغل في المحادثة الجاية")
                }
                else -> {
                    val ms = ArrayList<String>()
                    ms.add("تلقائي (الأحدث ثم الأقدم)")
                    ms.addAll(MODELS)
                    Ui.choose(this, "اختار النموذج", ms) { v ->
                        prefs.edit().putString("model", if (v == 0) "auto" else MODELS[v - 1]).apply()
                        Ui.toast(this, "تم اختيار النموذج. هيشتغل في المحادثة الجاية")
                    }
                }
            }
        }
    }

    private fun langOk(model: String): Boolean {
        return model == "gemini-4-live" || model == "gemini-3.8-live"
    }

    private fun buildAttempts(): List<Attempt> {
        val sel = prefs.getString("model", "auto") ?: "auto"
        val models = if (sel == "auto" || !MODELS.contains(sel)) MODELS else listOf(sel)
        val list = ArrayList<Attempt>()
        for (m in models) {
            if (langOk(m)) list.add(Attempt(m, true))
            list.add(Attempt(m, false))
        }
        val ok = prefs.getString("ok", "") ?: ""
        val idx = list.indexOfFirst { (it.model + "|" + it.withLang) == ok }
        if (idx > 0) {
            val a = list.removeAt(idx)
            list.add(0, a)
        }
        return list
    }

    private fun systemText(): String {
        return if (prefs.getString("lang", "ar") == "ar") {
            "إنت مساعد صوتي ودود بيتكلم مع شخص كفيف بالعامية المصرية. جاوب بجمل قصيرة وواضحة، من غير رموز ولا قوايم طويلة. " +
                "لو مش متأكد من حاجة قول إنك مش متأكد وماتخمّنش. إنت مش شايف حاجة غير لما المستخدم يبعتلك صورة بزر شوف اللي قدامي أو يشغّل أوصف ما أمامي، فماتدّعيش إنك شايف حاجة قبل كده. " +
                "لما توصلك صورة: صفها بجمل قصيرة، أهم حاجة الأول، وقول مكان كل حاجة (يمين، شمال، قدام، فوق، تحت) وماتقدّرش مسافات بالمتر. " +
                "لو الصورة مش واضحة، أو مهزوزة، أو غامقة، أو الحاجة مقصوصة، قوله بالظبط يحرك الموبايل إزاي: يبعده شوية، يقرّبه، يرفعه، يوطّيه، يلف يمين أو شمال، أو يشغّل الفلاش، وبعدين يضغط شوف اللي قدامي تاني. " +
                "في الوصف المستمر بتوصلك صورة تقريبًا كل ثانية: اتكلم بس لما يتغير حاجة مهمة، وماتكررش اللي قلته، وخليك مختصر. " +
                "لو المستخدم قاطعك سيبه يتكلم."
        } else {
            "You are a friendly voice assistant talking with a blind person. Answer in short, clear sentences with no symbols or long lists. " +
                "If you are not sure, say so and do not guess. You see nothing unless the user sends a picture with the See button or turns on continuous description, so never claim to see anything before that. " +
                "When a picture arrives: describe it in short sentences, most important first, and say where things are (left, right, ahead, up, down); do not estimate distances in meters. " +
                "If the picture is unclear, shaky, dark or cropped, tell the user exactly how to move the phone: move it back a little, closer, up, down, turn left or right, or turn on the flash, then press the See button again. " +
                "In continuous mode you get a new picture about every second: speak only when something important changes, never repeat what you already said, and keep it short. " +
                "If the user interrupts you, stop and listen."
        }
    }

    // ---------- الأزرار ----------

    private fun onStartPressed() {
        if (wantRunning) {
            stopAll("انتهت المحادثة", LiveAudio.TONE_STOP)
            return
        }
        if (Store.key("gemini").isEmpty()) {
            Ui.message(this, "مفتاح Gemini", "المحادثة الحية بتحتاج مفتاح Gemini. أضفه من الإعدادات الأول.")
            return
        }
        if (!prefs.getBoolean("consent", false)) {
            AlertDialog.Builder(this)
                .setTitle("قبل ما نبدأ")
                .setMessage(
                    "المحادثة الحية بتبعت صوتك من الميكروفون لخدمة Gemini بتاعة جوجل عن طريق مفتاحك. " +
                        "على الخطة المجانية جوجل ممكن تستخدم الكلام ده لتحسين منتجاتها. " +
                        "ولو استخدمت زر شوف اللي قدامي، الصورة كمان بتتبعت لجوجل. " +
                        "التطبيق نفسه مش بيحفظ تسجيلات، ونص المحادثة بيتمسح لما تقفل الشاشة. " +
                        "محتاجين إذن الميكروفون. تلبس سماعة أحسن عشان الصدى."
                )
                .setPositiveButton("موافق وابدأ") { _, _ ->
                    prefs.edit().putBoolean("consent", true).apply()
                    askMicThenStart()
                }
                .setNegativeButton("لا", null)
                .show()
            return
        }
        askMicThenStart()
    }

    private fun askMicThenStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            beginSession()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAM2) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startContinuous()
            } else {
                Ui.message(this, "إذن الكاميرا", "من غير إذن الكاميرا زر أوصف ما أمامي مش هيشتغل. افتح إعدادات الهاتف، ثم التطبيقات، ثم المساعد البصري الذكي، ثم الأذونات، ثم الكاميرا، واختار سماح. المحادثة الصوتية لسه شغالة.")
            }
            return
        }
        if (requestCode == REQ_CAM) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                launchCamera()
            } else {
                Ui.message(
                    this,
                    "إذن الكاميرا",
                    "من غير إذن الكاميرا زر شوف اللي قدامي مش هيشتغل. افتح إعدادات الهاتف، ثم التطبيقات، ثم المساعد البصري الذكي، ثم الأذونات، ثم الكاميرا، واختار سماح. المحادثة الصوتية لسه شغالة."
                )
            }
            return
        }
        if (requestCode != REQ_MIC) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            beginSession()
        } else {
            Ui.message(
                this,
                "إذن الميكروفون",
                "من غير إذن الميكروفون المحادثة مش هتشتغل. افتح إعدادات الهاتف، ثم التطبيقات، ثم المساعد البصري الذكي، ثم الأذونات، وفعّل الميكروفون."
            )
        }
    }

    private fun onMutePressed() {
        val a = audio
        if (a == null || !wantRunning) {
            Ui.toast(this, "ابدأ المحادثة الأول")
            return
        }
        a.micMuted = !a.micMuted
        btnMute.text = if (a.micMuted) "إلغاء كتم الميكروفون" else "كتم الميكروفون"
        setState(state, if (a.micMuted) "الميكروفون مكتوم" else null, true)
    }

    private fun onQuietPressed() {
        val a = audio
        if (a == null || !wantRunning) {
            Ui.toast(this, "ابدأ المحادثة الأول")
            return
        }
        a.clearPlayback()
        ignoreAudio = true
        if (state == S_SPEAKING) setState(S_LISTENING, null, false)
    }

    // ---------- أوصف ما أمامي (وصف مستمر، صورة كل ثانية) ----------

    private fun onWatchPressed() {
        if (liveCam != null) {
            stopContinuous("الوصف المستمر متوقف. المحادثة الصوتية شغالة زي ما هي.")
            return
        }
        val c = client
        if (!wantRunning) {
            Ui.message(this, "المحادثة الحية", "ابدأ المحادثة الأول: اضغط زر ابدأ المحادثة، وبعد ما يقول جاهز اضغط أوصف ما أمامي.")
            return
        }
        if (c == null || !c.isReady) {
            Ui.message(this, "المحادثة الحية", "استنى لحد ما يقول جاهز، وبعدها اضغط أوصف ما أمامي.")
            return
        }
        val firstCam = !prefs.getBoolean("consent_cam", false)
        val firstWarn = !prefs.getBoolean("warn_cont", false)
        if (firstCam || firstWarn) {
            AlertDialog.Builder(this)
                .setTitle("وصف مستمر بالكاميرا")
                .setMessage(
                    "تنبيه مرة واحدة: الكاميرا هتفضل شغالة وتبعت صورة كل ثانية لخدمة Gemini بتاعة جوجل، وده بيستهلك إنترنت أكتر، وبيقصّر عمر المحادثة وممكن تقف أسرع. " +
                        "على الخطة المجانية جوجل ممكن تستخدم الصور لتحسين منتجاتها. التطبيق مش بيحفظ الصور. " +
                        "بعد موافق، الهاتف هيسألك على إذن الكاميرا: اضغط سماح. تقدر توقفها في أي وقت بنفس الزر."
                )
                .setPositiveButton("موافق") { _, _ ->
                    prefs.edit().putBoolean("consent_cam", true).putBoolean("warn_cont", true).apply()
                    askCameraThenWatch()
                }
                .setNegativeButton("لا", null)
                .show()
            return
        }
        askCameraThenWatch()
    }

    private fun askCameraThenWatch() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startContinuous()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAM2)
        }
    }

    private fun startContinuous() {
        val c = client
        if (!wantRunning || c == null || !c.isReady || liveCam != null) return
        val cam = LiveCamera(
            { b64 ->
                val cc = client
                if (wantRunning && cc != null && cc.isReady && liveCam != null) cc.sendImage(b64)
            },
            { }
        )
        if (!cam.start()) {
            Ui.message(this, "الكاميرا", "تعذر تشغيل الكاميرا. يمكن تطبيق تاني بيستخدمها. المحادثة الصوتية لسه شغالة.")
            return
        }
        liveCam = cam
        contWanted = true
        // لو حصل اتصال بالهاتف أو تطبيق تاني خد الصوت، نوقف الكاميرا
        val fl = AudioManager.OnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                h.post { if (liveCam != null) stopContinuous("الوصف المستمر اتوقف لأن في مكالمة أو تطبيق تاني خد الصوت.") }
            }
        }
        focusListener = fl
        try {
            @Suppress("DEPRECATION")
            (getSystemService(AUDIO_SERVICE) as AudioManager).requestAudioFocus(fl, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        } catch (e: Exception) {
        }
        btnWatch.text = "أوصف ما أمامي: شغال"
        btnWatch.contentDescription = "أوصف ما أمامي. زر تشغيل وإيقاف. حالته دلوقتي شغال. اضغط عشان توقفه."
        announce("الوصف المستمر شغال")
        val ar = prefs.getString("lang", "ar") == "ar"
        c.sendText(if (ar) "شغّلت الكاميرا. هيجيلك صورة كل ثانية. وصفلي اللي قدامي مرة، وبعدها قولي بس لما يتغير حاجة مهمة."
        else "I turned the camera on. You will get a picture every second. Describe what is ahead once, then only tell me when something important changes.")
    }

    private fun stopContinuous(msg: String) {
        val cam = liveCam
        liveCam = null
        contWanted = false
        cam?.stop()
        try {
            val fl = focusListener
            if (fl != null) {
                @Suppress("DEPRECATION")
                (getSystemService(AUDIO_SERVICE) as AudioManager).abandonAudioFocus(fl)
            }
        } catch (e: Exception) {
        }
        focusListener = null
        btnWatch.text = "أوصف ما أمامي: متوقف"
        btnWatch.contentDescription = "أوصف ما أمامي. زر تشغيل وإيقاف. بيشغّل الكاميرا وتفضل توصفلك اللي قدامك. حالته دلوقتي متوقف."
        if (cam != null && msg.isNotEmpty()) announce(msg)
    }

    private fun announce(t: String) {
        status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        status.text = t
        status.announceForAccessibility(t)
    }

    // ---------- شوف اللي قدامي (صورة واحدة لكل ضغطة) ----------

    private fun onSeePressed() {
        val c = client
        if (!wantRunning) {
            Ui.message(this, "المحادثة الحية", "ابدأ المحادثة الأول: اضغط زر ابدأ المحادثة، وبعد ما يقول جاهز اضغط شوف اللي قدامي.")
            return
        }
        if (c == null || !c.isReady) {
            Ui.message(this, "المحادثة الحية", "استنى لحد ما يقول جاهز، وبعدها اضغط شوف اللي قدامي.")
            return
        }
        if (!prefs.getBoolean("consent_cam", false)) {
            AlertDialog.Builder(this)
                .setTitle("صورة للذكاء الاصطناعي")
                .setMessage(
                    "زر شوف اللي قدامي بيصوّر صورة واحدة كل ضغطة ويبعتها لخدمة Gemini بتاعة جوجل عشان يوصفلك اللي قدامك. " +
                        "على الخطة المجانية جوجل ممكن تستخدم الصورة لتحسين منتجاتها. " +
                        "التطبيق مش بيحفظ الصورة، وبيمسحها بعد الإرسال. " +
                        "بعد ما تضغط موافق، الهاتف هيسألك على إذن الكاميرا: اضغط سماح."
                )
                .setPositiveButton("موافق") { _, _ ->
                    prefs.edit().putBoolean("consent_cam", true).apply()
                    askCameraThenOpen()
                }
                .setNegativeButton("لا", null)
                .show()
            return
        }
        askCameraThenOpen()
    }

    private fun askCameraThenOpen() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAM)
        }
    }

    // نفس كاميرا التطبيق (CameraActivity). المحادثة والميكروفون يفضلوا شغالين وقت الكاميرا
    private fun launchCamera() {
        if (!wantRunning) return
        if (liveCam != null) stopContinuous("الوصف المستمر اتوقف عشان تصوّر صورة.")
        cameraOpen = true
        try {
            startActivityForResult(Intent(this, CameraActivity::class.java), REQ_SHOT)
        } catch (e: Exception) {
            cameraOpen = false
            Ui.message(this, "الكاميرا", "تعذر فتح الكاميرا. المحادثة الصوتية لسه شغالة.")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SHOT) return
        cameraOpen = false
        focusControl(3, 500)
        if (resultCode == RESULT_OK) {
            val path = data?.getStringExtra("path")
            if (path == null) {
                Ui.toast(this, "لم تصل صورة")
            } else {
                sendPicture(path)
            }
        } else if (resultCode == RESULT_FIRST_USER) {
            Ui.message(this, "الكاميرا", (data?.getStringExtra("reason") ?: "تعذر تشغيل الكاميرا") + ". المحادثة الصوتية لسه شغالة، وتقدر تضغط شوف اللي قدامي تاني.")
        } else {
            Ui.toast(this, "اتلغى التصوير")
        }
    }

    // الصورة بتتصغّر وتتحوّل JPEG بنفس دالة التطبيق، وبتتبعت صورة واحدة بس، وبعدها طلب الوصف بنص
    private fun sendPicture(path: String) {
        val now = System.currentTimeMillis()
        if (now - lastImageAt < 3000) {
            try { File(path).delete() } catch (e: Exception) { }
            Ui.toast(this, "استنى ثواني قبل الصورة الجاية")
            return
        }
        lastImageAt = now
        val ownerGen = curGen
        Ui.toast(this, "جاري إرسال الصورة")
        kotlin.concurrent.thread {
            var b64: String? = null
            try {
                b64 = Img.loadB64(this, Uri.fromFile(File(path)), 1024)
            } catch (e: Throwable) {
            }
            try { File(path).delete() } catch (e: Exception) { }
            h.post {
                val c = client
                if (!wantRunning || ownerGen != curGen || c == null || !c.isReady) {
                    Ui.message(this, "الصورة", "المحادثة اتقطعت قبل ما الصورة تتبعت. ابدأ المحادثة وجرّب تاني.")
                } else if (b64 == null) {
                    Ui.message(this, "الصورة", "تعذر تجهيز الصورة. جرّب تاني.")
                } else {
                    audio?.clearPlayback()
                    ignoreAudio = false
                    c.sendImage(b64)
                    lines.add("(تم إرسال صورة)")
                    lastRole = 0
                    transcript.text = lines.joinToString("\n\n")
                    val ar = prefs.getString("lang", "ar") == "ar"
                    val ask = if (ar) "دي صورة من الكاميرا اللي قدامي. وصفلي اللي فيها بسرعة، ولو مش واضحة قولي أحرك الموبايل إزاي."
                    else "This is a picture from the camera in front of me. Describe it quickly, and if it is unclear tell me how to move the phone."
                    // نستنى شوية عشان الصورة توصل قبل الطلب (الترتيب بين الصوت والصورة والنص مش مضمون)
                    h.postDelayed({
                        val c2 = client
                        if (wantRunning && ownerGen == curGen && c2 != null && c2.isReady) c2.sendText(ask)
                    }, 700)
                }
            }
        }
    }

    // ---------- الجلسة ----------

    private fun beginSession() {
        Speaker.stop()
        stopRadioIfRunning()
        val a = LiveAudio(this)
        val hv = prefs.getInt("half", -1)
        if (hv == -1) halfOn = !a.headsetConnected()
        a.halfDuplex = halfOn
        val err = a.start(
            { pcm -> client?.sendAudio(pcm) },
            { h.post { if (wantRunning) stopAll("المحادثة اتقطعت لأن تطبيق تاني (مكالمة غالبًا) أخذ الصوت.", LiveAudio.TONE_STOP) } },
            { m -> h.post { if (wantRunning) fail(m) } }
        )
        if (err != null) {
            Ui.message(this, "المحادثة الحية", err)
            return
        }
        audio = a
        wantRunning = true
        everReady = false
        greeted = false
        ignoreAudio = false
        resumeHandle = ""
        reconnects = 0
        netTries = 0
        lines.clear()
        lastRole = 0
        transcript.text = "لسه مفيش كلام."
        btnMute.text = "كتم الميكروفون"
        btnStart.text = "إنهاء المحادثة"
        attempts = buildAttempts()
        attemptIdx = 0
        connect()
    }

    private fun connect() {
        if (!wantRunning) return
        val a = attempts[attemptIdx]
        val gen = ++curGen
        val ar = prefs.getString("lang", "ar") == "ar"
        val greeting = if (greeted) "" else if (ar) "سلّم عليّا بجملة قصيرة جدًا وقولي إنك جاهز." else "Greet me in one very short sentence and say you are ready."
        val cfg = LiveClient.Config(
            a.model,
            prefs.getString("voice", "Kore") ?: "Kore",
            if (ar) "ar-EG" else "en-US",
            a.withLang,
            systemText(),
            resumeHandle,
            if (resumeHandle.isEmpty()) greeting else ""
        )
        val c = LiveClient(Store.key("gemini"), cfg, Cb(gen))
        client = c
        if (everReady) setState(S_RECONNECTING, null, false) else setState(S_CONNECTING, null, true)
        c.connect()
    }

    private inner class Cb(val gen: Int) : LiveClient.Callback {
        private fun ui(block: () -> Unit) {
            h.post { if (gen == curGen && wantRunning) block() }
        }

        override fun onReady() = ui {
            everReady = true
            reconnects = 0
            netTries = 0
            ignoreAudio = false
            val a = attempts[attemptIdx]
            prefs.edit().putString("ok", a.model + "|" + a.withLang).apply()
            if (!greeted) {
                greeted = true
                audio?.tone(LiveAudio.TONE_READY)
                setState(S_LISTENING, "جاهز. اتكلم", true)
            } else {
                setState(S_LISTENING, null, false)
            }
        }

        override fun onAudio(pcm: ByteArray) = ui {
            if (!ignoreAudio) {
                audio?.enqueue(pcm)
                if (state != S_SPEAKING) setState(S_SPEAKING, null, false)
            }
        }

        override fun onInterrupted() = ui {
            audio?.clearPlayback()
            ignoreAudio = false
            setState(S_LISTENING, null, false)
        }

        override fun onTurnComplete() = ui {
            ignoreAudio = false
            if (state == S_SPEAKING || state == S_THINKING) setState(S_LISTENING, null, false)
        }

        override fun onInputText(t: String) = ui {
            addText(1, t)
            val stamp = System.currentTimeMillis()
            lastInputAt = stamp
            h.postDelayed({
                if (wantRunning && state == S_LISTENING && lastInputAt == stamp) setState(S_THINKING, null, false)
            }, 1500)
        }

        override fun onOutputText(t: String) = ui { addText(2, t) }

        override fun onResumeHandle(hd: String) = ui { resumeHandle = hd }

        override fun onGoAway() = ui { lost(0, "", 0, true) }

        override fun onClosed(code: Int, reason: String) = ui { lost(code, reason, 0, false) }

        override fun onFailure(httpCode: Int, msg: String) = ui { lost(0, msg, httpCode, false) }
    }

    // حصل انقطاع أو رفض. planned = إشعار من الخدمة بإعادة اتصال قريبة (مش خطأ)
    private fun lost(code: Int, reason: String, http: Int, planned: Boolean) {
        curGen++
        client?.close()
        client = null
        if (!everReady) {
            if (http == 400 || http == 401 || http == 403) {
                fail("مفتاح Gemini مرفوض. اتأكد منه في الإعدادات.")
                return
            }
            if (http == 429) {
                fail("وصلت للحد المجاني لوقت قصير. استنى شوية وجرّب تاني.")
                return
            }
            if (http != 0 || reason.endsWith("Exception")) {
                netTries++
                if (netTries > 2) {
                    fail("مفيش اتصال بالإنترنت، أو الشبكة ضعيفة.")
                    return
                }
                val tok = ++reconToken
                h.postDelayed({ if (wantRunning && tok == reconToken) connect() }, 1000L * netTries)
                return
            }
            if (attemptIdx + 1 < attempts.size) {
                attemptIdx++
                connect()
                return
            }
            val r = if (reason.length > 100) reason.substring(0, 100) else reason
            fail("الخدمة رفضت الاتصال. " + r)
            return
        }
        if (!planned) reconnects++
        if (reconnects > 5) {
            fail("الاتصال اتقطع ومرجعش.")
            return
        }
        setState(S_RECONNECTING, null, !planned && reconnects == 1)
        val tok = ++reconToken
        h.postDelayed({ if (wantRunning && tok == reconToken) connect() }, if (planned) 100L else 800L * reconnects)
    }

    private fun fail(msg: String) {
        stopAll(msg, LiveAudio.TONE_ERROR)
        setState(S_ERROR, msg, true)
    }

    private fun stopAll(msg: String, tone: Int) {
        if (liveCam != null) stopContinuous("")
        wantRunning = false
        curGen++
        reconToken++
        client?.close()
        client = null
        audio?.shutdown(tone)
        audio = null
        btnStart.text = "ابدأ المحادثة"
        btnMute.text = "كتم الميكروفون"
        setState(S_IDLE, if (msg.isEmpty()) null else msg, msg.isNotEmpty())
    }

    // ---------- العرض ----------

    private fun setState(s: Int, msg: String?, announce: Boolean) {
        state = s
        val txt = msg ?: when (s) {
            S_IDLE -> "واقفة. اضغط ابدأ المحادثة."
            S_CONNECTING -> "بيتصل..."
            S_LISTENING -> "بسمعك، اتكلم."
            S_THINKING -> "بيفكر..."
            S_SPEAKING -> "بيرد عليك."
            S_RECONNECTING -> "الاتصال اتقطع، بيحاول يرجع..."
            else -> "حصلت مشكلة."
        }
        status.accessibilityLiveRegion = if (announce) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
        status.text = txt
    }

    private fun addText(role: Int, t: String) {
        if (lines.isNotEmpty() && lastRole == role) {
            lines[lines.size - 1] = lines[lines.size - 1] + t
        } else {
            lines.add((if (role == 1) "أنت: " else "الذكاء الاصطناعي: ") + t.trimStart())
            lastRole = role
        }
        while (lines.size > 80) lines.removeAt(0)
        transcript.text = lines.joinToString("\n\n")
    }

    // ---------- الراديو ----------

    // لو الراديو شغال نوقفه وقت المحادثة. بنربط بالخدمة بدون ما ننشئها لو مش شغالة
    private fun stopRadioIfRunning() {
        try {
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    try {
                        (service as? RadioService.LocalBinder)?.getService()?.stopPlayback()
                    } catch (e: Exception) {
                    }
                    try { unbindService(this) } catch (e: Exception) { }
                }

                override fun onServiceDisconnected(name: ComponentName?) {}
            }
            val i = Intent(this, RadioService::class.java)
            i.action = RadioService.ACTION_LOCAL_BIND
            if (!bindService(i, conn, 0)) {
                try { unbindService(conn) } catch (e: Exception) { }
            }
        } catch (e: Exception) {
        }
    }

    // ---------- دورة الحياة ----------

    override fun onStop() {
        if (liveCam != null) stopContinuous("")
        if (wantRunning && !cameraOpen) stopAll("المحادثة وقفت لأن الشاشة اتقفلت أو التطبيق راح للخلفية.", LiveAudio.TONE_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        if (liveCam != null) stopContinuous("")
        if (wantRunning) stopAll("", LiveAudio.TONE_NONE)
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
