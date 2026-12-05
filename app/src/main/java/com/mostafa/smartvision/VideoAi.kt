package com.mostafa.smartvision

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// آخر وصف فيديو اتعمل (في الذاكرة بس، بيتمسح لما التطبيق يتقفل)
object VideoLast {
    @Volatile var title: String = ""
    @Volatile var text: String = ""
}

// عملية وصف فيديو واحدة: بتتلغي من أي مكان (بتقطع الرفع وطلبات الشبكة بتاعتها)
class VideoJob(val ownerTag: String) {
    @Volatile var cancelled = false
    @Volatile var conn: HttpURLConnection? = null

    fun cancel() {
        cancelled = true
        Http.cancelOwner(ownerTag)
        val c = conn
        if (c != null) {
            kotlin.concurrent.thread {
                try { c.disconnect() } catch (e: Exception) { }
            }
        }
    }
}

// وصف وتلخيص الفيديو بـ Gemini: رابط يوتيوب بيتبعت مباشرة، وفيديو الجهاز بيترفع بخدمة الملفات
object VideoAi {
    const val MODE_DETAIL = 0
    const val MODE_SUMMARY = 1
    const val MODE_TRANSCRIPT = 2
    const val MAX_BYTES = 500L * 1024L * 1024L
    private const val BASE = "https://generativelanguage.googleapis.com"
    private const val CANCELLED = "تم إلغاء العملية."

    private const val PROMPT_DETAIL = "أنت تصف فيديو لمستخدم مكفوف لا يرى الشاشة. " +
        "اكتب وصفًا تفصيليًا بالعربية الواضحة والبسيطة، بدون أي مقدمة أو تعليق قبل الوصف أو بعده. " +
        "رتّب الوصف تحت هذه العناوين، كل عنوان في سطر لوحده وينتهي بنقطتين: نظرة عامة، الأشخاص، المكان والأجواء، الأحداث والحركة بالتسلسل الزمني، النصوص الظاهرة، الصوت. " +
        "في نظرة عامة اذكر نوع الفيديو وموضوعه ومدته التقريبية في جملتين. " +
        "في الأشخاص اذكر عددهم وأشكالهم وملابسهم وتعبيرات وجوههم وما يفعله كل واحد منهم. " +
        "في المكان والأجواء اذكر المكان والإضاءة والألوان الأساسية. " +
        "في الأحداث والحركة اكتب المشاهد بالترتيب، وقبل كل مشهد اكتب وقته التقريبي بالكلمات مثل: من الثانية صفر إلى الثانية خمس عشرة، ثم صف ما يحدث وكيف يتحرك الناس والأشياء. " +
        "في النصوص الظاهرة اكتب أي كلام يظهر على الشاشة كما هو، مثل العناوين والترجمة واللافتات، ولو لا يوجد فاكتب: لا توجد نصوص ظاهرة. " +
        "في الصوت اذكر الكلام المسموع بمعناه أو بنصه لو كان واضحًا، والموسيقى والأصوات المهمة. " +
        "لو في جزء غير واضح فقل ذلك ولا تخمّن، ولا تخترع أسماء لأشخاص لا يُذكر اسمهم في الفيديو."

    private const val PROMPT_SUMMARY = "أنت تلخّص فيديو لمستخدم مكفوف. " +
        "اكتب ملخصًا سريعًا ومباشرًا بالعربية الواضحة من ثلاث إلى ست جمل، يوضح ما هو الفيديو ومن فيه وما الفكرة الأساسية أو أهم ما يحدث أو يُقال فيه، ولو فيه نتيجة أو خلاصة فاذكرها في آخر جملة. " +
        "بدون عناوين وبدون مقدمة أو تعليق إضافي. " +
        "لو الفيديو كلام فلخّص مضمون الكلام لا شكل المشهد. " +
        "لو في جزء غير واضح فقل ذلك ولا تخمّن."

    // نص حرفي: الكلام المسموع كما قيل بالضبط، بدون تلخيص ولا ترجمة ولا وصف مشاهد
    private const val PROMPT_TRANSCRIPT = "أنت تكتب نصًا حرفيًا لكلام مسموع في فيديو لمستخدم مكفوف. " +
        "اكتب كل الكلام المنطوق في الفيديو كما قيل بالضبط وبالترتيب، وبنفس لغة المتكلم ولهجته، بدون ترجمة وبدون تلخيص وبدون تصحيح أو تحسين للكلام وبدون إضافة كلمات لم تُقل. " +
        "لا تصف الصورة ولا المشاهد ولا الموسيقى. " +
        "لو في أكثر من متحدث فابدأ كلام كل متحدث في سطر جديد، واكتب قبله: المتحدث الأول، المتحدث الثاني، وهكذا، ثم نقطتين. ولو متحدث واحد فاكتب الكلام فقط بدون عنوان. " +
        "لو في كلمة أو جزء غير واضح فاكتب بدلًا منه: غير واضح، ولا تخمّن. " +
        "لو الكلام في الفيديو غناء فاكتب كلمات الأغنية كما تسمعها. " +
        "لو لا يوجد أي كلام مسموع في الفيديو فاكتب جملة واحدة فقط: لا يوجد كلام مسموع في هذا الفيديو. " +
        "بدون أي مقدمة أو تعليق قبل النص أو بعده."

