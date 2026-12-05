package com.mostafa.smartvision

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import java.io.File
import kotlin.concurrent.thread

class SettingsActivity : Activity() {
    // علامة هذه الشاشة: إلغاء طلباتها لا يقطع طلبات شاشة أخرى
    private val ownerTag = "settings" + System.identityHashCode(this)

    private var pageName = "main"
    private var keyField: EditText? = null
    private var modelField: EditText? = null
    private var promptField: EditText? = null
    private var testToken = 0
    private val rates = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Speaker.init(this)
        pageName = intent.getStringExtra("page") ?: "main"
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    override fun onPause() {
        saveFields()
        super.onPause()
    }

    private fun open(name: String) {
        val i = Intent(this, SettingsActivity::class.java)
        i.putExtra("page", name)
        startActivity(i)
    }

    // لو الصفحة بتتبني تاني جوه نفس الشاشة (بعد تغيير اختيار مثلًا) نحافظ على مكان المستخدم
    private var builtOnce = false

    private fun build() {
        if (builtOnce) PageMemory.returning = true
        builtOnce = true
        keyField = null
        modelField = null
        promptField = null
        when (pageName) {
            "gemini" -> providerPage("gemini")
            "groq" -> providerPage("groq")
            "describe" -> describePage()
            "reading" -> readingPage()
            "tts" -> ttsHubPage()
            "ttsvoice" -> ttsVoicePage()
            "tttrans" -> tttransPage()
            "ttsadv" -> ttsAdvPage()
            "fx" -> fxPage()
            "help" -> helpPage()
            "privacy" -> privacyPage()
            "history" -> historyPage()
            "usage" -> usagePage()
            "data" -> dataPage()
            "general" -> generalPage()
            "currency" -> currencyPage()
            "news" -> newsPage()
            "live" -> livePage()
            "advanced" -> advancedPage()
            else -> mainPage()
        }
    }

    // ---------------- الصفحة الرئيسية للإعدادات: خمسة أقسام ----------------
    private fun mainPage() {
        val p = Page(this, "الإعدادات")
        p.text("اختار القسم اللي تحب تضبطه. كل اختيار بيتطبق فورًا، وبيتحفظ تلقائيًا.", 16f)
        p.button("الإعدادات العامة: مفاتيح الذكاء الاصطناعي، النغمات، تعليمات الوصف، الخصوصية، المساعدة") { open("general") }
        p.button("إعدادات التعرف على العملات: الكاميرا والفلاش والتعرف المستمر") { open("currency") }
        p.button("إعدادات تحويل النص إلى صوت: المحرك والصوت واللهجة والسرعة والمؤثرات") { open("tts") }
        p.button("إعدادات قراءة الأخبار: الدولة والترجمة ومحرك الصوت وسرعة القراءة") { open("news") }
        p.button("إعدادات المحادثة الصوتية الحية: وقف الميكروفون واللغة والصوت والنموذج") { open("live") }
        p.button("الإعدادات المتقدمة: النماذج والملفات والتشخيص") { open("advanced") }
        p.bottomButton("رجوع") { finish() }
    }

    // ---------------- الإعدادات العامة ----------------
    private fun generalPage() {
        val p = Page(this, "الإعدادات العامة")
        p.section("مزودو الذكاء الاصطناعي")
        p.text("المزود الأساسي الحالي: " + Store.pname(Store.provider()), 16f)
        for (pr in Store.PROVIDERS) {
            val st = keyStatusText(pr, false)
            p.button("إعدادات " + Store.pname(pr) + " (" + st + ")") { open(pr) }
        }
        p.check("التبديل التلقائي لمزود آخر عند فشل الأساسي", Store.cross()) { v -> Store.setCross(v) }
        p.section("خيارات التطبيق")
        p.check("نغمة عند فتح التطبيق", Store.chimeOn()) { v ->
            Store.setChimeOn(v)
            if (v) Chime.preview()
        }
        p.button("تعليمات وصف الصور") { open("describe") }
        p.button("القراءة الصوتية: محرك القراءة وسرعتها") { open("reading") }
        p.button("الخصوصية وإدارة البيانات") { open("privacy") }
        p.button("المساعدة وحول التطبيق") { open("help") }
        p.bottomButton("رجوع") { finish() }
    }

    // ---------------- إعدادات التعرف على العملات ----------------
    private fun currencyFlashLabel(v: Int): String {
        return when (v) {
            1 -> "مضيء دائمًا"
            2 -> "تلقائي حسب الإضاءة"
            else -> "مطفأ"
        }
    }

    private fun hasFrontCamera(): Boolean {
        try {
            val n = android.hardware.Camera.getNumberOfCameras()
            for (k in 0 until n) {
                val info = android.hardware.Camera.CameraInfo()
                android.hardware.Camera.getCameraInfo(k, info)
                if (info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT) return true
            }
        } catch (e: Exception) {
        }
        return false
    }

    private fun currencyPage() {
        val p = Page(this, "إعدادات التعرف على العملات")
        p.section("الكاميرا")
        p.check("فتح الكاميرا تلقائيًا عند دخول شاشة العملات. لو أوقفته تفتح الكاميرا بزر تشغيل الكاميرا", CurrencyPrefs.autoOpen(this)) { v ->
            CurrencyPrefs.setAutoOpen(this, v)
            Ui.toast(this, if (v) "الكاميرا ستفتح تلقائيًا عند دخول الشاشة" else "الكاميرا ستفتح يدويًا عند الطلب")
        }
        p.button("الفلاش: " + currencyFlashLabel(CurrencyPrefs.flash(this)) + ". اضغط للاختيار") { chooseCurrencyFlash() }
        p.check("استخدام الكاميرا الأمامية بدل الخلفية", CurrencyPrefs.front(this)) { v ->
            if (v && !hasFrontCamera()) {
                Ui.toast(this, "لا توجد كاميرا أمامية في هذا الجهاز")
                build()
            } else {
                CurrencyPrefs.setFront(this, v)
                Ui.toast(this, if (v) "الكاميرا الأمامية" else "الكاميرا الخلفية")
            }
        }
        p.section("التعرف التلقائي")
        val ready = CurrencyModelStore.isReady(this)
        p.text(if (ready) "نموذج التعرف بدون إنترنت: متنزّل على الجهاز" else "نموذج التعرف بدون إنترنت: لسه مش متنزّل. نزّله من الإعدادات المتقدمة، ولحد ما تنزّله زر تعرّف على الورقة بيستخدم الإنترنت", 16f)
        p.check("التعرف التلقائي المستمر بدون إنترنت", CurrencyPrefs.continuous(this)) { v ->
            if (v && !CurrencyModelStore.isReady(this)) {
                Ui.toast(this, "نموذج التعرف لسه مش متنزّل. نزّله من الإعدادات المتقدمة")
                build()
            } else {
                CurrencyPrefs.setContinuous(this, v)
                Ui.toast(this, if (v) "التعرف التلقائي شغال" else "التعرف التلقائي متوقف")
            }
        }
        p.bottomButton("رجوع") { finish() }
    }

    private fun chooseCurrencyFlash() {
        val cur = CurrencyPrefs.flash(this)
        val labels = ArrayList<String>()
        for (k in 0..2) labels.add(currencyFlashLabel(k) + (if (k == cur) " (الحالي)" else ""))
        Ui.choose(this, "الفلاش", labels) { i ->
            CurrencyPrefs.setFlash(this, i)
            Ui.toast(this, "الفلاش: " + currencyFlashLabel(i))
            build()
        }
    }

    // ---------------- إعدادات قراءة الأخبار ----------------
    private val newsRates = floatArrayOf(0.7f, 0.85f, 1.0f, 1.15f, 1.3f, 1.5f, 1.7f, 2.0f, 2.5f)
    private val newsRateNames = listOf(
        "بطيء جدًا (0.7)", "بطيء (0.85)", "عادي (1.0)", "أسرع شوية (1.15)", "أسرع (1.3)",
        "سريع (1.5)", "سريع جدًا (1.7)", "سريع قوي (2.0)", "أقصى سرعة (2.5)"
    )

    private fun newsPage() {
        val p = Page(this, "إعدادات قراءة الأخبار")
        val cc = NewsData.activeCountry(this)
        val cname = NewsData.NAMES[cc] ?: ""
        val how = if (NewsData.isAuto(this)) "تلقائي (" + cname + ")" else cname + " (اخترتها بنفسك)"
        p.section("الدولة والمصادر")
        p.button("الدولة للأخبار المحلية: " + how) { chooseNewsCountry() }
        p.section("الترجمة")
        p.check("ترجمة المصادر الأجنبية للعربية", NewsData.translateOn(this)) { v -> NewsData.setTranslate(this, v) }
        p.section("الصوت والقراءة")
        p.button("محرك الصوت") { chooseEngine() }
        var rn = newsRateNames[2]
        for (k in newsRates.indices) if (newsRates[k] == Store.rate()) rn = newsRateNames[k]
        p.button("سرعة القراءة: " + rn + ". اضغط للتغيير") { chooseNewsRate() }
        p.button("اختبار الصوت") {
            Speaker.stop()
            Speaker.speak("هذا اختبار لقراءة الأخبار بالصوت والسرعة المختارين")
        }
        p.section("المساعدة")
        p.button("مساعدة: شرح قارئ الأخبار") {
            startActivity(Intent(this, NewsActivity::class.java).putExtra("screen", "help"))
        }
        p.bottomButton("رجوع") { finish() }
    }

