package com.mostafa.smartvision

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

// وصف وتلخيص وكتابة نص الفيديو بالذكاء الاصطناعي: فيديو من الجهاز، أو فيديو مُشارَك من تطبيق تاني، أو رابط يوتيوب
class VideoActivity : Activity() {
    // علامة هذه الشاشة: إلغاء طلباتها لا يقطع طلبات شاشة أخرى
    private val ownerTag = "vid" + System.identityHashCode(this)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var resultHead: TextView
    private lateinit var result: TextView
    private lateinit var btnSpeak: Button
    private lateinit var btnCopy: Button
    private lateinit var btnShare: Button
    private lateinit var btnSave: Button
    private lateinit var btnLast: Button
    private lateinit var linkBox: EditText
    private lateinit var btnDetail: Button
    private lateinit var btnSummary: Button
    private lateinit var btnTranscript: Button
    private lateinit var btnPick: Button
    private lateinit var btnCancel: Button
    private var job: VideoJob? = null
    private var working = false
    private var token = 0
    private var startedAt = 0L
    private val reqPick = 61

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Speaker.init(this)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val p = Page(this, "وصف الفيديو بالذكاء الاصطناعي")

        // منطقة المحتوى: الحالة، ثم النتيجة وأزرارها
        status = p.text("اختار فيديو من الجهاز، أو شارك فيديو من أي تطبيق، أو الصق رابط فيديو يوتيوب، وبعدها اختار وصف تفصيلي أو ملخص سريع أو نص حرفي.", 17f)
        Ui.live(status)
        resultHead = p.section("النتيجة")
        result = p.text("", 18f)
        result.setTextIsSelectable(true)
        btnSpeak = p.button("استماع / إيقاف الاستماع") { toggleSpeak() }
        btnCopy = p.button("نسخ النص") { Ui.copy(this, result.text.toString()) }
        btnShare = p.button("مشاركة النص") { Ui.share(this, result.text.toString()) }
        btnSave = p.button("حفظ في ملف") { saveFile() }
        btnLast = p.button("عرض آخر وصف") { showLast() }
        hideResult()

        // أسفل الشاشة: حقل الرابط مع زر اللصق، ثم أزرار الوصف، ثم اختيار فيديو الجهاز
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.layoutDirection = View.LAYOUT_DIRECTION_RTL
        linkBox = EditText(this)
        linkBox.hint = "الصق الرابط هنا"
        linkBox.contentDescription = "رابط فيديو يوتيوب"
        linkBox.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        row.addView(linkBox, LinearLayout.LayoutParams(0, -2, 1f))
        val paste = mk("لصق") { pasteLink() }
        paste.contentDescription = "لصق الرابط من الحافظة"
        row.addView(paste, LinearLayout.LayoutParams(-2, -2))
        p.pinned.addView(row)

        val modes = LinearLayout(this)
        modes.orientation = LinearLayout.VERTICAL
        modes.layoutDirection = View.LAYOUT_DIRECTION_RTL
        btnDetail = mk("وصف تفصيلي للرابط") { startLink(VideoAi.MODE_DETAIL) }
        btnSummary = mk("ملخص سريع للرابط") { startLink(VideoAi.MODE_SUMMARY) }
        btnTranscript = mk("نص حرفي للرابط") { startLink(VideoAi.MODE_TRANSCRIPT) }
        modes.addView(btnDetail, LinearLayout.LayoutParams(-1, -2))
        modes.addView(btnSummary, LinearLayout.LayoutParams(-1, -2))
        modes.addView(btnTranscript, LinearLayout.LayoutParams(-1, -2))
        p.pinned.addView(modes)

        btnPick = p.pinnedButton("اختيار فيديو من الجهاز") { pickVideo() }
        btnCancel = p.pinnedButton("إلغاء العملية الجارية") { cancelWork() }
        btnCancel.visibility = View.GONE
        p.bottomButton("رجوع") { finish() }