    private fun promptFor(mode: Int): String {
        val p = if (mode == MODE_TRANSCRIPT) PROMPT_TRANSCRIPT else if (mode == MODE_SUMMARY) PROMPT_SUMMARY else PROMPT_DETAIL
        return p + "\n\n" + PlainText.RULE
    }

    fun titleFor(mode: Int, fromDevice: Boolean): String {
        val a = if (mode == MODE_TRANSCRIPT) "نص حرفي" else if (mode == MODE_SUMMARY) "ملخص سريع" else "وصف تفصيلي"
        return a + (if (fromDevice) " لفيديو من الجهاز" else " لفيديو يوتيوب")
    }

    // ---------- الروابط ----------
    private val idRegex = Regex("^[A-Za-z0-9_-]{11}$")

    // يرجّع الرابط الموحّد لفيديو يوتيوب، أو null لو الرابط مش يوتيوب أو ناقص
    fun parseYoutube(raw: String): String? {
        var s = raw.trim()
        // لو النص فيه كلام مع الرابط (زي نص المشاركة)، ناخد أول رابط بس
        val found = Regex("https?://\\S+").find(s)
        if (found != null) s = found.value
        if (s.isEmpty() || s.contains(" ") || s.contains("\n")) return null
        if (!s.contains("://")) s = "https://" + s
        val u = Uri.parse(s)
        val host = (u.host ?: "").lowercase()
        val seg = u.pathSegments
        var id: String? = null
        if (host == "youtu.be") {
            if (seg.isNotEmpty()) id = seg[0]
        } else if (host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")) {
            if (seg.size > 1 && (seg[0] == "shorts" || seg[0] == "live" || seg[0] == "embed" || seg[0] == "v")) {
                id = seg[1]
            } else if (seg.isNotEmpty() && seg[0] == "watch") {
                id = u.getQueryParameter("v")
            }
        }
        if (id == null || !idRegex.matches(id)) return null
        return "https://www.youtube.com/watch?v=" + id
    }

    // رسالة واضحة لما الرابط مش صالح
    fun badLinkMessage(raw: String): String {
        val s = raw.trim().lowercase()
        val others = listOf("facebook.com", "fb.watch", "fb.com", "tiktok.com", "instagram.com", "twitter.com", "x.com/", "vimeo.com", "dailymotion.com", "snapchat.com")
        for (o in others) {
            if (s.contains(o)) return "التطبيق مش بيفتح روابط غير روابط يوتيوب. الرابط ده من تطبيق تاني. احفظ الفيديو على الجهاز من التطبيق نفسه، وبعدين اختار وصف فيديو من الجهاز. ولو الفيديو وصلك كملف في تيليجرام أو المعرض، شاركه للتطبيق مباشرة من غير رابط."
        }
        if (s.contains("youtube.com") || s.contains("youtu.be")) {
            return "رابط يوتيوب ناقص أو غلط. لازم يكون رابط فيديو واحد كامل، مش قناة ولا قائمة تشغيل. انسخه كامل من زر المشاركة."
        }
        return "الرابط غير صالح. الصق رابط فيديو يوتيوب كامل، يبدأ بـ youtube.com أو youtu.be."
    }

    // ---------- رابط يوتيوب ----------
    fun describeYoutube(url: String, mode: Int, job: VideoJob, progress: (String) -> Unit): AiResult {
        val parts = JSONArray()
        parts.put(JSONObject().put("file_data", JSONObject().put("file_uri", url)))
        parts.put(JSONObject().put("text", promptFor(mode)))
        return generate(parts, job, progress, true)
    }

