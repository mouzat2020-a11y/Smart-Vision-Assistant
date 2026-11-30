package com.mostafa.smartvision

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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

    private object TabJingle {
        fun playVision() {}
        fun playAudio() {}
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun styleActionButton(
        btn: Button,
        fillColor: Int = Color.parseColor("#EEF3FA"),
        strokeColor: Int = Color.parseColor("#B8C9DF"),
        textColor: Int = Color.parseColor("#102033"),
        minHeightDp: Int = 58,
        verticalMarginDp: Int = 6,
        horizontalMarginDp: Int = 4,
        gravity: Int = Gravity.START or Gravity.CENTER_VERTICAL,
        iconRes: Int? = null,
        iconSizeDp: Int = 22,
        iconPaddingDp: Int = 12
    ) {
        btn.isAllCaps = false
        btn.textSize = 16.5f
        btn.minHeight = dp(minHeightDp)
        btn.gravity = gravity
        btn.setTextColor(textColor)

        val base = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }
        val pressed = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor("#DCE6F5"))
            setStroke(dp(1), Color.parseColor("#7A96BD"))
        }
        val stateList = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(android.R.attr.state_focused), pressed)
            addState(intArrayOf(), base)
        }
        val rippleColor = android.content.res.ColorStateList.valueOf(Color.parseColor("#331A56A8"))
        btn.background = RippleDrawable(rippleColor, stateList, null)

        val hPad = dp(16)
        val vPad = dp(12)
        btn.setPadding(hPad, vPad, hPad, vPad)

        if (iconRes != null) {
            try {
                val drawable = resources.getDrawable(iconRes, theme)?.mutate()
                if (drawable != null) {
                    val sz = dp(iconSizeDp)
                    drawable.setBounds(0, 0, sz, sz)
                    // الأيقونة مدمجة داخل الزر نفسه وليست عنصراً منفصلاً لقارئ الشاشة
                    btn.setCompoundDrawablesRelative(drawable, null, null, null)
                    btn.compoundDrawablePadding = dp(iconPaddingDp)
                }
            } catch (_: Exception) {
            }
        }

        val lp = btn.layoutParams
        if (lp is LinearLayout.LayoutParams) {
            lp.setMargins(dp(horizontalMarginDp), dp(verticalMarginDp), dp(horizontalMarginDp), dp(verticalMarginDp))
            btn.layoutParams = lp
        }
    }

    private fun styleTabButton(btn: Button, iconRes: Int, selected: Boolean) {
        btn.isAllCaps = false
        btn.textSize = 15.5f
        btn.minHeight = dp(64)
        btn.gravity = Gravity.CENTER

        val fillColor = if (selected) Color.parseColor("#DCE9FA") else Color.parseColor("#F5F7FA")
        val strokeColor = if (selected) Color.parseColor("#2B6CB0") else Color.parseColor("#CBD5E1")
        val textColor = if (selected) Color.parseColor("#0D3B66") else Color.parseColor("#334155")
        btn.setTextColor(textColor)

        val base = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(fillColor)
            setStroke(dp(if (selected) 2 else 1), strokeColor)
        }
        val rippleColor = android.content.res.ColorStateList.valueOf(Color.parseColor("#2E1A56A8"))
        btn.background = RippleDrawable(rippleColor, base, null)

        try {
            val rawIcon = resources.getDrawable(iconRes, theme)?.mutate()
            if (rawIcon != null) {
                val sz = dp(30)
                val badgeBg = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (selected) Color.parseColor("#FFFFFF") else Color.parseColor("#E6ECF5"))
                    setStroke(dp(1), Color.parseColor("#B8C7DC"))
                }
                val badgeDrawable = LayerDrawable(arrayOf(badgeBg, rawIcon)).apply {
                    setLayerInset(0, 0, 0, 0, 0)
                    val inset = dp(4)
                    setLayerInset(1, inset, inset, inset, inset)
                    setBounds(0, 0, sz, sz)
                }
                btn.setCompoundDrawablesRelative(null, badgeDrawable, null, null)
                btn.compoundDrawablePadding = dp(4)
            }
        } catch (_: Exception) {
        }

        btn.setPadding(dp(6), dp(8), dp(6), dp(8))
    }

    private fun applySystemInsets() {
        try {
            val rootView = page.root
            rootView.setBackgroundColor(Color.parseColor("#FAFBFD"))
            ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
                val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                v.setPadding(
                    sysBars.left + dp(12),
                    sysBars.top + dp(10),
                    sysBars.right + dp(12),
                    sysBars.bottom + dp(8)
                )
                insets
            }
            ViewCompat.requestApplyInsets(rootView)
        } catch (_: Exception) {
        }
    }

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
        applySystemInsets()

        // زر القائمة في أول الشاشة (الإعدادات وقراءة الأخبار): زر عادي بيوصله قارئ الشاشة أول حاجة
        val menuBtn = Button(this)
        menuBtn.text = "القائمة: الإعدادات والأخبار"
        menuBtn.contentDescription = "القائمة، لفتح الإعدادات وقراءة الأخبار"
        val menuLp = LinearLayout.LayoutParams(-1, -2)
        page.root.addView(menuBtn, 0, menuLp)
        styleActionButton(
            btn = menuBtn,
            fillColor = Color.parseColor("#E3EDF9"),
            strokeColor = Color.parseColor("#8FB0D9"),
            textColor = Color.parseColor("#0C2D57"),
            minHeightDp = 56,
            verticalMarginDp = 6,
            horizontalMarginDp = 2
        )
        menuBtn.setOnClickListener { showMainMenu() }

        // تباعد مريح بين عناصر القائمة الرئيسية في الشاشة
        page.content.dividerDrawable = ColorDrawable(Color.TRANSPARENT)
        page.content.showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        page.content.dividerPadding = dp(6)

        // 3 تبويبات في صف واحد ثابت من غير تمرير
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.layoutDirection = View.LAYOUT_DIRECTION_RTL
        row.setPadding(0, dp(4), 0, dp(4))
        for (i in tabNames.indices) {
            val b = Button(this)
            b.text = tabNames[i]
            b.setOnClickListener { showTab(i) }
            val tabLp = LinearLayout.LayoutParams(0, -2, 1f)
            tabLp.setMargins(dp(4), dp(2), dp(4), dp(2))
            row.addView(b, tabLp)
            styleTabButton(b, tabIcons[i], i == 0)
            tabButtons.add(b)
        }
        page.bottom.addView(row)

        // أزرار الراديو: إيقاف/تشغيل، إيقاف مؤقت/استئناف، تسجيل، مؤقت النوم (ثابتة في آخر الشاشة)
        radioBar = LinearLayout(this)
        radioBar.orientation = LinearLayout.VERTICAL
        radioBar.layoutDirection = View.LAYOUT_DIRECTION_RTL
        radioBar.visibility = View.GONE
        val radioBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor("#F1F5F9"))
            setStroke(dp(1), Color.parseColor("#CBD5E1"))
        }
        radioBar.background = radioBg
        radioBar.setPadding(dp(8), dp(8), dp(8), dp(8))
        val radioBarLp = LinearLayout.LayoutParams(-1, -2)
        radioBarLp.setMargins(dp(4), dp(6), dp(4), dp(2))
        radioBar.layoutParams = radioBarLp

        radioStatus = TextView(this)
        radioStatus.textSize = 16f
        radioStatus.setTextColor(Color.parseColor("#0F172A"))
        radioStatus.setPadding(dp(8), dp(6), dp(8), dp(8))
        radioStatus.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        radioBar.addView(radioStatus)

        val radioRow = LinearLayout(this)
        radioRow.orientation = LinearLayout.HORIZONTAL
        radioRow.layoutDirection = View.LAYOUT_DIRECTION_RTL
        btnRadioStop = Button(this)
        btnRadioStop.text = "تشغيل"
        btnRadioStop.setOnClickListener { radioToggleStop() }
        val rLp1 = LinearLayout.LayoutParams(0, -2, 1f)
        rLp1.setMargins(dp(3), dp(3), dp(3), dp(3))
        radioRow.addView(btnRadioStop, rLp1)
        styleActionButton(btnRadioStop, minHeightDp = 50, verticalMarginDp = 0, horizontalMarginDp = 0, gravity = Gravity.CENTER)

        btnRadioPause = Button(this)
        btnRadioPause.text = "إيقاف مؤقت"
        btnRadioPause.setOnClickListener { radioPauseResume() }
        val rLp2 = LinearLayout.LayoutParams(0, -2, 1f)
        rLp2.setMargins(dp(3), dp(3), dp(3), dp(3))
        radioRow.addView(btnRadioPause, rLp2)
        styleActionButton(btnRadioPause, minHeightDp = 50, verticalMarginDp = 0, horizontalMarginDp = 0, gravity = Gravity.CENTER)
        radioBar.addView(radioRow)

        val radioRow2 = LinearLayout(this)
        radioRow2.orientation = LinearLayout.HORIZONTAL
        radioRow2.layoutDirection = View.LAYOUT_DIRECTION_RTL
        btnRadioRecord = Button(this)
        btnRadioRecord.text = "تسجيل"
        btnRadioRecord.setOnClickListener { radioToggleRecord() }
        val rLp3 = LinearLayout.LayoutParams(0, -2, 1f)
        rLp3.setMargins(dp(3), dp(3), dp(3), dp(3))
        radioRow2.addView(btnRadioRecord, rLp3)
        styleActionButton(btnRadioRecord, minHeightDp = 50, verticalMarginDp = 0, horizontalMarginDp = 0, gravity = Gravity.CENTER)

        btnRadioSleep = Button(this)
        btnRadioSleep.text = "مؤقت النوم"
        btnRadioSleep.setOnClickListener { showRadioSleepDialog() }
        val rLp4 = LinearLayout.LayoutParams(0, -2, 1f)
        rLp4.setMargins(dp(3), dp(3), dp(3), dp(3))
        radioRow2.addView(btnRadioSleep, rLp4)
        styleActionButton(btnRadioSleep, minHeightDp = 50, verticalMarginDp = 0, horizontalMarginDp = 0, gravity = Gravity.CENTER)
        radioBar.addView(radioRow2)

        page.bottom.addView(radioBar)
        showTab(0, false)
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

    private fun addScreenButton(label: String, action: () -> Unit) {
        val beforeCount = page.content.childCount
        page.button(label, action)
        if (page.content.childCount > beforeCount) {
            val added = page.content.getChildAt(page.content.childCount - 1)
            if (added is Button) {
                styleActionButton(
                    btn = added,
                    minHeightDp = 64,
                    verticalMarginDp = 8,
                    horizontalMarginDp = 2
                )
            }
        }
    }

    private fun showTab(i: Int, withSound: Boolean = true) {
        if (withSound && i != curTab && !radioActive && !Speaker.isSpeaking()) {
            if (i == 0) TabJingle.playVision() else if (i == radioTab) RadioJingle.play() else TabJingle.playAudio()
        }
        curTab = i
        updateRadioBar()
        for (k in tabButtons.indices) {
            val sel = (k == i)
            tabButtons[k].isSelected = sel
            tabButtons[k].contentDescription = "تبويب " + tabNames[k] + "، " + tabDescs[k] + (if (sel) "، التبويب الحالي" else "")
            styleTabButton(tabButtons[k], tabIcons[k], sel)
        }
        page.content.removeAllViews()
        if (i == 0) {
            // الشاشة الرئيسية ملمومة في 5 أزرار واضحة ومباشرة لقارئات الشاشة
            addScreenButton("وصف صورة من المعرض") { launch("describe", "gallery") }
            addScreenButton("وصف المشهد بالكاميرا") { launch("describe", "camera") }
            addScreenButton("الدردشة مع صورة") { launch("chat", "") }
            addScreenButton("الفيديو ويوتيوب (3 خيارات)") { showVideoMenu() }
            addScreenButton("أدوات الكاميرا والحياة اليومية (17 أداة)") { showAllVisionToolsMenu() }
        } else if (i == 1) {
            addScreenButton("إذاعات ماسبيرو") { openRadio("masp") }
            addScreenButton("المحطات الرقمية والخاصة") { openRadio("other") }
            addScreenButton("كل المحطات") { openRadio("all") }
            addScreenButton("المفضلة") { openRadio("fav") }
            addScreenButton("محطات أضفتها أنت") { openRadio("mine") }
            addScreenButton("الإذاعات العربية") { openRadio("menu:arabic") }
            addScreenButton("القنوات التلفزيونية المصرية (صوت فقط)") { openRadio("tv:eg") }
            addScreenButton("قنوات تلفزيونية عربية (صوت فقط)") { openRadio("tv:all") }
        } else {
            addScreenButton("تحويل النص إلى صوت") { startActivity(Intent(this, TtsActivity::class.java)) }
            addScreenButton("قراءة ملف PDF") { openPdfReader() }
            addScreenButton("الكتابة بالذكاء الاصطناعي") { launch("write", "") }
            addScreenButton("ترجمة نص") { launch("translate_text", "") }
            addScreenButton("اسأل الذكاء الاصطناعي") { launch("ask", "") }
        }
    }

    // ---------- القوائم ----------
    private fun mi(label: String, action: () -> Unit): Pair<String, () -> Unit> {
        return Pair(label, action)
    }

    private fun showMenu(title: String, intro: String, items: List<Pair<String, () -> Unit>>) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        box.setPadding(dp(16), dp(8), dp(16), dp(8))
        if (intro.isNotEmpty()) {
            val t = TextView(this)
            t.text = intro
            t.textSize = 16f
            t.setTextColor(Color.parseColor("#1E293B"))
            t.setPadding(dp(4), dp(6), dp(4), dp(12))
            box.addView(t)
        }
        var dlg: AlertDialog? = null
        for (item in items) {
            val b = Button(this)
            b.text = item.first
            val lp = LinearLayout.LayoutParams(-1, -2)
            box.addView(b, lp)
            styleActionButton(b, minHeightDp = 56, verticalMarginDp = 6, horizontalMarginDp = 0)
            b.setOnClickListener {
                dlg?.dismiss()
                item.second()
            }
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
            mi("الإعدادات: المفاتيح والنغمات والخصوصية وغيرها") { startActivity(Intent(this, SettingsActivity::class.java)) },
            mi("قراءة الأخبار (" + country + "): الأقسام والإعدادات والمساعدة") { showNewsMenu() }
        ))
    }

    private fun showNewsMenu() {
        NewsJingle.play()
        val country = NewsData.NAMES[NewsData.activeCountry(this)] ?: ""
        val secs = NewsSources.buildSections(NewsData.activeCountry(this))
        val items = ArrayList<Pair<String, () -> Unit>>()
        for (k in secs.indices) {
            items.add(mi(secs[k].name) {
                startActivity(Intent(this, NewsActivity::class.java).putExtra("section", k))
            })
        }
        items.add(mi("إعدادات الأخبار") {
            startActivity(Intent(this, NewsActivity::class.java).putExtra("screen", "settings"))
        })
        items.add(mi("مساعدة: شرح قارئ الأخبار") {
            startActivity(Intent(this, NewsActivity::class.java).putExtra("screen", "help"))
        })
        showMenu("قراءة الأخبار (" + country + ")", "اختار قسم الأخبار اللي تحب تسمعه.", items)
    }

    private fun showVideoMenu() {
        showMenu("الفيديو ويوتيوب", "اختار طريقة وصف الفيديو.", listOf(
            mi("وصف فيديو من الجهاز") { openVideo("pick") },
            mi("وصف أو تلخيص رابط يوتيوب") { openVideo("link") },
            mi("عرض آخر وصف فيديو") { openVideo("last") }
        ))
    }

    private fun showAllVisionToolsMenu() {
        showMenu("أدوات الكاميرا والحياة اليومية", "اختار القسم المناسب.", listOf(
            mi("أدوات الصور المتخصصة (" + imageTools.size + " أدوات): عملات وألوان ونصوص وغيرها") { showImageToolsMenu() },
            mi("مساعدات الحياة اليومية (" + dailyTools.size + " أدوات): دواء ولافتات وملابس وغيرها") { showDailyToolsMenu() }
        ))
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
