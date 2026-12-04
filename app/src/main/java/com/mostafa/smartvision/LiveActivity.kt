package com.mostafa.smartvision

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import com.mostafa.smartvision.radio.RadioService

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
        val VOICES = listOf("Kore", "Puck", "Zephyr", "Aoede", "Charon", "Fenrir", "Leda", "Orus")
        private const val REQ_MIC = 77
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
    private lateinit var chkHalf: CheckBox
    private lateinit var btnLang: Button
    private lateinit var btnVoice: Button
    private lateinit var btnModel: Button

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        page = Page(this, "محادثة صوتية حية")
        page.text(
            "تكلّم بصوتك والذكاء الاصطناعي بيرد عليك بالصوت فورًا، وتقدر تقاطعه في نص كلامه. " +
                "زر ابدأ المحادثة في أسفل الشاشة، وتحته زر كتم الميكروفون، وتحته زر اسكت الرد. " +
                "الأفضل تلبس سماعة عشان الصدى.",
            16f
        )
        status = page.text("", 20f)
        page.section("الإعدادات")
        val defHalf = !LiveAudio(this).headsetConnected()
        val half = prefs.getInt("half", -1)
        chkHalf = page.check(
            "وقف الميكروفون وقت كلام الذكاء الاصطناعي (أحسن لو من غير سماعة)",
            if (half == -1) defHalf else half == 1
        ) { v ->
            prefs.edit().putInt("half", if (v) 1 else 0).apply()
            audio?.halfDuplex = v
        }
        btnLang = page.button("") {
            val ar = prefs.getString("lang", "ar") == "ar"
            prefs.edit().putString("lang", if (ar) "en" else "ar").apply()
            refreshSettingsButtons()
            if (wantRunning) Ui.toast(this, "التغيير هيشتغل في المحادثة الجاية")
        }
        btnVoice = page.button("") {
            Ui.choose(this, "اختار الصوت", VOICES) { i ->
                prefs.edit().putString("voice", VOICES[i]).apply()
                refreshSettingsButtons()
                if (wantRunning) Ui.toast(this, "التغيير هيشتغل في المحادثة الجاية")
            }
        }
        btnModel = page.button("") {
            val items = ArrayList<String>()
            items.add("تلقائي (الأحدث ثم الأقدم)")
            items.addAll(MODELS)
            Ui.choose(this, "اختار النموذج", items) { i ->
                prefs.edit().putString("model", if (i == 0) "auto" else MODELS[i - 1]).apply()
                refreshSettingsButtons()
                if (wantRunning) Ui.toast(this, "التغيير هيشتغل في المحادثة الجاية")
            }
        }
        refreshSettingsButtons()
        page.section("نص المحادثة")
        transcript = page.text("لسه مفيش كلام.", 17f)
        transcript.setTextIsSelectable(true)
        page.button("نسخ نص المحادثة") {
            if (lines.isEmpty()) Ui.toast(this, "مفيش نص") else Ui.copy(this, lines.joinToString("\n\n"))
        }
        btnStart = page.pinnedButton("ابدأ المحادثة") { onStartPressed() }
        btnStart.textSize = 22f
        btnStart.minHeight = (96 * resources.displayMetrics.density).toInt()
        btnMute = page.pinnedButton("كتم الميكروفون") { onMutePressed() }
        btnQuiet = page.pinnedButton("اسكت الرد الحالي") { onQuietPressed() }
        page.bottomButton("رجوع") {
            if (wantRunning) stopAll("", LiveAudio.TONE_STOP)
            finish()
        }
        setState(S_IDLE, null, false)
        btnStart.postDelayed({
            btnStart.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }, 600)
    }

    // ---------- الإعدادات ----------

    private fun refreshSettingsButtons() {
        val ar = prefs.getString("lang", "ar") == "ar"
        btnLang.text = "اللغة: " + (if (ar) "عربي مصري" else "English") + " (اضغط للتغيير)"
        btnVoice.text = "الصوت: " + (prefs.getString("voice", "Kore") ?: "Kore") + " (اضغط للاختيار)"
        val m = prefs.getString("model", "auto") ?: "auto"
        btnModel.text = "النموذج: " + (if (m == "auto" || !MODELS.contains(m)) "تلقائي" else m) + " (اضغط للاختيار)"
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
                "لو مش متأكد من حاجة قول إنك مش متأكد وماتخمّنش. مفيش صورة ولا كاميرا في المحادثة دي، فماتدّعيش إنك شايف حاجة. " +
                "لو المستخدم قاطعك سيبه يتكلم."
        } else {
            "You are a friendly voice assistant talking with a blind person. Answer in short, clear sentences with no symbols or long lists. " +
                "If you are not sure, say so and do not guess. There is no camera or image in this conversation, so never claim to see anything. " +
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

    // ---------- الجلسة ----------

    private fun beginSession() {
        Speaker.stop()
        stopRadioIfRunning()
        val a = LiveAudio(this)
        val hv = prefs.getInt("half", -1)
        if (hv == -1) chkHalf.isChecked = !a.headsetConnected()
        a.halfDuplex = chkHalf.isChecked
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
        if (wantRunning) stopAll("المحادثة وقفت لأن الشاشة اتقفلت أو التطبيق راح للخلفية.", LiveAudio.TONE_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        if (wantRunning) stopAll("", LiveAudio.TONE_NONE)
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