    // ---------- فيديو من الجهاز ----------
    fun describeFile(ctx: Context, uri: Uri, mode: Int, job: VideoJob, progress: (String) -> Unit): AiResult {
        val key = Store.key("gemini")
        if (key.isEmpty()) return AiResult(null, Store.missingKeyMsg("gemini"))
        if (!Net.isOnline()) return AiResult(null, Errors.net(-1, "offline") ?: "لا يوجد اتصال بالإنترنت.")
        val cr = ctx.contentResolver
        var size = -1L
        var mime = ""
        try {
            mime = cr.getType(uri) ?: ""
        } catch (e: Exception) { }
        try {
            val c = cr.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            if (c != null) {
                c.use {
                    if (it.moveToFirst()) {
                        val ix = it.getColumnIndex(OpenableColumns.SIZE)
                        if (ix >= 0 && !it.isNull(ix)) size = it.getLong(ix)
                    }
                }
            }
        } catch (e: Exception) { }
        if (size <= 0L) {
            try {
                val fd = cr.openAssetFileDescriptor(uri, "r")
                if (fd != null) {
                    size = fd.length
                    fd.close()
                }
            } catch (e: Exception) { }
        }
        if (size <= 0L) return AiResult(null, "تعذّر قراءة الفيديو أو حجمه. جرّب فيديو تاني.")
        if (size > MAX_BYTES) {
            return AiResult(null, "الفيديو كبير (" + Privacy.sizeText(size) + "). الحد الأقصى 500 ميجابايت. اختار فيديو أقصر أو أصغر.")
        }
        if (!mime.startsWith("video/")) mime = "video/mp4"

        progress("جاري رفع الفيديو، حجمه " + Privacy.sizeText(size) + ". ممكن ياخد وقت حسب النت.")
        val up = upload(cr, uri, size, mime, key, job, progress)
        val ue = up.error
        if (ue != null) return AiResult(null, ue)
        try {
            val we = waitActive(up.name, up.state, key, job, progress)
            if (we != null) return AiResult(null, we)
            val parts = JSONArray()
            parts.put(JSONObject().put("file_data", JSONObject().put("mime_type", up.mime).put("file_uri", up.uri)))
            parts.put(JSONObject().put("text", promptFor(mode)))
            return generate(parts, job, progress, false)
        } finally {
            deleteRemote(up.name, key)
        }
    }

    private class Uploaded(val name: String, val uri: String, val mime: String, val state: String, val error: String?)

    private fun upFail(msg: String): Uploaded {
        return Uploaded("", "", "", "", msg)
    }