    private fun chooseNewsCountry() {
        val labels = ArrayList<String>()
        labels.add("تلقائي (حسب الهاتف)")
        for (c in NewsData.ORDER) labels.add(NewsData.NAMES[c] ?: c)
        Ui.choose(this, "اختيار الدولة", labels) { i ->
            if (i == 0) NewsData.setAuto(this) else NewsData.setManual(this, NewsData.ORDER[i - 1])
            build()
        }
    }

    private fun chooseNewsRate() {
        Ui.choose(this, "سرعة القراءة", newsRateNames) { i ->
            Speaker.setRate(newsRates[i])
            build()
            Speaker.speak("هذه تجربة للسرعة الجديدة")
        }
    }

    // ---------------- الإعدادات المتقدمة ----------------
    private fun advancedPage() {
        val p = Page(this, "الإعدادات المتقدمة")
        p.section("النماذج")
        p.button("إعدادات تحويل النص إلى صوت المتقدمة: المحرك وعدد الأصوات والنماذج والملفات") { open("ttsadv") }
        p.button("إعادة تجربة نماذج Gemini اللي حصتها خلصت") {
            Store.saveBad(HashMap<String, Long>())
            Ui.toast(this, "تم مسح قائمة النماذج المتوقفة، هتتجرب كلها من جديد")
        }
        val ready = CurrencyModelStore.isReady(this)
        p.text(if (ready) "نموذج التعرف على العملات بدون إنترنت: متنزّل على الجهاز" else "نموذج التعرف على العملات بدون إنترنت: لسه مش متنزّل", 16f)
        p.button(if (ready) "تحديث نموذج التعرف على العملات (إعادة تنزيل)" else "تنزيل نموذج التعرف على العملات (مرة واحدة)") {
            val i = Intent(this, CurrencyActivity::class.java)
            i.putExtra("download", true)
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            startActivity(i)
        }
        p.section("الملفات والبيانات")
        p.button("مسح البيانات وإدارة الملفات") { open("data") }
        p.button("عدد طلبات الشبكة (محلي على جهازك)") { open("usage") }
        p.section("التشخيص")
        p.button("عرض آخر خطأ في تحميل الخبر") {
            val e = NewsArticle.lastError
            Ui.message(this, "آخر خطأ في تحميل الخبر", if (e.isEmpty()) "مفيش أخطاء" else e)
        }
        p.text("تقرير حالة التعرف على العملات موجود في شاشة العملات، زر حالة التعرف، لأنه بيعتمد على الكاميرا وهي شغالة.", 16f)
        p.bottomButton("رجوع") { finish() }
    }


    // ---------------- صفحة مزود واحد ----------------
    private fun providerPage(pr: String) {
        val name = Store.pname(pr)
        val p = Page(this, "إعدادات " + name)
        val st = keyStatusText(pr, true)
        p.section("المفتاح")
        p.label("الحالة: " + st + ". احصل على المفتاح من الموقع " + Store.psite(pr))
        keyField = p.edit("الصق مفتاح " + name + " هنا", "", 1, true)
        p.button("حفظ المفتاح") { saveKeyNow() }
        p.button("حذف المفتاح") {
            Store.removeKey(pr)
            Ui.toast(this, "تم حذف المفتاح")
            build()
        }
        p.section("المزود الأساسي")
        p.check("استخدام " + name + " كمزود أساسي", Store.provider() == pr) { v ->
            if (v) {
                Store.setProvider(pr)
                Ui.toast(this, "أصبح " + name + " هو المزود الأساسي")
            } else {
                val other = Store.PROVIDERS.first { it != pr }
                Store.setProvider(other)
                Ui.toast(this, "أصبح " + Store.pname(other) + " هو المزود الأساسي")
            }
        }
        p.section("النموذج")
        val cur = Store.model(pr)
        p.label("النموذج الحالي: " + (if (cur.isEmpty()) "تلقائي، يجرّب النماذج بالترتيب" else cur))
        p.button("اختيار النموذج من القائمة") { chooseModel(pr) }
        modelField = p.edit("أو اكتب اسم نموذج بنفسك، والفارغ يعني تلقائي. يُحفظ عند الخروج", cur, 1, false)
        p.section("الاختبار")
        p.button("اختبار الاتصال بـ" + name) { testProvider(pr) }
        p.bottomButton("رجوع") { finish() }
    }

    // حالة المفتاح بوضوح: لا يوجد، محفوظ، أو محفوظ لكن تعذّر فتحه
    private fun keyStatusText(pr: String, withEnc: Boolean): String {
        val s = Store.keyState(pr)
        if (s == 1) return if (withEnc) "المفتاح محفوظ ومشفّر" else "المفتاح محفوظ"
        if (s == 2) return "المفتاح محفوظ لكن تعذّر فتحه، احذفه وأدخله من جديد"
        return "لا يوجد مفتاح"
    }

    private fun saveKeyNow() {
        val f = keyField
        if (f == null) return
        val raw = f.text.toString()
        if (raw.isBlank()) {
            Ui.toast(this, "الصق المفتاح أولًا")
            return
        }
        val err = Store.saveKey(pageName, raw)
        if (err == null) {
            f.setText("")
            Ui.toast(this, "تم حفظ المفتاح مشفّرًا على الجهاز")
            build()
        } else {
            Ui.toast(this, err)
        }
    }

    // يحفظ ما كُتب في الحقول تلقائيًا عند الخروج أو قبل الاختبار
    private fun saveFields() {
        val k = keyField
        if (k != null && k.text.toString().isNotBlank()) {
            val err = Store.saveKey(pageName, k.text.toString())
            if (err == null) {
                k.setText("")
                Ui.toast(this, "تم حفظ المفتاح")
            } else if (err.startsWith("تعذّر")) {
                Ui.toast(this, err)
            }
        }
        val m = modelField
        if (m != null) Store.setModel(pageName, m.text.toString())
        val d = promptField
        if (d != null) Store.setDescribePrompt(d.text.toString())
    }

    private fun chooseModel(pr: String) {
        val list = ArrayList<String>()
        list.add("تلقائي (يجرّب النماذج بالترتيب)")
        list.addAll(Ai.pickList(pr))
        Ui.choose(this, "نماذج " + Store.pname(pr), list) { i ->
            val v = if (i == 0) "" else list[i]
            Store.setModel(pr, v)
            Ui.toast(this, if (v.isEmpty()) "تم اختيار التلقائي" else "تم اختيار " + v)
            build()
        }
    }

    private fun testProvider(pr: String) {
        saveFields()
        if (!Store.hasKey(pr)) {
            if (Store.keyState(pr) == 2) {
                Ui.message(this, "اختبار الاتصال", Store.missingKeyMsg(pr))
            } else {
                Ui.message(this, "اختبار الاتصال", "لا يوجد مفتاح محفوظ لـ" + Store.pname(pr) + ". الصق المفتاح واضغط حفظ المفتاح أولًا.")
            }
            return
        }
        testToken++
        val my = testToken
        Ui.toast(this, "جاري اختبار الاتصال")
        Http.thread(ownerTag) {
            val r = Ai.askProvider(pr, listOf(Msg("user", "Reply with exactly: OK")), { my != testToken }, { })
            runOnUiThread {
                val t = r.text
                if (t != null) {
                    var extra = ""
                    if (pr == "gemini" && Store.good().isNotEmpty()) extra = " النموذج الذي اشتغل: " + Store.good() + "."
                    Ui.message(this, "نتيجة الاختبار", "الاتصال بـ" + Store.pname(pr) + " يعمل." + extra + " الرد: " + t)
                } else {
                    Ui.message(this, "نتيجة الاختبار", "فشل الاتصال: " + (r.error ?: ""))
                }
            }
        }
    }

    // ---------------- الخصوصية وإدارة البيانات ----------------
    private class OpResult(val name: String, val ok: Boolean, val detail: String)

