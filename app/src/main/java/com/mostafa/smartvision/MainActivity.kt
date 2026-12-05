package com.mostafa.smartvision

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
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
    // 3 تبويبات بس: الرؤية (0)، الراديو (1)، الصوت (2). الإعدادات والأخبار في زر القائمة فوق.
    private val tabNames = listOf("الرؤية", "الراديو", "الصوت")
    private val tabDescs = listOf("الصور والفيديو والكاميرا", "المحطات والقنوات", "القراءة والكتابة والمستندات")
    private val radioTab = 1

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

    // أيقونة لكل تبويب (الرؤية، الراديو، الصوت)
    private val tabIcons = listOf(R.drawable.tab_images, R.drawable.tab_radio, R.drawable.tab_audio)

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

    // ---------- تنسيق البطاقات (الشكل فقط): حواف مدوّرة، وميض عند الضغط، قياسات بالـ dp، وتباين ألوان عالي ----------
    private fun dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun cardBg(bg: Int, border: Int): RippleDrawable {
        val shape = GradientDrawable()
        shape.cornerRadius = dp(16f).toFloat()
        shape.setColor(bg)
        shape.setStroke(dp(1.5f), border)
        val mask = GradientDrawable()
        mask.cornerRadius = dp(16f).toFloat()
        mask.setColor(Color.WHITE)
        return RippleDrawable(ColorStateList.valueOf(Color.argb(60, 15, 23, 42)), shape, mask)
    }

    private fun styleCard(btn: Button, bgHex: String, borderHex: String, textHex: String, minHeightDp: Int = 56) {
        btn.background = cardBg(Color.parseColor(bgHex), Color.parseColor(borderHex))
        btn.setTextColor(Color.parseColor(textHex))
        btn.stateListAnimator = null
        btn.minHeight = dp(minHeightDp.toFloat())
        btn.minimumHeight = dp(minHeightDp.toFloat())
        btn.setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
    }

    // ألوان: الأساسي أزرق فاتح، العادي رمادي فاتح، والتبويب المختار أزرق أغمق (كلها نص غامق على خلفية فاتحة)
    private fun stylePrimary(b: Button) = styleCard(b, "#E8F1FF", "#2563EB", "#0B2A66", 60)
    private fun stylePlain(b: Button) = styleCard(b, "#F1F5F9", "#CBD5E1", "#0F172A", 56)

    private fun styleTab(b: Button, sel: Boolean) {
        if (sel) styleCard(b, "#DBEAFE", "#2563EB", "#1E3A8A", 72) else styleCard(b, "#F1F5F9", "#CBD5E1", "#334155", 72)
        b.alpha = 1.0f
    }

    // زر بطاقة داخل محتوى التبويب (نفس page.button لكن بتنسيق ومسافات)
    private fun addCard(label: String, primary: Boolean, action: () -> Unit): Button {
        val b = page.button(label, action)
        if (primary) stylePrimary(b) else stylePlain(b)
        (b.layoutParams as? LinearLayout.LayoutParams)?.setMargins(0, dp(5f), 0, dp(5f))
        return b
    }

    private fun addSection(text: String) {
        val t = page.section(text)
        (t.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(10f)
    }

    private fun toolLabel(key: String): String = imageTools.first { it.first == key }.second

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
        // زر القائمة في أول الشاشة (الإعدادات وقراءة الأخبار): زر عادي بيوصله قارئ الشاشة أول حاجة، من غير سحب من حافة الشاشة
        val menuBtn = Button(this)
        menuBtn.text = "القائمة: قراءة الأخبار والإعدادات"
        menuBtn.textSize = 16f
        menuBtn.isAllCaps = false
        styleCard(menuBtn, "#E3F2FD", "#90CAF9", "#0D47A1", 52)
        menuBtn.setOnClickListener { showMainMenu() }
        val menuLp = LinearLayout.LayoutParams(-1, -2)
        menuLp.setMargins(0, 0, 0, dp(8f))
        page.root.addView(menuBtn, 0, menuLp)

        // 3 تبويبات في صف واحد ثابت من غير تمرير
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.layoutDirection = View.LAYOUT_DIRECTION_RTL
        for (i in tabNames.indices) {
            val b = Button(this)
            b.text = tabNames[i]
            b.isAllCaps = false
            b.textSize = 16f
            // الأيقونة فوق اسم التبويب للعين فقط، والوصف الصوتي بيتحط في showTab
            val icon = resources.getDrawable(tabIcons[i], theme)
            val sz = dp(30f)
            icon.setBounds(0, 0, sz, sz)
            b.setCompoundDrawablesRelative(null, icon, null, null)
            b.compoundDrawablePadding = dp(4f)
            styleTab(b, false)
            b.setOnClickListener { showTab(i) }
            val tabLp = LinearLayout.LayoutParams(0, -2, 1f)
            tabLp.setMargins(dp(3f), dp(2f), dp(3f), dp(2f))
            row.addView(b, tabLp)
            tabButtons.add(b)
        }
        page.bottom.addView(row)

        // أزرار الراديو: إيقاف/تشغيل، إيقاف مؤقت/استئناف، مؤقت النوم (فوق أزرار التبويبات)
        radioBar = LinearLayout(this)
        radioBar.orientation = LinearLayout.VERTICAL
        radioBar.layoutDirection = View.LAYOUT_DIRECTION_RTL
        radioBar.visibility = View.GONE
        radioStatus = TextView(this)
        radioStatus.textSize = 16f
        radioStatus.setTextColor(Color.parseColor("#0F172A"))
        radioStatus.setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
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

        // تنسيق شريط الراديو (الشكل فقط)
        for (rb in listOf(btnRadioStop, btnRadioPause, btnRadioRecord, btnRadioSleep)) {
            styleCard(rb, "#FFFFFF", "#CBD5E1", "#0F172A", 52)
            (rb.layoutParams as? LinearLayout.LayoutParams)?.setMargins(dp(3f), dp(3f), dp(3f), dp(3f))
        }
        radioBar.background = cardBg(Color.parseColor("#F8FAFC"), Color.parseColor("#CBD5E1"))
        radioBar.setPadding(dp(6f), dp(4f), dp(6f), dp(4f))

        // شريط الراديو في آخر الشاشة، فوق أزرار الرئيسية والنظرة العامة والرجوع
        page.bottom.addView(radioBar)
        showTab(0, false, false)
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
    // الراديو بيطلّع صوت فعلًا (مش بس بيتصل أو واقف مؤقتًا): ده الوحيد اللي بيمنع نغمات التبويبات
    private var radioAudible = false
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
                radioAudible = st.isPlaying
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
        radioBar.visibility = if (curTab == radioTab || radioActive) View.VISIBLE else View.GONE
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

    private fun showTab(i: Int, withSound: Boolean = true, moveFocus: Boolean = true) {
        // نغمة دخول لكل تبويب لما ننتقل له (مش كل مرة بنضغط عليه وإحنا فيه).
        // مفيش نغمة لو الراديو شغّال أو القراءة الصوتية شغّالة، ولا عند فتح التطبيق (له نغمته الخاصة).
        if (withSound && i != curTab && !radioAudible && !Speaker.isSpeaking()) {
            if (i == 0) TabJingle.playVision() else if (i == radioTab) RadioJingle.play() else TabJingle.playAudio()
        }
        curTab = i
        updateRadioBar()
        for (k in tabButtons.indices) {
            val sel = (k == i)
            tabButtons[k].isSelected = sel
            tabButtons[k].contentDescription = "تبويب " + tabNames[k] + "، " + tabDescs[k] + (if (sel) "، التبويب الحالي" else "")
            styleTab(tabButtons[k], sel)
        }
        page.content.removeAllViews()
        if (i == 0) {
            addSection("الوظائف الأساسية")
            addCard("وصف صورة من المعرض", true) { launch("describe", "gallery") }
            addCard("وصف المشهد بالكاميرا", true) { launch("describe", "camera") }
            addCard(toolLabel("currency"), true) { launch("currency", "") }
            addCard("قارئ الباركود: رقم المنتج واسمه", true) { openBarcode() }
            addCard(toolLabel("ocr"), true) { launch("ocr", "") }
            addCard(toolLabel("color"), true) { launch("color", "") }
            addCard("الدردشة مع صورة (اسأل عن صورة)", true) { launch("chat", "") }
            addSection("الاتجاهات والبطاقات")
            addCard("الاتجاهات والقبلة", false) { openCompass() }
            addCard("قراءة البطاقات: بنك وعضوية والرقم القومي", false) { openCards() }
            addSection("الألوان والقراءة والأماكن")
            addCard("الألوان: يقولك لون أي حاجة", false) { openTool(ColorsActivity::class.java) }
            addCard("مطابقة الملابس: قطعتين ينفعوا مع بعض ولا لأ", false) { openTool(OutfitActivity::class.java) }
            addCard("قارئ العدادات: كهرباء ومياه وغاز", false) { openTool(MeterActivity::class.java) }
            addCard("الخط اليدوي: يقرا ورقة مكتوبة بإيد", false) { openTool(HandwritingActivity::class.java) }
            addCard("الأماكن القريبة: صيدلية ومستشفى وسوبر ماركت", false) { openTool(NearbyActivity::class.java) }
            addSection("الفيديو")
            addCard("وصف فيديو من الجهاز", false) { openVideo("pick") }
            addCard("وصف أو تلخيص رابط يوتيوب", false) { openVideo("link") }
            addCard("عرض آخر وصف فيديو", false) { openVideo("last") }
            addSection("أدوات أخرى بالكاميرا والصور")
            addCard("أدوات الصور المتخصصة (" + imageTools.size + " أدوات): عملات وألوان ونصوص وغيرها", false) { showImageToolsMenu() }
            addCard("مساعدات الحياة اليومية (" + dailyTools.size + " أدوات): دواء ولافتات وملابس وغيرها", false) { showDailyToolsMenu() }
        } else if (i == 1) {
            addSection("الراديو والقنوات")
            addCard("إذاعات ماسبيرو", false) { openRadio("masp") }
            addCard("المحطات الرقمية والخاصة (الباقي)", false) { openRadio("other") }
            addCard("كل المحطات", false) { openRadio("all") }
            addCard("المفضلة", false) { openRadio("fav") }
            addCard("محطات أضفتها أنت", false) { openRadio("mine") }
            addCard("الإذاعات العربية (حسب القسم والدولة)", false) { openRadio("menu:arabic") }
            addCard("القنوات التلفزيونية المصرية (صوت فقط)", false) { openRadio("tv:eg") }
            addCard("قنوات تلفزيونية عربية (صوت فقط)", false) { openRadio("tv:all") }
        } else {
            addSection("محادثة حية")
            addCard("محادثة صوتية حية مع الذكاء الاصطناعي", true) { openLive() }
            addSection("القراءة الصوتية")
            addCard("تحويل النص إلى صوت", false) { startActivity(Intent(this, TtsActivity::class.java)) }
            addCard("قراءة ملف PDF", false) { openPdfReader() }
            addSection("الكتابة والترجمة والأسئلة")
            addCard("الكتابة بالذكاء الاصطناعي", false) { launch("write", "") }
            addCard("ترجمة نص", false) { launch("translate_text", "") }
            addCard("اسأل الذكاء الاصطناعي", false) { launch("ask", "") }
        }
        if (moveFocus) focusFirstItem(i)
    }

    // بعد اختيار تبويبة: تركيز قارئ الشاشة الفعلي بينتقل لأول وظيفة في محتواها (مش عنوان القسم ولا زر التبويبة)،
    // فأول سحبة بتكمل من هناك من غير ما تعدي على عناصر التبويبة السابقة
    private fun focusFirstItem(tab: Int) {
        (page.content.parent as? ScrollView)?.scrollTo(0, 0)
        var first: View? = null
        for (k in 0 until page.content.childCount) {
            val v = page.content.getChildAt(k)
            if (v is Button) {
                first = v
                break
            }
        }
        val target = first ?: return
        target.postDelayed({
            if (curTab == tab && target.isAttachedToWindow) {
                target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }, 350)
    }

    // ---------- القوائم (نوافذ فيها أزرار مستقلة، وقارئ الشاشة بيقرأ عنوان النافذة أول ما تتفتح) ----------
    private fun mi(label: String, action: () -> Unit): Pair<String, () -> Unit> {
        return Pair(label, action)
    }

    private fun showMenu(title: String, intro: String, items: List<Pair<String, () -> Unit>>) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        box.setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
        if (intro.isNotEmpty()) {
            val t = TextView(this)
            t.text = intro
            t.textSize = 16f
            t.setPadding(dp(4f), dp(4f), dp(4f), dp(8f))
            box.addView(t)
        }
        var dlg: AlertDialog? = null
        for (item in items) {
            val b = Button(this)
            b.text = item.first
            b.textSize = 16f
            b.isAllCaps = false
            stylePlain(b)
            b.setOnClickListener {
                dlg?.dismiss()
                item.second()
            }
            val itemLp = LinearLayout.LayoutParams(-1, -2)
            itemLp.setMargins(0, dp(4f), 0, dp(4f))
            box.addView(b, itemLp)
        }
        val sv = ScrollView(this)
        sv.addView(box)
        val d = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(sv)
            .setNegativeButton("إغلاق", null)
            .create()
        dlg = d
        d.show()
    }

    private fun showMainMenu() {
        val country = NewsData.NAMES[NewsData.activeCountry(this)] ?: ""
        showMenu("القائمة", "", listOf(
            mi("قراءة الأخبار (" + country + "): الأقسام والإعدادات والمساعدة") { showNewsMenu() },
            mi("الإعدادات: العامة والعملات وتحويل النص إلى صوت والأخبار والمحادثة الحية والمتقدمة") { startActivity(Intent(this, SettingsActivity::class.java)) }
        ))
    }

    private fun showNewsMenu() {
        // نغمة الأخبار لما نفتح قايمة الأخبار
        NewsJingle.play()
        val country = NewsData.NAMES[NewsData.activeCountry(this)] ?: ""
        val secs = NewsSources.buildSections(NewsData.activeCountry(this))
        val items = ArrayList<Pair<String, () -> Unit>>()
        for (k in secs.indices) {
            items.add(mi(secs[k].name) {
                startActivity(Intent(this, NewsActivity::class.java).putExtra("section", k))
            })
        }
        items.add(mi("إعدادات الأخبار: الدولة والترجمة ومحرك الصوت وسرعة القراءة") {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", "news"))
        })
        items.add(mi("مساعدة: شرح قارئ الأخبار") {
            startActivity(Intent(this, NewsActivity::class.java).putExtra("screen", "help"))
        })
        showMenu("قراءة الأخبار (" + country + ")", "اختار قسم الأخبار اللي تحب تسمعه.", items)
    }

    private fun showImageToolsMenu() {
        val items = ArrayList<Pair<String, () -> Unit>>()
        for (t in imageTools) items.add(mi(t.second) { launch(t.first, "") })
        showMenu("أدوات الصور المتخصصة", "اختار الأداة، وبعدها تختار الصورة من المعرض أو الكاميرا.", items)
    }

    private fun showDailyToolsMenu() {
        val items = ArrayList<Pair<String, () -> Unit>>()
        for (t in dailyTools) items.add(mi(t.second) { launch(t.first, "") })
        showMenu("مساعدات الحياة اليومية", "اختار المساعدة اللي محتاجها.", items)
    }

    private fun openVideo(action: String) {
        if (action != "last" && !Store.hasKey("gemini")) {
            Ui.message(this, "مفتاح Gemini", "وصف الفيديو يحتاج مفتاح Gemini. أضفه من الإعدادات أولًا.")
            return
        }
        startActivity(Intent(this, VideoActivity::class.java).putExtra("action", action))
    }

    // قارئ الباركود بيشتغل بدون إنترنت ومن غير مفتاح
    private fun openBarcode() {
        startActivity(Intent(this, BarcodeActivity::class.java))
    }

    // البوصلة والقبلة: من غير مفتاح
    private fun openCompass() {
        startActivity(Intent(this, CompassActivity::class.java))
    }

    // قراءة البطاقات: بطاقات البنك من غير إنترنت، والرقم القومي يحتاج مفتاح Gemini (بيتنبّه جوه الشاشة)
    private fun openCards() {
        startActivity(Intent(this, CardActivity::class.java))
    }

    private fun openTool(c: Class<*>) {
        startActivity(Intent(this, c))
    }

    private fun openRadio(section: String) {
        startActivity(Intent(this, com.mostafa.smartvision.radio.RadioActivity::class.java).putExtra("section", section))
    }

    private fun openLive() {
        startActivity(Intent(this, LiveActivity::class.java))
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
        // التعرف على العملات: شاشة الكاميرا الخاصة بالعملات مع العداد التراكمي
        if (mode == "currency" && source.isEmpty()) {
            startActivity(Intent(this, CurrencyActivity::class.java))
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