    // رفع متقطّع على مرحلتين: فتح جلسة، ثم إرسال الملف على دفعات صغيرة (من غير ما نحمّله كله في الذاكرة)
    private fun upload(cr: ContentResolver, uri: Uri, size: Long, mime: String, key: String, job: VideoJob, progress: (String) -> Unit): Uploaded {
        var uploadUrl = ""
        var c1: HttpURLConnection? = null
        try {
            val c = URL(BASE + "/upload/v1beta/files").openConnection() as HttpURLConnection
            c1 = c
            job.conn = c
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15000
            c.readTimeout = 60000
            c.setRequestProperty("x-goog-api-key", key)
            c.setRequestProperty("X-Goog-Upload-Protocol", "resumable")
            c.setRequestProperty("X-Goog-Upload-Command", "start")
            c.setRequestProperty("X-Goog-Upload-Header-Content-Length", size.toString())
            c.setRequestProperty("X-Goog-Upload-Header-Content-Type", mime)
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write("{\"file\":{\"display_name\":\"sv_video\"}}".toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code !in 200..299) {
                val es = c.errorStream
                val txt = if (es == null) "" else es.bufferedReader().use { it.readText() }
                Usage.record("gemini", false)
                return upFail(friendly(code, txt.replace(key, "***"), false))
            }
            uploadUrl = c.getHeaderField("X-Goog-Upload-URL") ?: ""
        } catch (e: Exception) {
            if (job.cancelled) return upFail(CANCELLED)
            Usage.record("gemini", false)
            return upFail("تعذّر الاتصال بالإنترنت أثناء تجهيز رفع الفيديو. تأكد من الشبكة وجرّب تاني.")
        } finally {
            try { c1?.disconnect() } catch (e: Exception) { }
        }
        if (uploadUrl.isEmpty()) return upFail("Gemini ما رجّعش رابط الرفع. جرّب تاني بعد شوية.")

        var c2: HttpURLConnection? = null
        try {
            val c = URL(uploadUrl).openConnection() as HttpURLConnection
            c2 = c
            job.conn = c
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15000
            c.readTimeout = 300000
            c.setFixedLengthStreamingMode(size)
            c.setRequestProperty("X-Goog-Upload-Offset", "0")
            c.setRequestProperty("X-Goog-Upload-Command", "upload, finalize")
            val ins = cr.openInputStream(uri) ?: return upFail("تعذّر قراءة الفيديو من الجهاز.")
            var sent = 0L
            var step = 0
            ins.use { input ->
                c.outputStream.use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (job.cancelled) throw java.io.IOException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sent += n
                        val s = (sent * 4L / size).toInt()
                        if (s != step && s in 1..3) {
                            step = s
                            progress("جاري رفع الفيديو، " + (s * 25) + " في المئة")
                        }
                    }
                }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = if (stream == null) "" else stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) {
                Usage.record("gemini", false)
                return upFail(friendly(code, text.replace(key, "***"), false))
            }
            Usage.record("gemini", true)
            val o = JSONObject(text)
            val f = o.optJSONObject("file") ?: o
            val name = f.optString("name", "")
            val furi = f.optString("uri", "")
            if (name.isEmpty() || furi.isEmpty()) return upFail("رد غير متوقع من Gemini بعد رفع الفيديو.")
            return Uploaded(name, furi, f.optString("mimeType", mime), f.optString("state", ""), null)
        } catch (e: Exception) {
            if (job.cancelled) return upFail(CANCELLED)
            Usage.record("gemini", false)
            return upFail("انقطع الاتصال أثناء رفع الفيديو. تأكد من الشبكة وجرّب تاني.")
        } finally {
            try { c2?.disconnect() } catch (e: Exception) { }
        }
    }

    // Gemini بيجهّز الفيديو بعد الرفع. نستنى لحد ما يبقى جاهز. يرجّع رسالة خطأ أو null لو جاهز
    private fun waitActive(name: String, firstState: String, key: String, job: VideoJob, progress: (String) -> Unit): String? {
        var state = firstState
        val t0 = System.currentTimeMillis()
        var announced = false
        var fails = 0
        while (state != "ACTIVE") {
            if (job.cancelled) return CANCELLED
            if (state == "FAILED") return "Gemini فشل في معالجة الفيديو. ممكن الصيغة مش مدعومة أو الملف تالف."
            if (System.currentTimeMillis() - t0 > 8L * 60L * 1000L) return "معالجة الفيديو عند Gemini أخدت وقت طويل. جرّب فيديو أقصر."
            if (!announced) {
                announced = true
                progress("تم رفع الفيديو. جاري تجهيزه عند Gemini.")
            }
            try {
                Thread.sleep(3000L)
            } catch (e: InterruptedException) {
                return CANCELLED
            }
            val r = Http.get(BASE + "/v1beta/" + name, mapOf("x-goog-api-key" to key), 30000)
            if (job.cancelled || r.code == -2) return CANCELLED
            if (r.code in 200..299) {
                fails = 0
                try {
                    val o = JSONObject(r.body)
                    val f = o.optJSONObject("file") ?: o
                    state = f.optString("state", "")
                    if (state.isEmpty()) state = "ACTIVE"
                } catch (e: Exception) {
                    state = "ACTIVE"
                }
            } else {
                fails++
                if (r.code == -1 && r.body == "offline") return Errors.net(-1, "offline") ?: "لا يوجد اتصال بالإنترنت."
                if (fails >= 4) return "تعذّر التأكد من جاهزية الفيديو عند Gemini. جرّب تاني بعد شوية."
            }
        }
        return null
    }

    // مسح الفيديو المرفوع من Gemini بعد ما نخلص (للخصوصية). لو فشل مش مشكلة، بيتمسح لوحده بعد يومين
    private fun deleteRemote(name: String, key: String) {
        kotlin.concurrent.thread {
            try {
                val c = URL(BASE + "/v1beta/" + name).openConnection() as HttpURLConnection
                c.requestMethod = "DELETE"
                c.connectTimeout = 10000
                c.readTimeout = 15000
                c.setRequestProperty("x-goog-api-key", key)
                val ignored = c.responseCode
                c.disconnect()
            } catch (e: Exception) { }
        }
    }

    // ---------- طلب التوليد (نفس سلسلة النماذج والتجربة التلقائية بتاعة بقية التطبيق) ----------
    private fun modelOrder(): List<String> {
        val first = Store.model("gemini")
        val good = Store.good()
        val bad = Store.badMap()
        val now = System.currentTimeMillis() / 1000
        val cand = ArrayList<String>()
        if (first.isNotEmpty()) cand.add(first)
        if (good.isNotEmpty() && !cand.contains(good)) cand.add(good)
        for (m in Ai.GEMINI_CHAIN) if (!cand.contains(m)) cand.add(m)
        val fresh = ArrayList<String>()
        val stale = ArrayList<String>()
        for (m in cand) {
            val ex = bad[m]
            if (ex != null && ex > now) stale.add(m) else fresh.add(m)
        }
        val out = ArrayList<String>()
        out.addAll(fresh)
        out.addAll(stale)
        return out
    }

    private fun generate(parts: JSONArray, job: VideoJob, progress: (String) -> Unit, youtube: Boolean): AiResult {
        val key = Store.key("gemini")
        if (key.isEmpty()) return AiResult(null, Store.missingKeyMsg("gemini"))
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .toString()
        val bad = Store.badMap()
        val now = System.currentTimeMillis() / 1000
        var lastErr = "تعذّر الحصول على وصف من Gemini."
        var tries = 0
        var n400 = 0
        for (m in modelOrder()) {
            if (job.cancelled) return AiResult(null, CANCELLED)
            if (tries >= 4) break
            tries++
            progress(if (tries == 1) "جاري تحليل الفيديو بالذكاء الاصطناعي. ممكن ياخد دقيقة أو أكتر حسب طول الفيديو." else "جاري تجربة نموذج تاني.")
            val r = Http.post(BASE + "/v1beta/models/" + m + ":generateContent", body, mapOf("x-goog-api-key" to key), 240000)
            if (job.cancelled || r.code == -2) return AiResult(null, CANCELLED)
            if (r.code == 200) {
                val t = extractText(r.body)
                if (t.isNotEmpty()) {
                    bad.remove(m)
                    Store.setGood(m)
                    Store.saveBad(bad)
                    return AiResult(PlainText.clean(t), null)
                }
                lastErr = "النموذج رجّع رد فاضي. ممكن الفيديو اتحجب لأسباب الأمان أو مفيهوش محتوى يتوصف."
                continue
            }
            if (r.code == -1) return AiResult(null, friendly(-1, r.body, youtube))
            if (r.code == -3) return AiResult(null, "تحليل الفيديو أخد وقت أطول من المسموح. جرّب فيديو أقصر.")
            val msg = errMessage(r.body)
            if (r.code == 401 || r.code == 403 || (r.code == 400 && msg.contains("API key", true))) {
                return AiResult(null, friendly(r.code, r.body, youtube))
            }
            if (r.code == 400) {
                if (msg.contains("token", true)) return AiResult(null, "الفيديو طويل على Gemini. جرّب فيديو أقصر.")
                n400++
                lastErr = friendly(400, r.body, youtube)
                if (n400 >= 2) return AiResult(null, lastErr)
                continue
            }
            bad[m] = now + (if (r.code == 404) 21600L else 600L)
            Store.saveBad(bad)
            lastErr = friendly(r.code, r.body, youtube)
        }
        return AiResult(null, lastErr)
    }

    private fun errMessage(body: String): String {
        try {
            val d = JSONObject(body)
            val e = d.opt("error")
            if (e is JSONObject) return e.optString("message", body)
            if (e is String) return e
            val m = d.optString("message", "")
            if (m.isNotEmpty()) return m
        } catch (ex: Exception) {
        }
        return body
    }

    private fun friendly(code: Int, body: String, youtube: Boolean): String {
        val msg = errMessage(body)
        if (code == 401 || (code == 400 && msg.contains("API key", true))) return "مفتاح Gemini غير صحيح. راجع المفتاح من الإعدادات."
        if (code == 403) return "المفتاح مرفوض أو مفيش صلاحية. (" + msg.take(150) + ")"
        if (code == 429) return "الحصة المجانية لـ Gemini خلصت دلوقتي. جرّب بعد شوية."
        if (code == 413) return "حجم الفيديو كبير على Gemini. اختار فيديو أصغر أو أقصر."
        val n = Errors.net(code, body)
        if (n != null) return n
        val hx = Errors.http(code, "Gemini")
        if (hx != null) return hx
        if (code == 400) {
            return if (youtube) {
                "Gemini ماقدرش يفتح الفيديو ده. ممكن يكون خاص أو محذوف أو مقيّد بالعمر أو غير متاح عندهم، أو الرابط غلط. (" + msg.take(120) + ")"
            } else {
                "Gemini رفض الفيديو ده. ممكن الصيغة مش مدعومة. (" + msg.take(120) + ")"
            }
        }
        return "خطأ " + code + " من Gemini: " + msg.take(200)
    }

    private fun extractText(body: String): String {
        try {
            val d = JSONObject(body)
            val cands = d.optJSONArray("candidates") ?: return ""
            if (cands.length() == 0) return ""
            val content = cands.getJSONObject(0).optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (p.has("text") && !p.optBoolean("thought", false)) {
                    if (sb.isNotEmpty()) sb.append("\n")
                    sb.append(p.getString("text"))
                }
            }
            return sb.toString().trim()
        } catch (e: Exception) {
            return ""
        }
    }
}
