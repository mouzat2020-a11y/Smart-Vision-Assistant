package com.mostafa.smartvision.radio

import android.content.Context
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONTokener
import kotlin.coroutines.resume
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

object MasperoStreamResolver {

    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    // نفس هوية الطلبات اللي بتستخدمها إضافة الـ Lua مع Dailymotion
    private const val META_UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

    private data class CachedLink(val resolvedUrl: String, val timestampMs: Long)

    // رابط HLS اتحلّ، و valid معناها إن قايمة الوسائط فيها مقاطع كفاية ومش منتهية (يعني بث شغّال فعلًا)
    private data class Hls(val url: String, val valid: Boolean)

    // وصف آخر قايمة بث اتفحصت (بيظهر في رسالة الراديو لو التشغيل وقف)
    @Volatile var lastInfo: String = "مفيش قايمة اتفحصت لسه"

    private val resolvedCache = ConcurrentHashMap<String, CachedLink>()
    private val savedDailymotionIds = ConcurrentHashMap<String, String>()

    fun isPageUrl(url: String): Boolean {
        val l = url.lowercase()
        if (l.contains(".m3u8") || l.contains(".mp3") || l.contains(".aac") || l.contains(".ogg")) {
            return false
        }
        return l.contains("maspero.eg/stream/") ||
            l.contains("radiomasr.net/live") ||
            l.contains("fastcast4u.com/player/") ||
            l.contains("dailymotion.com/video/") ||
            l.contains("dailymotion.com/embed/video/") ||
            l.contains("dai.ly/")
    }

    // مسح الرابط المحلول من الذاكرة (لو التشغيل فشل بيه) عشان المحاولة الجاية تحلّه من جديد
    fun forget(url: String) {
        resolvedCache.remove(url)
    }

    // صفحات ماسبيرو وراديو مصر: بتتحل زي إضافة الـ Lua (معرّف محفوظ، ثم المتصفح الداخلي، ثم الصفحة)
    private fun isMaspPage(url: String): Boolean {
        val l = url.lowercase()
        return l.contains("maspero.eg/stream/") || l.contains("radiomasr.net/live")
    }

    // معرّفات Dailymotion بتتحفظ على الجهاز عشان تفضل موجودة بعد قفل التطبيق (زي الإضافة بالظبط)
    private fun idPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("masp_dm_ids", Context.MODE_PRIVATE)

    private fun getSavedId(ctx: Context?, url: String): String? {
        savedDailymotionIds[url]?.let { return it }
        val fromDisk = ctx?.let { idPrefs(it).getString(url, null) }
        if (!fromDisk.isNullOrBlank()) {
            savedDailymotionIds[url] = fromDisk
            return fromDisk
        }
        return null
    }

    private fun saveId(ctx: Context?, url: String, id: String) {
        savedDailymotionIds[url] = id
        if (ctx != null) idPrefs(ctx).edit().putString(url, id).apply()
    }

    // اللي بتقبله صفحة ماسبيرو في المتصفح الداخلي: معرّف Dailymotion بس (راديو مصر ممكن كمان رابط بث مباشر)
    private fun acceptMasp(url: String, html: String): String? {
        val ids = extractAllDailymotionIds(html)
        if (ids.isNotEmpty()) return "DM:" + ids.joinToString(",")
        if (url.contains("radiomasr.net", ignoreCase = true)) {
            val urlRegex = Regex("""https?://[^\s"'<>\\]+""")
            for (m in urlRegex.findAll(html)) {
                val low = m.value.lowercase()
                if (low.contains(".m3u8") || low.contains(".mp3") || low.contains(".aac") ||
                    low.contains("radio.co") || low.contains("radiojar")
                ) return "URL:" + m.value
            }
        }
        return null
    }

    fun isExperimentalYoutube(url: String): Boolean {
        val l = url.lowercase()
        return l.contains("youtube.com/") || l.contains("youtu.be/")
    }