    private fun confirm(title: String, msg: String, yes: String, onYes: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    // تقرير صادق: لا نقول "تم" لو جزء فشل
    private fun report(results: List<OpResult>) {
        val sb = StringBuilder()
        var bad = 0
        for (r in results) {
            if (r.ok) sb.append("تم: ") else { sb.append("تعذّر: "); bad++ }
            sb.append(r.name).append(". ").append(r.detail).append("\n")
        }
        if (bad > 0) sb.append("\nبعض العناصر لم تُمسح، جرّب مرة أخرى.")
        Ui.message(this, if (bad == 0) "تم المسح" else "اكتمل المسح مع أخطاء", sb.toString().trim())
        build()
    }

    private fun opImages(): OpResult {
        val r = Privacy.delete(Privacy.imageFiles(this))
        return OpResult("الصور وملفات PDF المؤقتة", r.second == 0, "حُذف " + r.first + " ملف" + (if (r.second > 0) "، وتعذّر حذف " + r.second else ""))
    }

    private fun opAudio(): OpResult {
        AudioPlayer.stop()
        val r = Privacy.delete(Privacy.audioFiles(this))
        if (r.second == 0) {
            Session.lastAudioPath = ""
            Session.lastDryPath = ""
        }
        return OpResult("ملفات الصوت المؤقتة", r.second == 0, "حُذف " + r.first + " ملف" + (if (r.second > 0) "، وتعذّر حذف " + r.second else ""))
    }

    private fun opSession(): OpResult {
        Privacy.clearSession()
        return OpResult("النتائج والترجمات المؤقتة في الذاكرة", true, "تم مسحها")
    }

    private fun opHistory(): OpResult {
        val n = History.count()
        val ok = History.clear()
        return OpResult("سجل النتائج المحفوظ", ok, if (ok) "حُذف " + n + " نتيجة" else "تعذّر حذف ملف السجل")
    }

    private fun opKeys(): OpResult {
        for (p in listOf("gemini", "groq", "openrouter")) Store.removeKey(p)
        var left = 0
        for (p in Store.PROVIDERS) if (Store.keyState(p) != 0) left++
        return OpResult("مفاتيح API", left == 0, if (left == 0) "حُذفت كلها" else "تعذّر حذف " + left + " مفتاح")
    }

    private fun opSettings(): OpResult {
        val ok = Store.clearSettings()
        return OpResult("إعدادات التطبيق", ok, if (ok) "رجعت للوضع الافتراضي" else "تعذّر المسح")
    }

    private fun savedKeysText(): String {
        val names = ArrayList<String>()
        for (p in Store.PROVIDERS) if (Store.keyState(p) != 0) names.add(Store.pname(p))
        return if (names.isEmpty()) "لا توجد مفاتيح محفوظة" else names.joinToString("، ")
    }

    private fun privacyPage() {
        val p = Page(this, "الخصوصية وإدارة البيانات")
        p.section("ماذا يُحفظ على جهازك")
        p.text("مفاتيح API مشفّرة، وإعدادات التطبيق، وملفات مؤقتة مثل صور الكاميرا وملفات الصوت، وتبقى حتى تمسحها من إدارة البيانات. والنتائج لا تُحفظ إلا لو فعّلت حفظ السجل بنفسك.", 16f)
        p.section("ماذا يُرسَل إلى الإنترنت")
        p.text("عند وصف صورة أو قراءة ملف PDF أو الدردشة أو الكتابة أو الترجمة أو تحويل النص إلى صوت، تُرسَل الصورة أو صفحات الملف أو النص إلى المزود الذي تستخدمه، Gemini أو Groq، ويعالجها المزود حسب سياسته. وعند الدردشة حول نتيجة تُرسَل معها النتيجة السابقة والصورة لأن الدردشة تحتاج السياق. التطبيق لا يرسل السجل القديم ولا صورك السابقة من تلقاء نفسه.", 16f)
        p.section("ماذا يعمل بدون إنترنت")
        p.text("القراءة بصوت النظام، وفتح النتائج المحفوظة في السجل، وإدارة الإعدادات والملفات. أما وصف الصور والدردشة والترجمة وأصوات Gemini فتحتاج إنترنت.", 16f)
        p.text("التطبيق لا يستخدم إعلانات ولا أدوات تتبع ولا إحصاءات خارجية. والملفات التي تحفظها أنت في التنزيلات أو المعرض لا يمسحها التطبيق أبدًا.", 16f)
        p.section("سجل النتائج")
        p.check("حفظ سجل النتائج على الجهاز", Store.historyOn()) { v ->
            Store.setHistoryOn(v)
            Ui.toast(this, if (v) "تم تفعيل حفظ السجل. النتائج الجديدة تُحفظ على جهازك فقط" else "تم إيقاف حفظ السجل. ما حُفظ سابقًا يبقى حتى تحذفه")
        }
        p.label("مقفول افتراضيًا. لو فعّلته تُحفظ نصوص النتائج الجديدة على جهازك فقط، ولا تُرفع لأي مكان، ولا تُحفظ الصور. الدردشة الإضافية لا تُحفظ.")
        p.button("عرض السجل المحفوظ (" + History.count() + " نتيجة)") { open("history") }
        p.section("إحصاءات الاستخدام")
        p.button("عدد طلبات الشبكة (محلي على جهازك)") { open("usage") }
        p.section("إدارة البيانات")
        p.button("مسح البيانات وإدارة الملفات") { open("data") }
        p.bottomButton("رجوع") { finish() }
    }

    private fun usagePage() {
        val p = Page(this, "إحصاءات الاستخدام")
        p.label("العدّاد محلي على جهازك فقط. بيحسب طلبات الشبكة الفعلية اللي أرسلها التطبيق، بما فيها إعادة المحاولة والمحاولات المتوازية، ولا يحفظ أي نص أو صورة. ولا يعرض تكلفة ولا حصة متبقية، لأن المزودين لا يرسلون هذه المعلومة للتطبيق.")
        val rows = Usage.rows()
        if (Usage.total() == 0) {
            p.text("لا توجد طلبات مسجلة بعد.", 17f)
        } else {
            for (r in rows) {
                p.text(r.label + ": اليوم " + r.todayOk + " ناجح و" + r.todayFail + " فاشل. الإجمالي " + r.allOk + " ناجح و" + r.allFail + " فاشل.", 16f)
            }
        }
        p.button("تصفير العدّادات") {
            confirm("تصفير العدّادات", "سيتم تصفير كل عدّادات الاستخدام. لن يتأثر أي شيء آخر.", "نعم، صفّر") {
                Usage.reset()
                Ui.toast(this, "تم تصفير العدّادات")
                build()
            }
        }
        p.bottomButton("رجوع") { finish() }
    }

    private fun historyPage() {
        val p = Page(this, "السجل المحفوظ")
        val items = History.list()
        if (items.isEmpty()) {
            p.text("لا توجد نتائج محفوظة.", 17f)
        } else {
            p.label("عدد النتائج المحفوظة: " + items.size + ". اضغط على نتيجة لعرضها أو نسخها أو حذفها.")
            for (h in items) {
                val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(h.id))
                val head = h.text.replace("\n", " ").take(40)
                p.button(date + "، " + h.title + ": " + head) {
                    Ui.choose(this, h.title, listOf("عرض النص كاملًا", "نسخ النص", "حذف هذه النتيجة", "إلغاء")) { i ->
                        if (i == 0) {
                            Ui.message(this, h.title, h.text)
                        } else if (i == 1) {
                            Ui.copy(this, h.text)
                        } else if (i == 2) {
                            confirm("حذف نتيجة", "هل تريد حذف هذه النتيجة من السجل؟", "نعم، احذف") {
                                val ok = History.remove(h.id)
                                Ui.toast(this, if (ok) "تم حذف النتيجة من السجل" else "تعذّر حذف النتيجة")
                                build()
                            }
                        }
                    }
                }
            }
            p.button("حذف السجل كله") {
                confirm("حذف السجل كله", "سيتم حذف " + items.size + " نتيجة محفوظة نهائيًا. لن يتأثر أي ملف حفظته في التنزيلات.", "نعم، احذف الكل") {
                    report(listOf(opHistory()))
                }
            }
        }
        p.bottomButton("رجوع") { finish() }
    }

