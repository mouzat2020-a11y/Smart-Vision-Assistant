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

    private data class CachedLink(val resolvedUrl: String, val timestampMs: Long)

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
                cleanHtml(httpGet(url, referer = null))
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

    private fun fetchDailymotionHls(videoId: String, pageUrl: String): String? {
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
            val raw = runCatching { httpGet(metaUrl, ref) }.getOrNull() ?: continue
            val cleaned = cleanHtml(raw)
            val autoMatch = autoRegex.find(cleaned)?.groupValues?.getOrNull(1)
            if (!autoMatch.isNullOrBlank()) return autoMatch

            for (m in anyUrlRegex.findAll(cleaned)) {
                val u = m.groupValues[1]
                if (u.contains("m3u8", ignoreCase = true)) return u
            }
        }
        return null
    }

    private fun httpGet(targetUrl: String, referer: String?): String {
        val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Accept-Language", "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7")
            if (referer != null) {
                setRequestProperty("Referer", referer)
                setRequestProperty("Origin", referer.removeSuffix("/"))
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

    private fun cleanHtml(raw: String): String =
        raw.replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("&amp;", "&")
}
