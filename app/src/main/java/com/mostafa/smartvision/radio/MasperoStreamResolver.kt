package com.mostafa.smartvision.radio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

    suspend fun resolvePlayableUrl(url: String): Result<String> = withContext(Dispatchers.IO) {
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

            val html = cleanHtml(httpGet(url, referer = null))
            val dmId = extractDailymotionIdFromHtml(html)
            if (dmId != null) {
                savedDailymotionIds[url] = dmId
                val dmUrl = fetchDailymotionHls(dmId, url)
                    ?: throw IllegalStateException("تعذر استخراج رابط HLS من Dailymotion ($dmId)")
                resolvedCache[url] = CachedLink(dmUrl, now)
                return@runCatching dmUrl
            }

            val directStream = extractDirectMediaFromHtml(html, url)
                ?: throw IllegalStateException("لم يتم العثور على رابط بث مباشر داخل الصفحة")
            resolvedCache[url] = CachedLink(directStream, now)
            directStream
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
            val candidate = match.value
            val low = candidate.lowercase()
            if (low.contains(".m3u8") || low.contains(".mp3") || low.contains(".aac")) {
                return candidate
            }
        }
        if (pageUrl.contains("fastcast4u.com", ignoreCase = true)) {
            for (match in urlRegex.findAll(html)) {
                val candidate = match.value
                val low = candidate.lowercase()
                val isAsset = low.endsWith(".js") || low.endsWith(".css") || low.endsWith(".png") ||
                    low.endsWith(".jpg") || low.endsWith(".svg") || low.contains("google") ||
                    low.contains("cloudflare") || low.contains("/player/")
                if (!isAsset && (low.contains("/proxy/") || low.contains("/stream") || low.contains("/listen") || low.contains("/live"))) {
                    return candidate
                }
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