    suspend fun resolvePlayableUrl(url: String, ctx: Context? = null): Result<String> = withContext(Dispatchers.IO) {
        if (isExperimentalYoutube(url)) {
            return@withContext runCatching {
                val html = cleanHtml(httpGet(url, referer = null))
                Regex("\"hlsManifestUrl\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)
                    ?: throw IllegalStateException("القناة مش بتبث لايف على يوتيوب دلوقتي")
            }
        }
        if (!isPageUrl(url)) {
            return@withContext Result.success(url)
        }

        val now = System.currentTimeMillis()
        resolvedCache[url]?.let { cached ->
            if (now - cached.timestampMs < 10 * 60_000L) {
                return@withContext Result.success(cached.resolvedUrl)
            }
        }

        runCatching {
            if (isMaspPage(url)) {
                val errs = ArrayList<String>()
                var loose: Hls? = null

                fun done(h: Hls, id: String?): String {
                    if (id != null) saveId(ctx, url, id)
                    resolvedCache[url] = CachedLink(h.url, now)
                    return h.url
                }

                // 1) المعرّف المحفوظ: لازم يطلع بث شغّال فعلًا، وإلا بنمسحه
                val saved = getSavedId(ctx, url)
                if (saved != null) {
                    val h = fetchDailymotionHlsEx(saved, url)
                    if (h != null && h.valid) return@runCatching done(h, saved)
                    errs.add("المعرّف المحفوظ مفيهوش بث شغّال")
                    savedDailymotionIds.remove(url)
                    if (ctx != null) idPrefs(ctx).edit().remove(url).apply()
                    if (h != null && loose == null) loose = h
                }

                // 2) المتصفح الداخلي: بيفتح الصفحة ويقرا كل معرّفات الفيديو بعد ما الجافاسكريبت يشتغل
                if (ctx != null) {
                    val found = webViewHtml(ctx, url) { h -> acceptMasp(url, h) }
                    if (found != null) {
                        if (found.startsWith("DM:")) {
                            for (id in found.substring(3).split(",").take(4)) {
                                if (id.isBlank() || id == saved) continue
                                val h = fetchDailymotionHlsEx(id, url) ?: continue
                                if (h.valid) return@runCatching done(h, id)
                                if (loose == null) loose = h
                            }
                            errs.add("المتصفح لقى معرّفات ومفيش فيها بث شغّال")
                        } else {
                            val direct = found.substring(4)
                            resolvedCache[url] = CachedLink(direct, now)
                            return@runCatching direct
                        }
                    } else {
                        errs.add("المتصفح الداخلي ما لقيش الفيديو")
                    }
                }

                // 3) آخر محاولة: تحميل الصفحة مباشرة بهيدرز المتصفح
                try {
                    val html = cleanHtml(httpGet(url, referer = null, page = true, fast = true))
                    val ids = extractAllDailymotionIds(html)
                    if (ids.isNotEmpty()) {
                        for (id in ids.take(4)) {
                            if (id == saved) continue
                            val h = fetchDailymotionHlsEx(id, url) ?: continue
                            if (h.valid) return@runCatching done(h, id)
                            if (loose == null) loose = h
                        }
                        errs.add("الصفحة فيها معرّفات ومفيش فيها بث شغّال")
                    } else {
                        val direct = extractDirectMediaFromHtml(html, url)
                        if (direct != null) {
                            resolvedCache[url] = CachedLink(direct, now)
                            return@runCatching direct
                        }
                        errs.add("الصفحة مفيهاش رابط بث")
                    }
                } catch (e: Exception) {
                    errs.add("الصفحة: " + (e.message ?: "خطأ"))
                }

                // لو مفيش بث مؤكد، نجرّب أحسن رابط لقيناه (مش بنحفظ معرّفه)
                val l = loose
                if (l != null) return@runCatching done(l, null)
                throw IllegalStateException(errs.joinToString(" | "))
            }

            val directDmId = extractDailymotionIdFromUrl(url) ?: savedDailymotionIds[url]
            if (directDmId != null) {
                val dmUrl = fetchDailymotionHls(directDmId, url)
                if (dmUrl != null) {
                    resolvedCache[url] = CachedLink(dmUrl, now)
                    return@runCatching dmUrl
                }
            }

            // 1) محاولة سريعة: تحميل الصفحة وقراءة الرابط منها
            var staticErr = ""
            val html = try {
                cleanHtml(httpGet(url, referer = null, page = true))
            } catch (e: Exception) {
                staticErr = e.message ?: "خطأ في تحميل الصفحة"
                ""
            }
            val dmId = extractDailymotionIdFromHtml(html)
            if (dmId != null) {
                savedDailymotionIds[url] = dmId
                val dmUrl = fetchDailymotionHls(dmId, url)
                    ?: throw IllegalStateException("تعذر استخراج رابط HLS من Dailymotion ($dmId)")
                resolvedCache[url] = CachedLink(dmUrl, now)
                return@runCatching dmUrl
            }
            val directStream = extractDirectMediaFromHtml(html, url)
            if (directStream != null) {
                resolvedCache[url] = CachedLink(directStream, now)
                return@runCatching directStream
            }

            // 2) لو الصفحة بتبني الرابط بالجافاسكريبت: نفتحها في متصفح داخلي ونقرأ منها (زي إضافة الـ Lua)
            if (ctx != null) {
                val found = webViewHtml(ctx, url) { h ->
                    val id = extractDailymotionIdFromHtml(h)
                    if (id != null) "DM:$id" else extractDirectMediaFromHtml(h, url)?.let { "URL:$it" }
                }
                if (found != null) {
                    if (found.startsWith("DM:")) {
                        val id = found.substring(3)
                        savedDailymotionIds[url] = id
                        val dmUrl = fetchDailymotionHls(id, url)
                            ?: throw IllegalStateException("تعذر استخراج رابط HLS من Dailymotion ($id)")
                        resolvedCache[url] = CachedLink(dmUrl, now)
                        return@runCatching dmUrl
                    }
                    val direct = found.substring(4)
                    resolvedCache[url] = CachedLink(direct, now)
                    return@runCatching direct
                }
            }
            throw IllegalStateException(
                "ما لقيتش رابط بث في صفحة المحطة" + (if (staticErr.isNotEmpty()) " ($staticErr)" else "")
            )
        }
    }

    // ---------- متصفح داخلي: بيفتح الصفحة ويقرا الـ HTML بعد ما الجافاسكريبت يشتغل ----------
    private suspend fun webViewHtml(ctx: Context, url: String, accept: (String) -> String?): String? =
        runCatching {
            withContext(Dispatchers.Main) {
                val view = WebView(ctx.applicationContext)
                try {
                    val st = view.settings
                    st.javaScriptEnabled = true
                    st.domStorageEnabled = true
                    st.loadsImagesAutomatically = false
                    st.blockNetworkImage = true
                    st.userAgentString = BROWSER_UA
                    view.loadUrl(url)
                    var result: String? = null
                    for (i in 0 until 22) {
                        delay(if (i == 0) 1500L else 1000L)
                        val h = evalOuterHtml(view)
                        if (h != null) {
                            val r = accept(cleanHtml(h))
                            if (r != null) {
                                result = r
                                break
                            }
                        }
                    }
                    result
                } finally {
                    runCatching {
                        view.stopLoading()
                        view.destroy()
                    }
                }
            }
        }.getOrNull()

    private suspend fun evalOuterHtml(view: WebView): String? = suspendCancellableCoroutine { cont ->
        try {
            view.evaluateJavascript("document.documentElement.outerHTML") { v ->
                val text = try {
                    JSONTokener(v).nextValue() as? String
                } catch (e: Exception) {
                    null
                }
                if (cont.isActive) cont.resume(text)
            }
        } catch (e: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    private fun extractDailymotionIdFromUrl(u: String): String? {
        val patterns = listOf(
            Regex("""dailymotion\.com/embed/video/(\w+)"""),
            Regex("""dailymotion\.com/video/(\w+)"""),
            Regex("""dai\.ly/(\w+)""")
        )
        for (p in patterns) {
            val m = p.find(u)?.groupValues?.getOrNull(1)
            if (!m.isNullOrBlank()) return m
        }
        return null
    }

    // كل معرّفات Dailymotion اللي في الصفحة (من غير تكرار)، عشان نجرّب كل واحد لحد ما نلاقي بث شغّال
    private fun extractAllDailymotionIds(html: String): List<String> {
        val patterns = listOf(
            Regex("""dailymotion\.com/embed/video/(\w+)"""),
            Regex("""dailymotion\.com/video/(\w+)"""),
            Regex("""dailymotion\.com/player/[^"'<>\s]*[?&;]video=(\w+)"""),
            Regex("""[?&;]video=(x\w+)"""),
            Regex("""["']video[Ii]d["']\s*[:=]\s*["'](x\w+)["']"""),
            Regex("""data-video[\w-]*=["'](x\w+)["']""")
        )
        val out = LinkedHashSet<String>()
        for (p in patterns) {
            for (m in p.findAll(html)) {
                val id = m.groupValues.getOrNull(1)
                if (!id.isNullOrBlank()) out.add(id)
            }
        }
        return out.toList()
    }

    private fun extractDailymotionIdFromHtml(html: String): String? {
        val patterns = listOf(
            Regex("""dailymotion\.com/embed/video/(\w+)"""),
            Regex("""dailymotion\.com/video/(\w+)"""),
            Regex("""dailymotion\.com/player/[^"'<>\s]*[?&;]video=(\w+)"""),
            Regex("""[?&;]video=(x\w+)"""),
            Regex("""["']video[Ii]d["']\s*[:=]\s*["'](x\w+)["']"""),
            Regex("""data-video[\w-]*=["'](x\w+)["']""")
        )
        for (p in patterns) {
            val m = p.find(html)?.groupValues?.getOrNull(1)
            if (!m.isNullOrBlank()) return m
        }
        return null
    }

    private fun extractDirectMediaFromHtml(html: String, pageUrl: String): String? {
        val urlRegex = Regex("""https?://[^\s"'<>\\]+""")
        for (match in urlRegex.findAll(html)) {
            val low = match.value.lowercase()
            if (low.contains(".m3u8") || low.contains(".mp3") || low.contains(".aac")) {
                return match.value
            }
        }
        if (pageUrl.contains("radiomasr.net", ignoreCase = true)) {
            for (match in urlRegex.findAll(html)) {
                val low = match.value.lowercase()
                if (low.contains("radio.co") || low.contains("radiojar")) return match.value
            }
        }
        if (pageUrl.contains("fastcast4u.com", ignoreCase = true)) {
            val assetWords = listOf(".js", ".css", ".png", ".jpg", ".jpeg", ".webp", ".svg", ".ico", ".woff")
            val siteWords = listOf("google", "facebook", "twitter", "gstatic", "cloudflare", "jsdelivr")
            val portHost = Regex("\\.fastcast4u\\.com:\\d+")
            val portPath = Regex(":\\d{4}/")
            for (match in urlRegex.findAll(html)) {
                val low = match.value.lowercase()
                if (assetWords.any { low.contains(it) } || siteWords.any { low.contains(it) }) continue
                if (low.contains("/player/")) continue
                if (low.contains("/proxy/") || low.contains("/stream") || low.contains("/listen") ||
                    low.contains("/live") || low.contains("/;") || portHost.containsMatchIn(low) ||
                    portPath.containsMatchIn(low) || low.contains("radio.co") || low.contains("radiojar") ||
                    low.contains("zeno.fm")
                ) {
                    return match.value
                }
            }
            val relRegex = Regex("[\"']([^\"'<>\\s]*/proxy/[^\"'<>\\s]*)[\"']")
            for (match in relRegex.findAll(html)) {
                val rel = match.groupValues[1]
                if (rel.startsWith("//")) return "https:$rel"
                if (rel.startsWith("http")) return rel
            }
        }
        return null
    }

    private fun fetchDailymotionHls(videoId: String, pageUrl: String): String? =
        fetchDailymotionHlsEx(videoId, pageUrl)?.url

    private fun fetchDailymotionHlsEx(videoId: String, pageUrl: String): Hls? {
        val base = "https://www.dailymotion.com/player/metadata/video/$videoId"
        val cleanPage = pageUrl.substringBefore("?")
        val encodedPage = URLEncoder.encode(cleanPage, "UTF-8")
        val attempts = mutableListOf<Pair<String, String?>>()

        if (pageUrl.contains("radiomasr.net", ignoreCase = true)) {
            attempts.add("$base?embedder=$encodedPage" to "https://www.radiomasr.net/")
            attempts.add("$base?embedder=${URLEncoder.encode("https://www.radiomasr.net/live-stream", "UTF-8")}&locale=ar" to "https://www.radiomasr.net/")
        }
        attempts.add("$base?embedder=$encodedPage" to "https://www.maspero.eg/")
        attempts.add("$base?embedder=${URLEncoder.encode("https://www.maspero.eg/", "UTF-8")}&locale=ar" to "https://www.maspero.eg/")
        attempts.add(base to null)
        attempts.add("$base?locale=ar&app=com.dailymotion.neon" to null)

        val autoRegex = Regex(""""auto"\s*:\s*\[\s*\{[^}]*"url"\s*:\s*"([^"]+)"""")
        val anyUrlRegex = Regex(""""url"\s*:\s*"([^"]+)"""")

        for ((metaUrl, ref) in attempts) {
            val raw = runCatching { httpGetRetry(metaUrl, ref) }.getOrNull() ?: continue
            val cleaned = cleanHtml(raw)
            val autoMatch = autoRegex.find(cleaned)?.groupValues?.getOrNull(1)
            if (!autoMatch.isNullOrBlank()) {
                // أول قايمة لقيناها هي اللي بنفحصها (باقي المحاولات بتدّي نفس البث)
                return refineHls(autoMatch, ref, videoId)
            }

            for (m in anyUrlRegex.findAll(cleaned)) {
                val u = m.groupValues[1]
                if (u.contains("m3u8", ignoreCase = true)) {
                    return refineHls(u, ref, videoId)
                }
            }
        }
        return null
    }

    // زي إضافة الـ Lua: لو الرابط قايمة رئيسية نختار منها قايمة الصوت (أو أقل جودة)، وبكده الراديو ما يحمّلش فيديو.
    // وبنفحص قايمة الوسائط: لازم يكون فيها مقطعين على الأقل ومتكونش منتهية، وإلا يبقى البث واقف أو المعرّف قديم.
    private fun refineHls(masterUrl: String, ref: String?, videoId: String): Hls {
        return try {
            val txt = getPlaylist(masterUrl, ref)
            var mediaUrl = masterUrl
            var mediaTxt = txt
            var kind = "قايمة وسائط مباشرة"
            if (txt.contains("#EXT-X-STREAM-INF")) {
                val pick = pickVariant(masterUrl, txt)
                if (pick == null) {
                    lastInfo = "معرّف $videoId: قايمة رئيسية من غير روابط"
                    return Hls(masterUrl, true)
                }
                mediaUrl = pick
                mediaTxt = getPlaylist(pick, ref)
                kind = "قايمة رئيسية ثم قايمة وسائط"
            }
            val segs = Regex("#EXTINF").findAll(mediaTxt).count()
            val ended = mediaTxt.contains("#EXT-X-ENDLIST")
            val first = mediaTxt.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?.takeLast(40) ?: "-"
            val tags = mediaTxt.lines().map { it.trim() }
                .filter { it.startsWith("#") && !it.startsWith("#EXTINF") }
                .take(8).joinToString(" ").take(220)
            lastInfo = "معرّف $videoId: $kind، مقاطع: $segs، منتهية: " + (if (ended) "أيوه" else "لأ") +
                "، تشفير: " + (if (mediaTxt.contains("#EXT-X-KEY")) "أيوه" else "لأ") +
                "، مقطع تهيئة: " + (if (mediaTxt.contains("#EXT-X-MAP")) "أيوه" else "لأ") +
                "، أول مقطع: $first، رؤوس القايمة: $tags"
            Hls(mediaUrl, segs >= 2 && !ended)
        } catch (e: Exception) {
            lastInfo = "معرّف $videoId: تعذّر فحص القايمة (" + (e.message ?: "خطأ") + ")"
            Hls(masterUrl, true)
        }
    }

    // سيرفر قوايم Dailymotion ممكن يرفض (403) لو بعتنا Referer غلط، فنجرّب من غير Referer أولًا زي الإضافة
    private fun getPlaylist(url: String, ref: String?): String {
        var last: Exception? = null
        for (r in listOf<String?>(null, "https://www.dailymotion.com/", ref)) {
            try {
                return httpGetRetry(url, r)
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("خطأ في الاتصال")
    }

    private fun absUrl(base: String, rel: String): String {
        return try {
            URL(URL(base), rel.trim()).toString()
        } catch (e: Exception) {
            rel.trim()
        }
    }

    private fun pickVariant(masterUrl: String, txt: String): String? {
        val lines = txt.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        // 1) قايمة صوت مستقلة
        var audio: String? = null
        for (line in lines) {
            if (line.contains("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO")) {
                val uri = Regex("URI=\"([^\"]+)\"").find(line)?.groupValues?.getOrNull(1)
                if (uri != null && (audio == null || line.contains("DEFAULT=YES"))) audio = uri
            }
        }
        if (audio != null) return absUrl(masterUrl, audio)
        // 2) أقل جودة من غير RESOLUTION (صوت فقط غالبًا)، وإلا أقل جودة
        var best: Pair<String, Long>? = null
        var bestNoRes: Pair<String, Long>? = null
        var pendingBw: Long? = null
        var pendingRes = false
        for (line in lines) {
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                pendingBw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 999_999_999L
                pendingRes = line.contains("RESOLUTION=")
            } else if (!line.startsWith("#") && pendingBw != null) {
                val cand = absUrl(masterUrl, line)
                val bw: Long = pendingBw
                if (!pendingRes && (bestNoRes == null || bw < bestNoRes.second)) bestNoRes = cand to bw
                if (best == null || bw < best.second) best = cand to bw
                pendingBw = null
            }
        }
        return (bestNoRes ?: best)?.first
    }

    // طلبات الصفحات بتبعت هيدرز المتصفح (زي الإضافة)، وطلبات بيانات Dailymotion بتبعت Referer وOrigin
    private fun httpGet(targetUrl: String, referer: String?, page: Boolean = false, fast: Boolean = false): String {
        val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = if (page && fast) 6_000 else if (page) 15_000 else 12_000
            readTimeout = if (page && fast) 8_000 else if (page) 25_000 else 20_000
            instanceFollowRedirects = true
            if (page) {
                setRequestProperty("User-Agent", BROWSER_UA)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                setRequestProperty("Accept-Language", "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7")
                setRequestProperty("Upgrade-Insecure-Requests", "1")
                setRequestProperty("Sec-Fetch-Dest", "document")
                setRequestProperty("Sec-Fetch-Mode", "navigate")
                setRequestProperty("Sec-Fetch-Site", "none")
                setRequestProperty("Sec-Fetch-User", "?1")
            } else {
                setRequestProperty("User-Agent", META_UA)
                setRequestProperty("Accept-Language", "ar,en;q=0.8")
                if (referer != null) {
                    setRequestProperty("Referer", referer)
                    val origin = Regex("^(https?://[^/]+)").find(referer)?.groupValues?.getOrNull(1) ?: referer.removeSuffix("/")
                    setRequestProperty("Origin", origin)
                }
            }
        }
        try {
            val code = conn.responseCode
            if (code >= 400) throw IllegalStateException("HTTP $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    // محاولتين لو حصل خطأ شبكة أو خطأ سيرفر (5xx)، وبدون إعادة لو الرد 4xx (زي الإضافة)
    private fun httpGetRetry(targetUrl: String, referer: String?): String {
        var last: Exception? = null
        for (a in 1..2) {
            try {
                return httpGet(targetUrl, referer)
            } catch (e: Exception) {
                last = e
                val code = Regex("HTTP (\\d+)").find(e.message ?: "")?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (code != null && code < 500) break
                if (a < 2) Thread.sleep(1200L)
            }
        }
        throw last ?: IllegalStateException("خطأ في الاتصال")
    }

    private fun cleanHtml(raw: String): String =
        raw.replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("&amp;", "&")
}