    private fun dataPage() {
        val imgs = Privacy.imageFiles(this)
        val aud = Privacy.audioFiles(this)
        val hc = History.count()
        val keysTxt = savedKeysText()
        val imgInfo = imgs.size.toString() + " ملف، " + Privacy.sizeText(Privacy.bytes(imgs))
        val audInfo = aud.size.toString() + " ملف، " + Privacy.sizeText(Privacy.bytes(aud))
        val p = Page(this, "مسح البيانات وإدارة الملفات")
        p.label("كل زر يطلب تأكيدًا قبل المسح، وبعده يخبرك بما حُذف وما تعذّر حذفه. الملفات التي حفظتها أنت في التنزيلات أو المعرض لا تُمسح أبدًا.")
        p.section("مسح كل نوع على حدة")
        p.button("مسح الصور وملفات PDF المؤقتة (" + imgInfo + ")") {
            confirm("مسح الصور وملفات PDF المؤقتة", "سيتم مسح " + imgInfo + " من الصور وملفات PDF المؤقتة التي أنشأها التطبيق. صور المعرض لا تتأثر.", "نعم، امسح") {
                report(listOf(opImages()))
            }
        }
        p.button("مسح ملفات الصوت المؤقتة (" + audInfo + ")") {
            confirm("مسح ملفات الصوت المؤقتة", "سيتم مسح " + audInfo + " من ملفات الصوت المؤقتة، وسيتوقف أي تشغيل جارٍ. ما حفظته في التنزيلات لا يتأثر.", "نعم، امسح") {
                report(listOf(opAudio()))
            }
        }
        p.button("مسح النتائج والترجمات المؤقتة من الذاكرة") {
            confirm("مسح النتائج المؤقتة", "سيتم مسح آخر نتيجة وآخر ترجمة ومحادثة الجلسة الحالية من الذاكرة.", "نعم، امسح") {
                report(listOf(opSession()))
            }
        }
        p.button("مسح سجل النتائج المحفوظ (" + hc + " نتيجة)") {
            confirm("مسح السجل", "سيتم حذف " + hc + " نتيجة محفوظة نهائيًا.", "نعم، امسح") {
                report(listOf(opHistory()))
            }
        }
        p.button("حذف مفاتيح API المحفوظة (" + keysTxt + ")") {
            confirm("حذف مفاتيح API", "سيتم حذف المفاتيح التالية: " + keysTxt + ". ستحتاج لإدخالها من جديد لتستخدم التطبيق.", "نعم، احذف المفاتيح") {
                report(listOf(opKeys()))
            }
        }
        p.button("مسح إعدادات التطبيق (النماذج والأصوات والخيارات)") {
            confirm("مسح الإعدادات", "ستعود إعدادات التطبيق للوضع الافتراضي: النماذج والأصوات والموسيقى وباقي الخيارات، وتتصفّر عدّادات الاستخدام. المفاتيح لا تتأثر بهذا الزر.", "نعم، امسح") {
                report(listOf(opSettings()))
            }
        }
        p.section("مسح الكل")
        p.button("مسح بيانات التطبيق المحلية كلها") {
            val msg = "سيتم مسح الآتي:\n" +
                "الصور وملفات PDF المؤقتة: " + imgInfo + "\n" +
                "ملفات الصوت المؤقتة: " + audInfo + "\n" +
                "النتائج والترجمات المؤقتة في الذاكرة\n" +
                "سجل النتائج المحفوظ: " + hc + " نتيجة\n" +
                "مفاتيح API: " + keysTxt + "\n" +
                "إعدادات التطبيق وعدّادات الاستخدام\n\n" +
                "لن يُمسح: أي ملف حفظته أنت في التنزيلات أو المعرض."
            confirm("مسح بيانات التطبيق المحلية", msg, "نعم، امسح كل ذلك") {
                report(listOf(opImages(), opAudio(), opSession(), opHistory(), opKeys(), opSettings()))
            }
        }
        p.bottomButton("رجوع") { finish() }
    }

    // ---------------- تعليمات الوصف ----------------
    private fun describePage() {
        val p = Page(this, "تعليمات وصف الصور")
        p.label("هذه التعليمات تُستخدم عند وصف الصور. يُحفظ التعديل تلقائيًا عند الخروج.")
        promptField = p.edit("تعليمات الوصف", Store.describePrompt(), 8, false)
        p.button("استعادة التعليمات الافتراضية") {
            Store.setDescribePrompt("")
            promptField?.setText(Prompts.DEFAULT_DESCRIBE)
            Ui.toast(this, "تمت استعادة التعليمات الافتراضية")
        }
        p.bottomButton("رجوع") { finish() }
    }

    // ---------------- القراءة الصوتية ----------------
    private fun readingPage() {
        val p = Page(this, "القراءة الصوتية")
        p.button("اختيار محرك القراءة") { chooseEngine() }
        p.button("سرعة القراءة الحالية: " + Store.rate() + ". اضغط للتغيير") { chooseRate() }
        p.check("قراءة النتيجة صوتيًا تلقائيًا", Store.autoSpeak()) { v -> Store.setAutoSpeak(v) }
        p.button("اختبار النطق") { Speaker.speak("أهلًا بك، هذه تجربة لمحرك النطق في المساعد البصري الذكي.") }
        p.button("فتح إعدادات الصوت في النظام") {
            try {
                startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            } catch (e: Exception) {
                Ui.toast(this, "تعذر فتح إعدادات الصوت")
            }
        }
        p.bottomButton("رجوع") { finish() }
    }

    private fun chooseEngine() {
        val engines = Speaker.engines()
        val labels = ArrayList<String>()
        labels.add("محرك النظام الافتراضي")
        for (e in engines) labels.add(e.label.toString())
        Ui.choose(this, "محرك القراءة", labels) { i ->
            if (i == 0) {
                Speaker.setEngine("")
                Ui.toast(this, "تم اختيار المحرك الافتراضي")
            } else {
                Speaker.setEngine(engines[i - 1].name)
                Ui.toast(this, "تم اختيار " + engines[i - 1].label.toString())
            }
        }
    }

    private fun chooseRate() {
        val labels = ArrayList<String>()
        for (r in rates) labels.add("سرعة " + r + (if (r == Store.rate()) " (الحالية)" else ""))
        Ui.choose(this, "سرعة القراءة", labels) { i ->
            Speaker.setRate(rates[i])
            build()
            Speaker.speak("هذه تجربة للسرعة الجديدة")
        }
    }

    // ---------------- تحويل النص إلى صوت ----------------
    private fun ttsHubPage() {
        val p = Page(this, "إعدادات تحويل النص إلى صوت")
        val n = Store.nVoices()
        p.section("الصوت والقراءة")
        p.button("المحرك: " + engineLabel()) { chooseTtsEngine() }
        var vd = ""
        for (x in Prompts.VOICES) if (x.first == Store.ttsVoice()) vd = x.second
        p.button(voiceLine(vd)) { chooseVoice() }
        if (Store.ttsEngine() != "groq") {
            p.button("الانفعال: " + Prompts.EMO[Store.ttsEmotion()].first) { chooseEmotion() }
            p.button("اللهجة: " + Prompts.ACCENTS[Store.ttsAccent()].first) { chooseAccent() }
            p.button("سرعة الكلام: " + Prompts.PACE[Store.ttsPace()].first) { choosePace() }
            p.button("نموذج الصوت: " + ttsModelLabel()) { chooseTtsModel() }
        }
        p.button("تجربة الصوت الحالي") { playSample() }
        p.button("سرعة القراءة بمحرك النظام وإعداداته") { open("reading") }
        p.section("الأصوات المتعددة")
        p.button("عدد الأصوات: " + (if (n <= 1) "صوت واحد" else n.toString())) { chooseNVoices() }
        p.button("توزيع الأصوات: " + mixNames[Store.mixMode()].substringBefore(" (")) { chooseMixMode() }
        if (n > 1) {
            p.button("اختيار الأصوات الإضافية: " + TtsEngine.activeVoices().joinToString("، ")) { chooseExtraVoices(n) }
        }
        p.section("الترجمة")
        p.check("الترجمة قبل التحويل مفعّلة (كل تحويل يترجم النص أولًا)", Store.ttsTranslateOn()) { v -> Store.setTtsTranslateOn(v) }
        p.button("لغة الترجمة قبل التحويل: " + Prompts.LANGS[Store.ttsLang()].first) { chooseLang() }
        p.button("نموذج الترجمة: " + trModelLabel()) { chooseTrModel() }
        p.section("موسيقى ومؤثرات صوتية (مطر، بحر، طيور، أدعية، ومزج على ملف جاهز)")
        p.check("مزج الموسيقى والمؤثرات مع الصوت عند كل تحويل", Store.fxOn()) { v -> Store.setFxOn(v) }
        p.button("الموسيقى: " + Fx.musicLabel(Store.fxMusic())) { chooseFx("music") }
        p.button("مؤثر البيئة الأول: " + Fx.ambLabel(Store.fxAmb1())) { chooseFx("amb1") }
        p.button("مؤثر البيئة الثاني: " + Fx.ambLabel(Store.fxAmb2())) { chooseFx("amb2") }
        p.button("كل إعدادات الموسيقى والمؤثرات (المستويات، المقدمة، الخاتمة، العينات، المزج)") { open("fx") }
        p.section("المفاتيح والإعدادات المتقدمة")
        val g = if (Store.hasKey("gemini")) "موجود" else "مش موجود"
        val q = if (Store.hasKey("groq")) "موجود" else "مش موجود"
        p.button("المفاتيح: Gemini " + g + "، Groq " + q) { open("general") }
        p.button("إعدادات متقدمة لتحويل النص إلى صوت: إعادة تجربة النماذج، فتح الملف، نسخ المسار، نسخ الترجمة، حذف الملف المؤقت") { open("ttsadv") }
        p.bottomButton("رجوع") { finish() }
    }