        if (savedInstanceState == null) {
            if (intent.action == Intent.ACTION_SEND) {
                handleShared(intent)
            } else {
                when (intent.getStringExtra("action") ?: "") {
                    "pick" -> pickVideo()
                    "last" -> showLast()
                }
            }
        }
    }

    // الفيديو المُشارَك: ملف جاي من تطبيق تاني (EXTRA_STREAM)، وده بنرفعه مباشرة من غير ما نحفظ منه نسخة على الجهاز
    private fun sharedStream(i: Intent): Uri? {
        var u: Uri? = null
        try {
            @Suppress("DEPRECATION")
            u = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        } catch (e: Exception) { }
        if (u == null) {
            try {
                val cd = i.clipData
                if (cd != null && cd.itemCount > 0) u = cd.getItemAt(0).uri
            } catch (e: Exception) { }
        }
        return u
    }

    // اختيار نوع النتيجة: وصف تفصيلي، أو ملخص سريع، أو نص حرفي
    private fun chooseMode(title: String, onMode: (Int) -> Unit) {
        Ui.choose(this, title, listOf("وصف تفصيلي", "ملخص سريع", "نص حرفي")) { n ->
            onMode(if (n == 1) VideoAi.MODE_SUMMARY else if (n == 2) VideoAi.MODE_TRANSCRIPT else VideoAi.MODE_DETAIL)
        }
    }

    // مشاركة من تطبيق تاني: فيديو (ملف) أو رابط يوتيوب. أي رابط تاني بنقول بوضوح إنه مش مدعوم
    private fun handleShared(i: Intent) {
        val stream = sharedStream(i)
        if (stream != null) {
            val type = (i.type ?: "")
            if (type.startsWith("video/") || type.isEmpty() || type == "*/*") {
                if (!needKey()) return
                val name = nameOf(stream)
                status.text = "وصلني فيديو من تطبيق تاني. اختار وصف تفصيلي أو ملخص سريع أو نص حرفي."
                chooseMode("إزاي تحب أتعامل مع الفيديو المُشارَك؟") { mode ->
                    begin(VideoAi.titleFor(mode, true), "تم استلام الفيديو " + name + ".") { j, prog -> VideoAi.describeFile(this, stream, mode, j, prog) }
                }
                return
            }
        }
        val t = (i.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: "").toString().trim()
        if (t.isEmpty()) {
            status.text = "المشاركة وصلت فاضية. جرّب تشارك الفيديو تاني، أو رابط فيديو يوتيوب."
            return
        }
        val url = VideoAi.parseYoutube(t)
        if (url == null) {
            val m = VideoAi.badLinkMessage(t)
            linkBox.setText(t.take(500))
            status.text = m
            Ui.message(this, "الرابط غير مدعوم", m)
            return
        }
        linkBox.setText(url)
        if (!needKey()) return
        status.text = "وصلني رابط فيديو يوتيوب. اختار وصف تفصيلي أو ملخص سريع أو نص حرفي."
        chooseMode("إزاي تحب أتعامل مع فيديو يوتيوب؟") { mode -> startLink(mode) }
    }

    private fun mk(label: String, action: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.textSize = 16f
        b.isAllCaps = false
        b.setOnClickListener { action() }
        return b
    }

    // ---------- المصدر: رابط ----------
    private fun pasteLink() {
        val t = Ui.pasteText(this).trim()
        if (t.isEmpty()) {
            status.text = "الحافظة فاضية. انسخ رابط الفيديو الأول وبعدين اضغط لصق."
            return
        }
        linkBox.setText(t)
        linkBox.setSelection(linkBox.text.length)
        if (VideoAi.parseYoutube(t) != null) {
            status.text = "تم لصق رابط يوتيوب صالح. اختار وصف تفصيلي أو ملخص سريع أو نص حرفي للرابط."
        } else {
            status.text = VideoAi.badLinkMessage(t)
        }
    }

    private fun startLink(mode: Int) {
        if (working) {
            busyMsg()
            return
        }
        val raw = linkBox.text.toString().trim()
        if (raw.isEmpty()) {
            status.text = "اكتب أو الصق رابط فيديو يوتيوب الأول، أو استخدم زر لصق. والتطبيق مش بيفتح روابط غير يوتيوب."
            return
        }
        val url = VideoAi.parseYoutube(raw)
        if (url == null) {
            val m = VideoAi.badLinkMessage(raw)
            status.text = m
            Ui.message(this, "الرابط غير صالح", m)
            return
        }
        if (!needKey()) return
        val title = VideoAi.titleFor(mode, false)
        begin(title, "جاري تجهيز فيديو يوتيوب للتحليل.") { j, prog -> VideoAi.describeYoutube(url, mode, j, prog) }
    }

    // ---------- المصدر: الجهاز ----------
    private fun pickVideo() {
        if (working) {
            busyMsg()
            return
        }
        if (!needKey()) return
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.type = "video/*"
        i.addCategory(Intent.CATEGORY_OPENABLE)
        try {
            startActivityForResult(i, reqPick)
        } catch (e: Exception) {
            status.text = "تعذر فتح منتقي الفيديوهات."
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val d = data?.data
        if (requestCode == reqPick && resultCode == RESULT_OK && d != null) {
            val name = nameOf(d)
            chooseMode("إزاي تحب أتعامل مع الفيديو؟") { mode ->
                begin(VideoAi.titleFor(mode, true), "تم اختيار الفيديو " + name + ".") { j, prog -> VideoAi.describeFile(this, d, mode, j, prog) }
            }
        }
    }

    private fun nameOf(uri: Uri): String {
        try {
            val c = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (c != null) {
                c.use {
                    if (it.moveToFirst()) {
                        val ix = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (ix >= 0) return it.getString(ix) ?: "الفيديو"
                    }
                }
            }
        } catch (e: Exception) { }
        return "الفيديو"
    }

    private fun needKey(): Boolean {
        if (Store.hasKey("gemini")) return true
        Ui.message(this, "مفتاح Gemini", "وصف الفيديو يحتاج مفتاح Gemini. أضفه من الإعدادات أولًا.")
        return false
    }

    private fun busyMsg() {
        status.text = "فيه عملية شغالة دلوقتي. استنى تخلص أو اضغط إلغاء العملية الجارية."
    }

    // ---------- تشغيل العملية ----------
    private val tick = object : Runnable {
        override fun run() {
            if (!working) return
            val sec = (System.currentTimeMillis() - startedAt) / 1000L
            status.text = "لسه شغال على الفيديو، مر " + sec + " ثانية. تقدر توقف من زر إلغاء العملية الجارية."
            ui.postDelayed(this, 30000L)
        }
    }

    private val autoSpeakRun = Runnable {
        val t = result.text.toString()
        if (!working && t.isNotBlank()) Speaker.speak(t)
    }

    private fun begin(title: String, firstMsg: String, work: (VideoJob, (String) -> Unit) -> AiResult) {
        working = true
        token++
        val my = token
        Speaker.stop()
        ui.removeCallbacks(autoSpeakRun)
        val j = VideoJob(ownerTag)
        job = j
        hideResult()
        setBusy(true)
        startedAt = System.currentTimeMillis()
        status.text = firstMsg + " تقدر توقف في أي وقت من زر إلغاء العملية الجارية."
        ui.postDelayed(tick, 30000L)
        Http.thread(ownerTag) {
            val r: AiResult = try {
                work(j) { m -> runOnUiThread { if (my == token && working) status.text = m } }
            } catch (e: Throwable) {
                AiResult(null, if (j.cancelled) "تم إلغاء العملية." else "حصل خطأ غير متوقع أثناء معالجة الفيديو.")
            }
            runOnUiThread { if (my == token) finishWork(title, r, j.cancelled) }
        }
    }

    private fun setBusy(b: Boolean) {
        btnCancel.visibility = if (b) View.VISIBLE else View.GONE
        btnDetail.isEnabled = !b
        btnSummary.isEnabled = !b
        btnTranscript.isEnabled = !b
        btnPick.isEnabled = !b
    }

    private fun endWork() {
        working = false
        job = null
        ui.removeCallbacks(tick)
        setBusy(false)
    }

    private fun cancelWork() {
        val j = job
        if (!working || j == null) return
        token++
        j.cancel()
        endWork()
        status.text = "تم إلغاء العملية."
    }

    private fun finishWork(title: String, r: AiResult, cancelled: Boolean) {
        endWork()
        val t = r.text
        if (t != null && t.isNotBlank()) {
            VideoLast.title = title
            VideoLast.text = t
            History.add(title, t)
            showResult(title, t)
            val words = t.trim().split(Regex("\\s+")).size
            status.text = "اكتمل " + title + ". عدد الكلمات حوالي " + words + ". النتيجة في قسم النتيجة، وتقدر تسمعها أو تنسخها أو تشاركها."
            if (Store.autoSpeak()) ui.postDelayed(autoSpeakRun, 2500L)
        } else if (cancelled) {
            status.text = "تم إلغاء العملية."
        } else {
            val m = r.error ?: "حصل خطأ غير معروف."
            status.text = "تعذّر الوصف. " + m
            Ui.message(this, "تعذّر الوصف", m)
        }
    }

    // ---------- النتيجة ----------
    private fun showResult(title: String, text: String) {
        resultHead.text = title
        result.text = text
        val v = View.VISIBLE
        resultHead.visibility = v
        result.visibility = v
        btnSpeak.visibility = v
        btnCopy.visibility = v
        btnShare.visibility = v
        btnSave.visibility = v
    }

    private fun hideResult() {
        val g = View.GONE
        resultHead.visibility = g
        result.visibility = g
        result.text = ""
        btnSpeak.visibility = g
        btnCopy.visibility = g
        btnShare.visibility = g
        btnSave.visibility = g
    }

    private fun showLast() {
        if (working) {
            busyMsg()
            return
        }
        var title = VideoLast.title
        var text = VideoLast.text
        if (text.isBlank()) {
            // لو حفظ السجل شغّال، ندوّر في السجل على آخر وصف فيديو
            for (h in History.list()) {
                if (h.title.startsWith("وصف تفصيلي لفيديو") || h.title.startsWith("ملخص سريع لفيديو") || h.title.startsWith("نص حرفي لفيديو")) {
                    title = h.title
                    text = h.text
                    break
                }
            }
        }
        if (text.isBlank()) {
            status.text = "لسه ماعملتش وصف فيديو. اختار فيديو أو الصق رابط الأول."
            return
        }
        Speaker.stop()
        ui.removeCallbacks(autoSpeakRun)
        showResult(title, text)
        status.text = "ده آخر وصف فيديو: " + title + "."
    }

    private fun toggleSpeak() {
        if (Speaker.isSpeaking()) {
            Speaker.stop()
        } else {
            Speaker.speak(result.text.toString())
        }
    }

    private fun saveFile() {
        val t = result.text.toString()
        if (t.isBlank()) return
        val r = Files.save(this, "SmartVision_Video_" + Files.stamp() + ".txt", "text/plain", t.toByteArray(Charsets.UTF_8))
        status.text = if (r != null) "تم الحفظ في " + r else "تعذّر حفظ الملف."
    }

    override fun onDestroy() {
        token++
        val j = job
        if (working && j != null) j.cancel()
        ui.removeCallbacksAndMessages(null)
        Speaker.stop()
        super.onDestroy()
    }
}
