package com.mostafa.smartvision.radio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

object M3uParser {

    suspend fun fetchText(m3uUrl: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(m3uUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            }
            try {
                if (conn.responseCode >= 400) null
                else conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    suspend fun fetchAndParse(m3uUrl: String, defaultCountryCode: String = ""): List<TvChannel> =
        withContext(Dispatchers.IO) {
            val conn = (URL(m3uUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"
                )
            }
            try {
                if (conn.responseCode >= 400) return@withContext emptyList()
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                parse(body, defaultCountryCode)
            } finally {
                conn.disconnect()
            }
        }

    fun parse(m3uContent: String, defaultCountryCode: String = ""): List<TvChannel> {
        val results = mutableListOf<TvChannel>()
        var pendingName: String? = null
        var pendingGroup = ""
        var pendingCountry = defaultCountryCode

        m3uContent.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach

            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                val tvgId = Regex("""tvg-id="([^"]*)"""").find(line)?.groupValues?.getOrNull(1).orEmpty()
                val extractedCc = Regex("""\.([a-zA-Z]{2})@""").find(tvgId)?.groupValues?.getOrNull(1)
                    ?: Regex("""\.([a-zA-Z]{2})$""").find(tvgId)?.groupValues?.getOrNull(1)
                    ?: defaultCountryCode
                val title = line.substringAfterLast(",", "").trim()
                pendingName = title
                pendingGroup = Regex("""group-title="([^"]*)"""").find(line)?.groupValues?.getOrNull(1).orEmpty()
                pendingCountry = extractedCc.uppercase()
            } else if (!line.startsWith("#") && pendingName != null) {
                val streamUrl = line
                val name = pendingName!!
                if (name.isNotEmpty() && (streamUrl.startsWith("http://") || streamUrl.startsWith("https://"))) {
                    val cats = pendingGroup
                        .split(";", ",", "/")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    results.add(
                        TvChannel(
                            id = "m3u_${results.size}_${streamUrl.hashCode()}",
                            name = name,
                            streamUrl = streamUrl,
                            fallbackUrl = streamUrl,
                            categories = cats,
                            countryCode = pendingCountry,
                            isAudioOnly = true
                        )
                    )
                }
                pendingName = null
                pendingGroup = ""
                pendingCountry = defaultCountryCode
            }
        }
        return dedupeChannels(results)
    }

    fun mergeAndDedupe(
        fixedChannels: List<TvChannel>,
        dynamicChannels: List<TvChannel>
    ): List<TvChannel> = dedupeChannels(fixedChannels + dynamicChannels)

    fun dedupeChannels(channels: List<TvChannel>): List<TvChannel> {
        val seenUrls = HashSet<String>()
        val seenNames = HashSet<String>()
        val output = ArrayList<TvChannel>(channels.size)
        for (ch in channels) {
            val normKey = normalizeKey(ch.name)
            if (!seenUrls.contains(ch.streamUrl) && (normKey.isEmpty() || !seenNames.contains(normKey))) {
                seenUrls.add(ch.streamUrl)
                if (normKey.isNotEmpty()) seenNames.add(normKey)
                output.add(ch)
            }
        }
        return output
    }

    private fun normalizeKey(name: String): String {
        return name
            .replace(Regex("""\s*\([^)]*\)"""), "")
            .replace(Regex("""\s*\[[^\]]*\]"""), "")
            .lowercase()
            .replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
            .replace('ى', 'ي')
            .replace('ة', 'ه')
            .replace(Regex("""[\s\p{Punct}]+"""), "")
            .trim()
    }
}