    private fun engineLabel(): String {
        val e = Store.ttsEngine()
        return if (e == "system") "صوت النظام" else if (e == "groq") "Groq" else "Gemini"
    }

    private fun voiceLine(geminiDesc: String): String {
        if (Store.ttsEngine() == "groq") {
            var d = ""
            for (x in GroqTts.VOICES_AR) if (x.first == Store.groqVoice()) d = x.second
            return "الصوت: " + Store.groqVoice() + " - " + d
        }
        return "الصوت: " + Store.ttsVoice() + " - " + geminiDesc
    }

    private fun ttsModelLabel(): String {
        var mn = Store.ttsModel()
        for (m in Prompts.TTS_MODELS) if (m.first == mn) mn = m.second
        return mn
    }

    private fun ttsVoicePage() {
        val p = Page(this, "إعدادات الصوت والقراءة")
        p.button("المحرك: " + engineLabel()) { chooseTtsEngine() }
        var vd = ""
        for (x in Prompts.VOICES) if (x.first == Store.ttsVoice()) vd = x.second
        p.button(voiceLine(vd)) { chooseVoice() }
        if (Store.ttsEngine() != "groq") {
            p.button("الانفعال: " + Prompts.EMO[Store.ttsEmotion()].first) { chooseEmotion() }
            p.button("اللهجة: " + Prompts.ACCENTS[Store.ttsAccent()].first) { chooseAccent() }
            p.button("سرعة الكلام: " + Prompts.PACE[Store.ttsPace()].first) { choosePace() }
            p.button("نموذج الصوت: " + ttsModelLabel()) { chooseTtsModel() }
        }
        p.button("لغة الترجمة قبل التحويل: " + Prompts.LANGS[Store.ttsLang()].first) { chooseLang() }
        val nv = Store.nVoices()
        p.button("عدد الأصوات: " + (if (nv <= 1) "صوت واحد" else nv.toString())) { chooseNVoices() }
        p.button("توزيع الأصوات: " + mixNames[Store.mixMode()].substringBefore(" (")) { chooseMixMode() }
        if (nv > 1) {
            p.button("اختيار الأصوات الإضافية: " + TtsEngine.activeVoices().joinToString("، ")) { chooseExtraVoices(nv) }
        }
        p.button("موسيقى ومؤثرات صوتية (مطر، بحر، طيور، أدعية، ومزج على ملف جاهز)") { open("fx") }
        p.button("تجربة الصوت الحالي") { playSample() }
        p.button("سرعة القراءة بمحرك النظام وإعداداته") { open("reading") }
        p.bottomButton("رجوع") { finish() }
    }

    private fun trModelLabel(): String {
        val m = Store.ttsTrModel()
        return if (m.isEmpty()) "تلقائي" else m
    }

    private fun tttransPage() {
        val p = Page(this, "إعدادات الترجمة")
        p.check("الترجمة قبل التحويل مفعّلة (كل تحويل يترجم النص أولًا)", Store.ttsTranslateOn()) { v -> Store.setTtsTranslateOn(v) }
        p.button("لغة الترجمة: " + Prompts.LANGS[Store.ttsLang()].first) { chooseLang() }
        p.button("نموذج الترجمة: " + trModelLabel()) { chooseTrModel() }
        p.label("زر ترجمة وقراءة في شاشة التحويل يترجم دائمًا حتى لو الإعداد معطّل.")
        p.bottomButton("رجوع") { finish() }
    }

    private val mixNames = listOf("يدوي بالأرقام (اكتب في أول السطر رقم الصوت ثم نقطتين، مثل 2: كلام الصوت الثاني)", "كل سطر بصوت", "كل فقرة بصوت (الفقرات بينها سطر فاضي)")

    private fun ttsAdvPage() {
        val p = Page(this, "إعدادات متقدمة")
        p.button("المحرك: " + engineLabel()) { chooseTtsEngine() }
        val n = Store.nVoices()
        p.button("عدد الأصوات: " + (if (n <= 1) "صوت واحد" else n.toString())) { chooseNVoices() }
        p.button("توزيع الأصوات: " + mixNames[Store.mixMode()].substringBefore(" (")) { chooseMixMode() }
        if (n > 1) {
            p.button("اختيار الأصوات الإضافية: " + TtsEngine.activeVoices().joinToString("، ")) { chooseExtraVoices(n) }
        }
        if (Store.ttsEngine() != "groq") {
            p.button("نموذج Gemini للصوت: " + ttsModelLabel()) { chooseTtsModel() }
        }
        p.button("نموذج الترجمة: " + trModelLabel()) { chooseTrModel() }
        p.button("إعادة تجربة نماذج Gemini اللي حصتها خلصت") {
            Store.saveBad(HashMap<String, Long>())
            Ui.toast(this, "تم مسح قائمة النماذج المتوقفة، هتتجرب كلها من جديد")
        }
        p.button("فتح الملف بتطبيق تاني") { openFileElsewhere() }
        p.button("نسخ مسار الملف") {
            val path = Session.lastAudioPath
            if (path.isEmpty()) Ui.toast(this, "مفيش ملف صوتي لسه") else Ui.copy(this, path)
        }
        p.button("نسخ الترجمة") {
            if (Session.lastTranslation.isEmpty()) Ui.toast(this, "مفيش ترجمة لسه") else Ui.copy(this, Session.lastTranslation)
        }
        p.button("حذف الملف المؤقت") { deleteTemp() }
        p.bottomButton("رجوع") { finish() }
    }

    private fun chooseTtsEngine() {
        Ui.choose(this, "محرك التحويل", listOf("Gemini (أصوات ذكاء اصطناعي)", "صوت النظام (محرك نطق الهاتف)", "Groq (أصوات Orpheus، العربية بلهجة سعودية)")) { i ->
            Store.setTtsEngine(if (i == 0) "gemini" else if (i == 1) "system" else "groq")
            build()
        }
    }

    private fun chooseNVoices() {
        val labels = ArrayList<String>()
        labels.add("صوت واحد")
        for (k in 2..8) labels.add(k.toString() + " أصوات")
        Ui.choose(this, "عدد الأصوات (الصوت رقم 1 هو اللي في إعدادات الصوت)", labels) { i ->
            Store.setNVoices(i + 1)
            if (i + 1 > 1) chooseExtraVoices(i + 1) else build()
        }
    }

    private fun chooseExtraVoices(n: Int) {
        val extras = ArrayList<String>()
        fun ask(idx: Int) {
            if (idx > n) {
                Store.setExtraVoices(extras)
                Ui.toast(this, "تم اختيار الأصوات")
                build()
                return
            }
            val labels = ArrayList<String>()
            for (x in Prompts.VOICES) labels.add(x.first + " - " + x.second)
            Ui.choose(this, "اختيار الصوت رقم " + idx, labels) { i ->
                extras.add(Prompts.VOICES[i].first)
                ask(idx + 1)
            }
        }
        ask(2)
    }

    private fun chooseMixMode() {
        Ui.choose(this, "توزيع الأصوات", mixNames) { i ->
            Store.setMixMode(i)
            if (Store.nVoices() <= 1) Ui.toast(this, "طريقة التوزيع اتحفظت. اختار عدد الأصوات عشان التوزيع يشتغل")
            build()
        }
    }

    private fun chooseTrModel() {
        val list = ArrayList<String>()
        list.add("تلقائي")
        list.addAll(Ai.GEMINI_PICK)
        Ui.choose(this, "نموذج الترجمة", list) { i ->
            Store.setTtsTrModel(if (i == 0) "" else list[i])
            build()
        }
    }

