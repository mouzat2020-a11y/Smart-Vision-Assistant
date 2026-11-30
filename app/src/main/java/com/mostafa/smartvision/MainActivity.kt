package com.mostafa.smartvision

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.mostafa.smartvision.radio.RadioService
import com.mostafa.smartvision.radio.RadioStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : Activity() {
    private lateinit var page: Page
    private val tabButtons = ArrayList<Button>()
    private val tabNames = listOf("الصور", "المساعدات والكتابة", "الصوت", "الأخبار", "الراديو والقنوات", "الفيديو")

    private val imageTools = listOf(
        Pair("currency", "التعرف على العملات الورقية"),
        Pair("ocr", "قراءة النصوص من صورة (OCR)"),
        Pair("color", "التعرف على الألوان"),
        Pair("objects", "التعرف على الأشياء والمنتجات"),
        Pair("captcha", "قراءة الكابتشا (صورة التحقق)"),
        Pair("people", "وصف الأشخاص في الصورة"),
        Pair("nature", "التعرف على النباتات والحيوانات والفواكه"),
        Pair("subtitle", "قراءة الترجمة الظاهرة على فيديو مصوّر"),
        Pair("translate", "ترجمة النص الموجود داخل صورة")
    )

    // أيقونة لكل تبويب (الصور، المساعدات والكتابة، الصوت، الأخبار، الراديو، الفيديو)
    private val tabIcons = listOf(R.drawable.tab_images, R.drawable.tab_help, R.drawable.tab_audio, R.drawable.tab_news, R.drawable.tab_radio, R.drawable.tab_video)

    private val dailyTools = listOf(
        Pair("find", "ابحث عن شيء في المكان"),
        Pair("medicine", "اقرأ عبوة دواء أو منتج صحي"),
        Pair("document", "اقرأ مستندًا أو فاتورة أو خطابًا"),
        Pair("signs", "اقرأ اللافتات وأرقام الغرف والأبواب"),
        Pair("clothing", "تعرّف على الملابس والألوان واقترح تنسيقًا"),
        Pair("shopping", "اقرأ أسعار المنتجات وقارن الظاهر"),
        Pair("appliance", "تعرّف على الأجهزة ولوحات الأزرار"),
        Pair("seating", "ابحث عن الكراسي والمقاعد")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        // نغمة قصيرة عند فتح التطبيق من أيقونته فقط (لا عند الرجوع للرئيسية من داخل التطبيق ولا عند تدوير الشاشة)
        if (savedInstanceState == null && intent != null && Intent.ACTION_MAIN == intent.action && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            Chime.play()
        }
        Speaker.init(this)
        build()
        handleShare(intent)
        if (savedInstanceState == null && !Store.hasAny()) {
            Ui.message(this, "مرحبًا بك", "لتبدأ، افتح الإعدادات وأضف مفتاح API لمزود واحد على الأقل: Gemini أو Groq. المفاتيح تُحفظ مشفّرة على جهازك.")
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) handleShare(intent)
    }

    private fun build() {
        page = Page(this, "المساعد البصري الذكي")
        // التبويبات في صفين ثابتين (3 في كل صف) من غير تمرير، عشان قارئ الشاشة يشوف كل التبويبات دايمًا بنفس الترتيب
        val rows = listOf(LinearLayout(this), LinearLayout(this))
        for (r in rows) {
            r.orientation = LinearLayout.HORIZONTAL
            r.layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        for (i in tabNames.indices) {
            val b = Button(this)
            b.text = tabNames[i]
            b.isAllCaps = false
            b.textSize = 14f
            // الأيقونة فوق اسم التبويب للعين فقط، والنص والوصف الصوتي زي ما هم
            val icon = resources.getDrawable(tabIcons[i], theme)
            val sz = (28 * resources.displayMetrics.density).toInt()
            icon.setBounds(0, 0, sz, sz)
            b.setCompoundDrawablesRelative(null, icon, null, null)
            b.compoundDrawablePadding = (4 * resources.displayMetrics.density).toInt()
            b.setOnClickListener { showTab(i) }
            rows[i / 3].addView(b, LinearLayout.LayoutParams(0, -2, 1f))
            tabButtons.add(b)
        }
        page.bottom.addView(rows[0])
        page.bottom.addView(rows[1])

        // أزرار الراديو: إيقاف/تشغيل، إيقاف مؤقت/استئناف، مؤقت النوم (فوق أزرار التبويبات)
        radioBar = LinearLayout(this)
        radioBar.orientation = LinearLayout.VERTICAL
        radioBar.layoutDirection = View.LAYOUT_DIRECTION_RTL
        radioBar.visibility = View.GONE
        radioStatus = TextView(this)
        radioStatus.textSize = 16f
        radioStatus.setPadding(8, 8, 8, 8)
        radioStatus.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        radioBar.addView(radioStatus)
        val radioRow = LinearLayout(this)
        radioRow.orientation = LinearLayout.HORIZONTAL
        radioRow.layoutDirection = View.LAYOUT_DIRECTION_RTL
        btnRadioStop = Button(this)
        btnRadioStop.text = "تشغيل"
        btnRadioStop.isAllCaps = false
        btnRadioStop.setOnClickListener { radioToggleStop() }
        radioRow.addView(btnRadioStop, LinearLayout.LayoutParams(0, -2, 1f))
        btnRadioPause = Button(this)
        btnRadioPause.text = "إيقاف مؤقت"
        btnRadioPause.isAllCaps = false
        btnRadioPause.setOnClickListener { radioPauseResume() }
        radioRow.addView(btnRadioPause, LinearLayout.LayoutParams(0, -2, 1f))
        radioBar.addView(radioRow)
        val radioRow2 = LinearLayout(this)
        radioRow2.orientation = LinearLayout.HORIZONTAL
        radioRow2.layoutDirection = View.LAYOUT_DIRECTION_RTL
        btnRadioRecord = Button(this)
        btnRadioRecord.text = "تسجيل"
        btnRadioRecord.isAllCaps = false
        btnRadioRecord.setOnClickListener { radioToggleRecord() }
        radioRow2.addView(btnRadioRecord, LinearLayout.LayoutParams(0, -2, 1f))
        btnRadioSleep = Button(this)
        btnRadioSleep.text = "مؤقت النوم"
        btnRadioSleep.isAllCaps = false
        btnRadioSleep.setOnClickListener { showRadioSleepDialog() }
        radioRow2.addView(btnRadioSleep, LinearLayout.LayoutParams(0, -2, 1f))
        radioBar.addView(radioRow2)

        page.bottomButton("الإعدادات") { startActivity(Intent(this, SettingsActivity::class.java)) }
        // شريط الراديو في آخر الشاشة، فوق أزرار الرئيسية والنظرة العامة والرجوع
        page.bottom.addView(radioBar)
        showTab(0)
    }

    private var curTab = -1

    // ---------- أزرار تحكم الراديو (ثابتة في آخر الشاشة، فوق أزرار النظام) ----------
    private lateinit var radioBar: LinearLayout
    private lateinit var radioStatus: TextView
    private lateinit var btnRadioStop: Button
    private lateinit var btnRadioPause: Button
    private lateinit var btnRadioRecord: Button
    private lateinit var btnRadioSleep: Button
    private var radioSrv: RadioService? = null
    private var radioBound = false
    private var radioActive = false
    private var lastRadioMsg = ""
    private var pendingRadioAction: (() -> Unit)? = null
    private var radioJob: Job? = null
    private val radioScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val radioConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val b = service as? RadioService.LocalBinder ?: return
            radioSrv = b.getService()
            radioBound = true
            observeRadio()
            val pending = pendingRadioAction
            pendingRadioAction = null
            pending?.invoke()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            radioSrv = null
            radioBound = false
        }
    }

    private fun bindRadio(create: Boolean) {
        if (radioBound) return
        val i = Intent(this, RadioService::class.java).apply { action = RadioService.ACTION_LOCAL_BIND }
        val ok = bindService(i, radioConn, if (create) Context.BIND_AUTO_CREATE else 0)
        if (!ok) {
            try {
                unbindService(radioConn)
            } catch (e: Exception) {
            }
        }
    }

    private fun unbindRadio() {
        radioJob?.cancel()
        radioJob = null
        if (radioBound) {
            try {
                unbindService(radioConn)
            } catch (e: Exception) {
            }
        }
        radioBound = false
        radioSrv = null
    }

    override fun onStart() {
        super.onStart()
        bindRadio(false)
    }

    override fun onStop() {
        unbindRadio()
        super.onStop()
    }

    override fun onDestroy() {
        radioScope.cancel()
        super.onDestroy()
    }

    private fun observeRadio() {
        val s = radioSrv ?: return
        radioJob?.cancel()
        radioJob = radioScope.launch {
            s.playbackState.collectLatest { st ->
                radioActive = st.isPlaying || st.isPaused || st.isBuffering
                btnRadioStop.text = if (radioActive) "إيقاف" else "تشغيل"
                btnRadioPause.text = if (st.isPaused) "استئناف" else "إيقاف مؤقت"
                btnRadioRecord.text = if (st.isRecording) "إيقاف التسجيل" else "تسجيل"
                btnRadioSleep.text = if (st.sleepRemainingMin > 0) "مؤقت النوم: باقي " + st.sleepRemainingMin + " د" else "مؤقت النوم"
                if (st.statusMessage != lastRadioMsg) {
                    lastRadioMsg = st.statusMessage
                    radioStatus.text = st.statusMessage
                }
                updateRadioBar()
            }
        }
    }

    // الشريط بيظهر في تبويب الراديو، وفي أي تبويب تاني لو الراديو شغّال
    private fun updateRadioBar() {
        radioBar.visibility = if (curTab == 4 || radioActive) View.VISIBLE else View.GONE
    }

    private fun withRadio(action: (RadioService) -> Unit) {
        val s = radioSrv
        if (s != null) {
            action(s)
            return
        }
        pendingRadioAction = { radioSrv?.let(action) }
        startService(Intent(this, RadioService::class.java))
        bindRadio(true)
    }

    private fun radioToggleStop() {
        val s = radioSrv
        val st = s?.playbackState?.value
        val active = st != null && (st.isPlaying || st.isPaused || st.isBuffering)
        if (s != null && active) {
            s.stopPlayback()
            return
        }
        val last = RadioStore(this).getLastStation()
        if (last == null) {
            radioStatus.text = "اختار محطة من الأقسام الأول"
            return
        }
        withRadio { it.setQueueAndPlay(listOf(last), 0) }
    }

    private fun radioToggleRecord() {
        val s = radioSrv
        if (s == null || s.playbackState.value.isPlaying.not() && s.playbackState.value.isRecording.not()) {
            radioStatus.text = "شغّل محطة الأول وبعدين ابدأ التسجيل"
            return
        }
        s.toggleRecording()
    }

    private fun radioPauseResume() {
        val s = radioSrv
        val st = s?.playbackState?.value
        if (s != null && st != null && (st.isPlaying || st.isPaused)) s.togglePlayPause() else radioStatus.text = "مفيش بث شغّال دلوقتي"
    }

    private fun showRadioSleepDialog() {
        val labels = arrayOf("15 دقيقة", "30 دقيقة", "45 دقيقة", "60 دقيقة", "90 دقيقة", "إلغاء المؤقت", "وقت مخصص بالدقايق")
        val mins = intArrayOf(15, 30, 45, 60, 90, 0, -1)
        AlertDialog.Builder(this)
            .setTitle("مؤقت النوم")
            .setItems(labels) { _, i ->
                if (mins[i] == -1) showRadioCustomSleepDialog() else withRadio { it.setSleepTimer(mins[i]) }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showRadioCustomSleepDialog() {
        val input = EditText(this)
        input.hint = "عدد الدقايق"
        input.contentDescription = "اكتب عدد الدقايق قبل ما الراديو يقف لوحده"
        input.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        AlertDialog.Builder(this)
            .setTitle("مؤقت النوم بوقت مخصص")
            .setView(input)
            .setPositiveButton("ضبط") { _, _ ->
                val m = input.text.toString().trim().toIntOrNull()
                if (m == null || m < 1 || m > 720) {
                    radioStatus.text = "اكتب رقم من 1 لـ 720 دقيقة"
                } else {
                    withRadio { it.setSleepTimer(m) }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showTab(i: Int) {
        // نغمة إخبارية لما ننتقل لتبويب الأخبار (مش كل مرة بنضغط عليه وإحنا فيه)
        if (i == 3 && curTab != 3) NewsJingle.play()
        if (i == 4 && curTab != 4) RadioJingle.play()
        curTab = i
        updateRadioBar()
        for (k in tabButtons.indices) {
            val sel = (k == i)
            tabButtons[k].isSelected = sel
            tabButtons[k].contentDescription = "تبويب " + tabNames[k] + (if (sel) "، التبويب الحالي" else "")
            tabButtons[k].alpha = if (sel) 1.0f else 0.65f
        }
        page.content.removeAllViews()
        if (i == 0) {
            page.section("وصف الصور")
            page.button("وصف صورة من المعرض") { launch("describe", "gallery") }
            page.button("وصف المشهد بالكاميرا") { launch("describe", "camera") }
            page.section("أدوات الصور المتخصصة")
            for (t in imageTools) {
                page.button(t.second) { launch(t.first, "") }
            }
            page.button("الدردشة مع صورة (اسأل عن صورة)") { launch("chat", "") }
        } else if (i == 1) {
            page.section("المستندات")
            page.button("قراءة ملف PDF") { openPdfReader() }
            page.section("مساعدات الحياة اليومية")
            for (t in dailyTools) {
                page.button(t.second) { launch(t.first, "") }
            }
            page.section("الكتابة والترجمة والأسئلة")
            page.button("الكتابة بالذكاء الاصطناعي") { launch("write", "") }
            page.button("ترجمة نص") { launch("translate_text", "") }
            page.button("اسأل الذكاء الاصطناعي") { launch("ask", "") }
        } else if (i == 2) {
            page.section("الصوت")
            page.button("تحويل النص إلى صوت") { startActivity(Intent(this, TtsActivity::class.java)) }
        } else if (i == 3) {
            page.section("الأخبار (" + (NewsData.NAMES[NewsData.activeCountry(this)] ?: "") + ")")
            val secs = NewsSources.buildSections(NewsData.activeCountry(this))
            for (k in secs.indices) {
                page.button(secs[k].name) {
                    startActivity(Intent(this, NewsActivity::class.java).putExtra("section", k))
                }
            }
            page.button("إعدادات الأخبار") {
                startActivity(Intent(this, NewsActivity::class.java).putExtra("screen", "settings"))
            }
            page.button("مساعدة: شرح قارئ الأخبار") {
                startActivity(Intent(this, NewsActivity::class.java).putExtra("screen", "help"))
            }
        } else if (i == 4) {
            page.section("الراديو والقنوات")
            page.button("إذاعات ماسبيرو") { openRadio("masp") }
            page.button("المحطات الرقمية والخاصة (الباقي)") { openRadio("other") }
            page.button("كل المحطات") { openRadio("all") }
            page.button("المفضلة") { openRadio("fav") }
            page.button("محطات أضفتها أنت") { openRadio("mine") }
            page.button("الإذاعات العربية (حسب القسم والدولة)") { openRadio("menu:arabic") }
            page.button("القنوات التلفزيونية المصرية (صوت فقط)") { openRadio("tv:eg") }
            page.button("قنوات تلفزيونية عربية (صوت فقط)") { openRadio("tv:all") }
        } else {
            page.section("الفيديو")
            page.button("وصف فيديو من الجهاز") { openVideo("pick") }
            page.button("وصف أو تلخيص رابط يوتيوب") { openVideo("link") }
            page.button("عرض آخر وصف فيديو") { openVideo("last") }
        }
    }

    private fun openVideo(action: String) {
        if (action != "last" && !Store.hasKey("gemini")) {
            Ui.message(this, "مفتاح Gemini", "وصف الفيديو يحتاج مفتاح Gemini. أضفه من الإعدادات أولًا.")
            return
        }
        startActivity(Intent(this, VideoActivity::class.java).putExtra("action", action))
    }

    private fun openRadio(section: String) {
        startActivity(Intent(this, com.mostafa.smartvision.radio.RadioActivity::class.java).putExtra("section", section))
    }

    private fun openPdfReader() {
        if (!Store.hasAny()) {
            Ui.message(this, "مفتاح الذكاء الاصطناعي", "أضف مفتاحًا لمزود واحد على الأقل من الإعدادات أولًا.")
            return
        }
        startActivity(Intent(this, PdfActivity::class.java))
    }

    private fun launch(mode: String, source: String) {
        if (!Store.hasAny()) {
            Ui.message(this, "مفتاح الذكاء الاصطناعي", "أضف مفتاحًا لمزود واحد على الأقل من الإعدادات أولًا.")
            return
        }
        val i = Intent(this, WorkActivity::class.java)
        i.putExtra("mode", mode)
        i.putExtra("source", source)
        i.putExtra("extra", "")
        startActivity(i)
    }

    // صور مُشارَكة من تطبيقات أخرى (بديل أدوات الشاشة)
    private fun handleShare(i: Intent) {
        val action = i.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return
        val uris = ArrayList<String>()
        if (action == Intent.ACTION_SEND) {
            val u = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (u != null) uris.add(u.toString())
        } else {
            val list = i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            if (list != null) {
                for (u in list) uris.add(u.toString())
            }
        }
        if (uris.isEmpty()) return
        i.action = null
        if (!Store.hasAny()) {
            Ui.message(this, "مفتاح الذكاء الاصطناعي", "أضف مفتاحًا لمزود واحد على الأقل من الإعدادات أولًا.")
            return
        }
        val keys = ArrayList<String>()
        val labels = ArrayList<String>()
        keys.add("describe")
        labels.add("وصف الصورة")
        for (t in imageTools) {
            keys.add(t.first)
            labels.add(t.second)
        }
        for (t in dailyTools) {
            if (t.first != "find") {
                keys.add(t.first)
                labels.add(t.second)
            }
        }
        keys.add("chat")
        labels.add("الدردشة مع الصورة")
        Ui.choose(this, "ماذا تريد من الصورة المُشارَكة؟", labels) { idx ->
            val w = Intent(this, WorkActivity::class.java)
            w.putExtra("mode", keys[idx])
            w.putExtra("source", "uris")
            w.putExtra("extra", "")
            w.putStringArrayListExtra("uris", uris)
            startActivity(w)
        }
    }
}