    private fun openFileElsewhere() {
        val path = Session.lastAudioPath
        if (path.isEmpty() || !File(path).exists()) {
            Ui.toast(this, "مفيش ملف صوتي لسه")
            return
        }
        val uri = Files.insertDownload(this, "SmartVision_" + Files.stamp() + ".wav", "audio/wav", File(path).readBytes())
        if (uri == null) {
            Ui.toast(this, "الفتح بتطبيق تاني يحتاج أندرويد 10 أو أحدث")
            return
        }
        val i = Intent(Intent.ACTION_VIEW)
        i.setDataAndType(uri, "audio/wav")
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(i, "فتح الملف بتطبيق"))
        } catch (e: Exception) {
            Ui.toast(this, "مفيش تطبيق يفتح الملف")
        }
    }

    private fun deleteTemp() {
        AudioPlayer.stop()
        var n = 0
        val files = cacheDir.listFiles()
        if (files != null) {
            for (f in files) {
                if (f.name.startsWith("tts_") || f.name.startsWith("sample") || f.name.startsWith("fx_")) {
                    if (f.delete()) n++
                }
            }
        }
        Session.lastAudioPath = ""
        Session.lastDryPath = ""
        Ui.toast(this, "تم حذف " + n + " ملف مؤقت")
    }

    // ---------------- موسيقى ومؤثرات ----------------
    private fun fxPage() {
        val p = Page(this, "موسيقى ومؤثرات صوتية")
        p.check("مزج الموسيقى والمؤثرات مع الصوت عند كل تحويل", Store.fxOn()) { v -> Store.setFxOn(v) }
        p.button("الموسيقى: " + Fx.musicLabel(Store.fxMusic())) { chooseFx("music") }
        p.button("مؤثر البيئة الأول: " + Fx.ambLabel(Store.fxAmb1())) { chooseFx("amb1") }
        p.button("مؤثر البيئة الثاني: " + Fx.ambLabel(Store.fxAmb2())) { chooseFx("amb2") }
        p.button("مستوى الموسيقى: " + Store.fxVol(0) + "%") { chooseVol(0) }
        p.button("مستوى المؤثر الأول: " + Store.fxVol(1) + "%") { chooseVol(1) }
        p.button("مستوى المؤثر الثاني: " + Store.fxVol(2) + "%") { chooseVol(2) }
        p.button("مقدمة قبل الكلام: " + Store.fxIntro() + " ثانية") { chooseSecs(true) }
        p.button("خاتمة بعد الكلام: " + Store.fxOutro() + " ثانية") { chooseSecs(false) }
        p.button("عينة من الموسيقى المختارة") { fxPreview("music", Store.fxMusic()) }
        p.button("عينة من المؤثر الأول") { fxPreview("amb", Store.fxAmb1()) }
        p.button("عينة من المؤثر الثاني") { fxPreview("amb", Store.fxAmb2()) }
        p.button("مزج الآن على آخر ملف صوتي جاهز") { mixNow() }
        p.label("الموسيقى والمؤثرات بتتولد بالكود جوه التطبيق، من غير إنترنت.")
        p.bottomButton("رجوع") { finish() }
    }

    private fun setFx(kind: String, id: String) {
        if (kind == "music") Store.setFxMusic(id)
        else if (kind == "amb1") Store.setFxAmb1(id)
        else Store.setFxAmb2(id)
    }

    private fun chooseFx(kind: String) {
        val items = if (kind == "music") Fx.MUSIC else Fx.AMBS
        val type = if (kind == "music") "music" else "amb"
        val groups = ArrayList<String>()
        for (x in items) if (!groups.contains(x.group)) groups.add(x.group)
        val top = ArrayList<String>()
        top.add("بدون")
        top.addAll(groups)
        Ui.choose(this, if (kind == "music") "اختيار الموسيقى" else "اختيار المؤثر", top) { gi ->
            if (gi == 0) {
                setFx(kind, "")
                build()
            } else {
                val g = groups[gi - 1]
                val sub = items.filter { x -> x.group == g }
                val labels = ArrayList<String>()
                for (x in sub) labels.add(x.label)
                Ui.choose(this, g, labels) { si ->
                    setFx(kind, sub[si].id)
                    build()
                    fxPreview(type, sub[si].id)
                }
            }
        }
    }

    private fun chooseVol(i: Int) {
        val vals = listOf(0, 10, 20, 30, 40, 50, 60, 70, 80, 100)
        val labels = ArrayList<String>()
        for (v in vals) labels.add(v.toString() + "%")
        Ui.choose(this, "المستوى", labels) { k ->
            Store.setFxVol(i, vals[k])
            build()
        }
    }

    private fun chooseSecs(intro: Boolean) {
        val labels = ArrayList<String>()
        for (k in 0..12) labels.add(k.toString() + " ثانية")
        Ui.choose(this, if (intro) "مقدمة قبل الكلام" else "خاتمة بعد الكلام", labels) { k ->
            if (intro) Store.setFxIntro(k) else Store.setFxOutro(k)
            build()
        }
    }

    private fun fxPreview(type: String, id: String) {
        if (id.isEmpty()) {
            Ui.toast(this, "اختار الأول")
            return
        }
        testToken++
        val my = testToken
        Speaker.stop()
        AudioPlayer.stop()
        Ui.toast(this, "جاري تجهيز العينة")
        Http.thread(ownerTag) {
            try {
                val pcm = Fx.preview(type, id, 24000)
                if (my != testToken) return@thread
                val olds = cacheDir.listFiles()
                if (olds != null) {
                    for (o in olds) {
                        if (o.isFile && o.name.startsWith("fx_sample") && o.name.endsWith(".wav")) o.delete()
                    }
                }
                val f = File(cacheDir, "fx_sample_" + System.currentTimeMillis() + ".wav")
                f.writeBytes(TtsEngine.wav(pcm, 24000))
                runOnUiThread {
                    if (my == testToken) {
                        Speaker.stop()
                        AudioPlayer.play(f.absolutePath) { }
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread { if (my == testToken) Ui.toast(this, "تعذر تجهيز العينة") }
            }
        }
    }

    private fun mixNow() {
        val dry = Session.lastDryPath
        val pcm = if (dry.isEmpty()) null else TtsEngine.readWavPcm(dry)
        if (pcm == null) {
            Ui.toast(this, "حوّل نصًا إلى صوت الأول، وبعدها اعمل المزج")
            return
        }
        Ui.toast(this, "جاري المزج")
        val rate = Session.lastRate
        Http.thread(ownerTag) {
            try {
                val mixed = Fx.mix(pcm, rate, Store.fxMusic(), Store.fxAmb1(), Store.fxAmb2(),
                    Store.fxVol(0), Store.fxVol(1), Store.fxVol(2), Store.fxIntro(), Store.fxOutro())
                val f = File(cacheDir, "tts_mix_" + Files.stamp() + ".wav")
                f.writeBytes(TtsEngine.wav(mixed, rate))
                runOnUiThread {
                    Session.lastAudioPath = f.absolutePath
                    Speaker.stop()
                    if (!AudioPlayer.play(f.absolutePath) { }) Ui.toast(this, "تم المزج لكن تعذر التشغيل")
                    else Ui.toast(this, "تم المزج، والملف الجديد هو آخر ملف جاهز")
                }
            } catch (e: Throwable) {
                runOnUiThread { Ui.toast(this, "تعذر المزج") }
            }
        }
    }

    private fun chooseVoice() {
        if (Store.ttsEngine() == "groq") {
            val gl = ArrayList<String>()
            for (x in GroqTts.VOICES_AR) gl.add(x.first + " - " + x.second)
            Ui.choose(this, "اختيار صوت Groq", gl) { i ->
                Store.setGroqVoice(GroqTts.VOICES_AR[i].first)
                build()
                playSample()
            }
            return
        }
        val labels = ArrayList<String>()
        for (x in Prompts.VOICES) labels.add(x.first + " - " + x.second)
        Ui.choose(this, "اختيار الصوت", labels) { i ->
            Store.setTtsVoice(Prompts.VOICES[i].first)
            build()
            playSample()
        }
    }

    private fun chooseEmotion() {
        val labels = ArrayList<String>()
        for (x in Prompts.EMO) labels.add(x.first)
        Ui.choose(this, "اختيار الانفعال", labels) { i ->
            Store.setTtsEmotion(i)
            build()
        }
    }

    private fun chooseAccent() {
        val labels = ArrayList<String>()
        for (x in Prompts.ACCENTS) labels.add(x.first)
        Ui.choose(this, "اختيار اللهجة", labels) { i ->
            Store.setTtsAccent(i)
            build()
        }
    }

    private fun choosePace() {
        val labels = ArrayList<String>()
        for (x in Prompts.PACE) labels.add(x.first)
        Ui.choose(this, "سرعة الكلام", labels) { i ->
            Store.setTtsPace(i)
            build()
        }
    }

    private fun chooseTtsModel() {
        val labels = ArrayList<String>()
        for (x in Prompts.TTS_MODELS) labels.add(x.second)
        Ui.choose(this, "نموذج الصوت (إذا انتهت حصته يجرّب التالي تلقائيًا)", labels) { i ->
            Store.setTtsModel(Prompts.TTS_MODELS[i].first)
            build()
        }
    }

    private fun chooseLang() {
        val labels = ArrayList<String>()
        for (x in Prompts.LANGS) labels.add(x.first)
        Ui.choose(this, "لغة الترجمة قبل التحويل", labels) { i ->
            Store.setTtsLang(i)
            build()
        }
    }

    private fun playSample() {
        val groq = Store.ttsEngine() == "groq"
        if (groq) {
            if (!Store.hasKey("groq")) {
                Ui.toast(this, "تجربة الصوت تحتاج مفتاح Groq")
                return
            }
        } else if (!Store.hasKey("gemini")) {
            Ui.toast(this, "تجربة الصوت تحتاج مفتاح Gemini")
            return
        }
        // نوقف أي تشغيل أو طلب عينة سابق فورًا قبل تجهيز العينة الجديدة
        testToken++
        val my = testToken
        Speaker.stop()
        AudioPlayer.stop()
        Http.cancelOwner(ownerTag)
        Ui.toast(this, "جاري تجهيز العينة")
        Http.thread(ownerTag) {
            val sampleText = "أهلًا بك، هذه تجربة بسيطة للصوت الذي سيقرأ لك النص."
            val out = if (groq) {
                GroqTts.synth(sampleText, Store.groqVoice(), { my != testToken }, { })
            } else {
                TtsEngine.synthChunk(sampleText, Store.ttsVoice(), TtsEngine.styleText(), { my != testToken }, { })
            }
            val pcm = out.pcm
            runOnUiThread {
                // لو بدأت تجربة أحدث نتجاهل هذه العينة القديمة ولا نشغّلها
                if (my != testToken) return@runOnUiThread
                if (pcm == null) {
                    Ui.toast(this, "تعذرت العينة: " + (out.error ?: ""))
                } else {
                    try {
                        // اسم جديد لكل عينة، وبنمسح القديم، حتى لا نكتب فوق ملف المشغّل لسه بيقرا منه
                        val olds = cacheDir.listFiles()
                        if (olds != null) {
                            for (o in olds) {
                                if (o.isFile && o.name.startsWith("sample") && o.name.endsWith(".wav")) o.delete()
                            }
                        }
                        val f = File(cacheDir, "sample_" + System.currentTimeMillis() + ".wav")
                        f.writeBytes(TtsEngine.wav(TtsEngine.pad(pcm, out.rate), out.rate))
                        Speaker.stop()
                        AudioPlayer.play(f.absolutePath) { }
                    } catch (e: Exception) {
                        Ui.toast(this, "تعذر تشغيل العينة")
                    }
                }
            }
        }
    }

    // ---------------- إعدادات المحادثة الصوتية الحية ----------------
    // نفس مفاتيح الحفظ اللي بتقراها شاشة المحادثة الحية (live_voice)
    private fun livePage() {
        val lp = getSharedPreferences("live_voice", MODE_PRIVATE)
        val p = Page(this, "إعدادات المحادثة الصوتية الحية")
        p.text("أي تغيير هنا بيتحفظ فورًا، وبيشتغل من المحادثة الحية الجاية.", 16f)
        val hv = lp.getInt("half", -1)
        val halfOn = if (hv == -1) !LiveAudio(this).headsetConnected() else hv == 1
        p.section("الميكروفون")
        p.check("وقف الميكروفون وقت كلام الذكاء الاصطناعي (أحسن لو من غير سماعة)", halfOn) { v ->
            lp.edit().putInt("half", if (v) 1 else 0).apply()
        }
        p.section("اللغة والصوت والنموذج")
        val ar = lp.getString("lang", "ar") == "ar"
        p.button("اللغة: " + (if (ar) "عربي مصري" else "English") + ". اضغط للتغيير") {
            Ui.choose(this, "اللغة", listOf("عربي مصري", "English")) { i ->
                lp.edit().putString("lang", if (i == 0) "ar" else "en").apply()
                build()
            }
        }
        p.button("الصوت: " + (lp.getString("voice", "Kore") ?: "Kore") + ". اضغط للاختيار") {
            Ui.choose(this, "اختار الصوت", LiveActivity.VOICES) { i ->
                lp.edit().putString("voice", LiveActivity.VOICES[i]).apply()
                build()
            }
        }
        val m = lp.getString("model", "auto") ?: "auto"
        p.button("النموذج: " + (if (m == "auto" || !LiveActivity.MODELS.contains(m)) "تلقائي" else m) + ". اضغط للاختيار") {
            val items = ArrayList<String>()
            items.add("تلقائي (الأحدث ثم الأقدم)")
            items.addAll(LiveActivity.MODELS)
            Ui.choose(this, "اختار النموذج", items) { i ->
                lp.edit().putString("model", if (i == 0) "auto" else LiveActivity.MODELS[i - 1]).apply()
                build()
            }
        }
        p.bottomButton("رجوع") { finish() }
    }

    // ---------------- المساعدة ----------------
    private fun helpPage() {
        val p = Page(this, "المساعدة وحول التطبيق")
        p.text("كل قسم هنا له عنوان. اسحب بين العناوين للتنقل بسرعة بين الأقسام.", 16f)

        p.section("البداية والمفاتيح")
        p.text("التطبيق يعمل بمفاتيحك أنت. من الإعدادات افتح الإعدادات العامة ثم إعدادات Gemini أو Groq، والصق المفتاح، واضغط حفظ المفتاح. مفتاح Gemini من aistudio.google.com/apikey، ومفتاح Groq من console.groq.com/keys. المفاتيح تُحفظ مشفّرة على جهازك.", 16f)
        p.text("لا يوجد زر حفظ للإعدادات. كل اختيار يُطبَّق فورًا، وما تكتبه في الحقول يُحفظ عند الخروج من الصفحة.", 16f)

        p.section("الشاشة الرئيسية")
        p.text("في أول الشاشة زر القائمة، وفيها قراءة الأخبار ثم الإعدادات. وفي أسفل الشاشة ثلاثة تبويبات: الرؤية، الراديو، الصوت. عند اختيار تبويب ينتقل التركيز إلى أول وظيفة فيه.", 16f)

        p.section("تبويب الرؤية: الوظائف الأساسية")
        p.text("وصف صورة من المعرض. وصف المشهد بالكاميرا. التعرف على العملات. قراءة النصوص من صورة. التعرف على الألوان. والدردشة مع صورة، وفيها تسأل عن صورة وتكمل الأسئلة.", 16f)
        p.text("ويمكنك مشاركة صورة أو لقطة شاشة من أي تطبيق إلى هذا التطبيق، فيسألك ماذا تريد منها.", 16f)

        p.section("تبويب الرؤية: الفيديو")
        p.text("وصف فيديو من الجهاز. وصف أو تلخيص رابط يوتيوب. وعرض آخر وصف فيديو. وفي كل مرة تختار بين وصف تفصيلي، وملخص سريع، ونص حرفي، وهو كتابة الكلام المسموع في الفيديو كما قيل بالضبط.", 16f)
        p.text("ويمكنك مشاركة فيديو من أي تطبيق، مثل تيليجرام أو المعرض أو تيك توك أو فيسبوك لو التطبيق بيشارك ملف الفيديو نفسه، فيسألك التطبيق عن نوع النتيجة مباشرة. التطبيق ما بيحفظش نسخة من الفيديو على جهازك. لو التطبيق بيشارك رابط بس، فالتطبيق ما بيفتحش غير روابط يوتيوب. احفظ الفيديو على الجهاز واختاره من وصف فيديو من الجهاز.", 16f)

        p.section("تبويب الرؤية: أدوات الصور المتخصصة")
        p.text("العملات الورقية. قراءة النصوص. الألوان. الأشياء والمنتجات. قراءة الكابتشا. وصف الأشخاص. النباتات والحيوانات والفواكه. قراءة الترجمة الظاهرة على فيديو مصوّر. وترجمة النص الموجود داخل صورة.", 16f)

        p.section("تبويب الرؤية: مساعدات الحياة اليومية")
        p.text("البحث عن شيء في المكان. قراءة عبوة دواء أو منتج صحي. قراءة مستند أو فاتورة أو خطاب. قراءة اللافتات وأرقام الغرف والأبواب. الملابس والألوان واقتراح تنسيق. أسعار المنتجات والمقارنة بينها. الأجهزة ولوحات الأزرار. والبحث عن الكراسي والمقاعد.", 16f)

        p.section("بعد النتيجة")
        p.text("بعد كل نتيجة يمكنك الاستماع، والنسخ، والمشاركة، والحفظ في ملف، والدردشة حول النتيجة بأسئلة إضافية، وتكرار المهمة.", 16f)

        p.section("قارئ الباركود")
        p.text("من تبويب الرؤية. وجّه الكاميرا للباركود وهيقرأه لوحده بصوت التطبيق، من غير إنترنت. يقرأ أرقام المنتجات وكيو آر وغيرهم. لو الباركود EAN أو UPC وفيه إنترنت، بيدوّر كمان على اسم المنتج في Open Food Facts، وهي قاعدة بيانات مفتوحة، والمنتجات المصرية ناقصة فيها كتير، ولو ما لقاش الاسم بيقولك الرقم. فيه أزرار: كرر آخر نتيجة، ونسخ الباركود، والفلاش، وإيقاف الكاميرا.", 16f)

        p.section("الاتجاهات والقبلة")
        p.text("من تبويب الرؤية. أول ما تفتح الشاشة بتقول الاتجاه الحالي بالاسم والدرجات، والقبلة على يمينك أو شمالك بكام درجة. الزر قول تاني يعيد الكلام، والزر ثبّت القبلة يقولك لف يمين أو شمال، ويقولك أول ما تبقى قدام القبلة، ويطلع نغمة قصيرة طول ما إنت قدامها. أمسك الموبايل مسطح في إيدك. الموقع بيتاخد مرة واحدة بس لحساب القبلة، وبعدها بتشتغل بدون إنترنت. لو البوصلة مش دقيقة هتطلب منك تحرك الموبايل على شكل رقم تمانية.", 16f)

        p.section("قراءة البطاقات")
        p.text("من تبويب الرؤية. بطاقة بنك أو عضوية: وجّه الكاميرا للبطاقة وقلّبها ببطء، وهيقرأ الرقم على مجموعات وتاريخ الانتهاء والاسم لو موجود. بطاقة الرقم القومي: بيصوّر بعد خمس ثواني، ويقرأ الاسم والرقم، ويحسب تاريخ الميلاد ومحافظة الميلاد من الرقم نفسه. الرقم القومي بالعربي يحتاج إنترنت ومفتاح Gemini، وبيسألك موافقة مرة واحدة. التطبيق ما بيحفظش صورة البطاقة ولا أرقامها في أي مكان، وبيمسح النتيجة أول ما تخرج من الشاشة، ومنع لقطات الشاشة فيها.", 16f)

        p.section("الألوان")
        p.text("من تبويب الرؤية. صوّر أي حاجة وهيصور بعد خمس ثواني، ويقولك لونها بالمصري. لو الصورة فيها أكتر من لون بيقول الغالب الأول وبعدين الباقي، ولو الإضاءة مش كفاية بيقول كده ومش بيخمّن. الشغل كله على الموبايل من غير إنترنت.", 16f)

        p.section("مطابقة الملابس")
        p.text("من تبويب الرؤية. بيصوّر القطعة الأولى، ويقولك لونها، وبعدين تطلب منك القطعة التانية. وبعدها يقولك ينفعوا مع بعض ولا لأ وليه، في جملة قصيرة. فيه زر من الأول لو عايز تبدأ من جديد، وزر قول النتيجة تاني.", 16f)

        p.section("قارئ العدادات")
        p.text("من تبويب الرؤية. صوّر أرقام عداد الكهرباء أو المياه أو الغاز. بيقرا الأرقام السودة لوحدها، والأرقام الحمرا (الكسور) لوحدها. لو الأرقام مش واضحة بيقولك إنه مش قادر يقراها بدل ما يخترع رقم. القراية على الموبايل نفسه من غير إنترنت.", 16f)

        p.section("الأماكن القريبة")
        p.text("من تبويب الرؤية. اختار النوع: صيدلية، مستشفى، سوبر ماركت، مسجد، أو بنك. بياخد قراءة موقع واحدة بس، ويدور على أقرب واحد في حدود كيلومترين، ويقولك اسمه والمسافة بالمتر، ولو البوصلة شغالة يقولك على يمينك ولا شمالك. وفيه زر يفتح المكان في تطبيق الخرائط للمشي. لو مفيش حاجة قريبة بيقولك كده. محتاج إنترنت وإذن الموقع.", 16f)

        p.section("الخط اليدوي")
        p.text("من تبويب الرؤية. صوّر ورقة مكتوبة بإيد حد وهو هيقراها بصوت عالي. الصورة بتتبعت لجوجل مرة واحدة لكل قراية بعد موافقة أول مرة، ومش بتتحفظ على الجهاز، والشاشة ممنوع تتاخد منها لقطات. محتاج إنترنت ومفتاح Gemini.", 16f)

        p.section("التعرف على العملات")
        p.text("من تبويب الرؤية أو من أدوات الصور. من الإعدادات يمكنك ضبط فتح الكاميرا تلقائيًا، والفلاش، واستخدام الكاميرا الأمامية، والتعرف التلقائي المستمر بدون إنترنت.", 16f)

        p.section("تبويب الراديو")
        p.text("إذاعات ماسبيرو. المحطات الرقمية والخاصة. كل المحطات. المفضلة. محطات أضفتها أنت. الإذاعات العربية حسب القسم والدولة. والقنوات التلفزيونية المصرية والعربية بالصوت فقط.", 16f)
        p.text("في شاشة الراديو: المحطة السابقة والتالية، تشغيل وإيقاف، إيقاف مؤقت، تسجيل، مؤقت النوم، إضافة للمفضلة، والبحث بالاسم في كل المحطات. وزر خيارات أخرى فيه معلومات المحطة وإضافة محطة وتحديث القائمة.", 16f)

        p.section("تبويب الصوت: المحادثة الصوتية الحية")
        p.text("محادثة بالصوت مع الذكاء الاصطناعي، يرد عليك بصوته فورًا. تحتاج مفتاح Gemini وإذن الميكروفون وإنترنت. الأفضل سماعة لتقليل الصدى.", 16f)
        p.text("أزرار الشاشة بالترتيب: ابدأ المحادثة. كتم الميكروفون. اسكت الرد الحالي. شوف اللي قدامي. أوصف ما أمامي. ثم المزيد، وفيه نص المحادثة وشرح الشاشة.", 16f)
        p.text("شوف اللي قدامي: يصوّر صورة واحدة بكاميرا التطبيق ويرسلها، فيصف لك ما فيها، ويقول لك كيف تحرك الهاتف إن كانت الصورة غير واضحة.", 16f)
        p.text("أوصف ما أمامي: زر تشغيل وإيقاف. يبقي الكاميرا تعمل ويرسل صورة كل ثانية. يستهلك إنترنت أكثر، ويقصّر عمر المحادثة. ويتوقف عند إيقافه، أو إنهاء المحادثة، أو غلق الشاشة، أو مكالمة. إيقافه لا يوقف المحادثة.", 16f)
        p.text("الصور تُرسل إلى Gemini من جوجل، وعلى الخطة المجانية قد تستخدمها جوجل لتحسين منتجاتها. التطبيق لا يحفظ هذه الصور. وتظهر موافقة مرة واحدة عند أول استخدام للكاميرا.", 16f)
        p.text("إعدادات المحادثة: وقف الميكروفون وقت كلام الذكاء الاصطناعي، واللغة، والصوت، والنموذج. مكانها في الإعدادات، إعدادات المحادثة الصوتية الحية.", 16f)

        p.section("تبويب الصوت: القراءة والكتابة")
        p.text("تحويل النص إلى صوت: يحتاج مفتاح Gemini، ويمكن القراءة الفورية بمحرك النظام بدون مفتاح. وفيه اختيار الصوت واللهجة والسرعة والمؤثرات.", 16f)
        p.text("قراءة ملف PDF. ويمكنك أيضًا فتح ملف PDF أو مشاركته من تطبيق آخر إلى هذا التطبيق.", 16f)
        p.text("الكتابة بالذكاء الاصطناعي. ترجمة نص. واسأل الذكاء الاصطناعي.", 16f)

        p.section("قراءة الأخبار")
        p.text("من زر القائمة في الشاشة الرئيسية. أخبار محلية وعربية ودولية، والصحف، والمقالات. لا تحتاج مفاتيح. تُقرأ بمحرك النطق على هاتفك، وتُترجم المصادر الأجنبية للعربية، ويمكنك اختيار الدولة. وفي القائمة شرح خاص لقارئ الأخبار.", 16f)

        p.section("الإعدادات")
        p.text("ستة أقسام: الإعدادات العامة، والتعرف على العملات، وتحويل النص إلى صوت، وقراءة الأخبار، والمحادثة الصوتية الحية، والإعدادات المتقدمة.", 16f)
        p.text("الإعدادات العامة فيها مفاتيح المزوّدين، والتبديل التلقائي عند فشل المزود الأساسي، ونغمة فتح التطبيق، وتعليمات وصف الصور، وسرعة القراءة، والخصوصية وإدارة البيانات وسجل النتائج.", 16f)
        p.text("الإعدادات المتقدمة فيها النماذج، وتنزيل نموذج العملات، ومسح الملفات والبيانات، وعدد طلبات الشبكة، وعرض آخر خطأ.", 16f)

        p.section("تنبيهات")
        p.text("نتيجة الكابتشا قد تخطئ في الحروف المتشابهة. ولا تعتمد على وصف الأدوية أو الأطعمة وحده، وراجع الصيدلي أو المختص. وكذلك لا تعتمد على وصف الكاميرا الحية وحده في الطريق أو في الأماكن الخطرة.", 16f)

        p.section("عن التطبيق")
        p.text("المساعد البصري الذكي تطبيق مستقل يعمل بمفاتيحك أنت، ولا يحتاج Jieshuo Plus. الطلبات تذهب مباشرة إلى المزوّد الذي تختاره.", 16f)
        p.bottomButton("رجوع") { finish() }
    }
}
