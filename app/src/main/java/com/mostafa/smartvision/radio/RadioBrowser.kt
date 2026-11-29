package com.mostafa.smartvision.radio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** دليل محطات Radio Browser: الأقسام العربية والدول وقائمة مصر، زي إضافة الـ Lua بالظبط. */
object RadioBrowser {

    class ArSection(val key: String, val title: String, val queries: List<String>)

    val countries: List<Pair<String, String>> = listOf(
        "EG" to "مصر", "SA" to "السعودية", "AE" to "الإمارات", "KW" to "الكويت",
        "QA" to "قطر", "BH" to "البحرين", "OM" to "عُمان", "IQ" to "العراق",
        "SY" to "سوريا", "LB" to "لبنان", "JO" to "الأردن", "PS" to "فلسطين",
        "YE" to "اليمن", "LY" to "ليبيا", "TN" to "تونس", "DZ" to "الجزائر",
        "MA" to "المغرب", "SD" to "السودان", "MR" to "موريتانيا", "SO" to "الصومال",
        "DJ" to "جيبوتي", "KM" to "جزر القمر"
    )

    const val EGYPT_KEY = "eg_directory"
    const val EGYPT_QUERY =
        "/json/stations/bycountrycodeexact/EG?hidebroken=true&order=votes&reverse=true&limit=2000"

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun q(extra: String, limit: Int = 400, order: String = "votes"): String =
        "/json/stations/search?hidebroken=true&order=$order&reverse=true&limit=$limit&$extra"

    val sections: List<ArSection> = listOf(
        ArSection(
            "popular", "الإذاعات الشائعة",
            listOf(q("language=arabic", 400, "clickcount"), q("language=arabic", 400, "votes"))
        ),
        ArSection(
            "quran", "إذاعات القرآن الكريم",
            listOf(
                q("language=arabic&tag=quran"),
                q("language=arabic&name=" + enc("قرآن")),
                q("language=arabic&name=" + enc("القرآن الكريم")),
                q("language=arabic&name=quran"),
                q("language=arabic&name=" + enc("تلاوات"))
            )
        ),
        ArSection(
            "music", "الموسيقى والأغاني",
            listOf(
                q("language=arabic&tag=music"),
                q("language=arabic&tag=pop"),
                q("language=arabic&tag=arabic%20music"),
                q("language=arabic&name=" + enc("أغاني")),
                q("language=arabic&name=" + enc("اغاني")),
                q("language=arabic&name=" + enc("طرب"))
            )
        ),
        ArSection(
            "drama", "الدراما والمسلسلات",
            listOf(
                q("language=arabic&tag=drama"),
                q("language=arabic&name=" + enc("دراما")),
                q("language=arabic&name=" + enc("مسلسلات")),
                q("language=arabic&name=drama")
            )
        ),
        ArSection(
            "news", "الأخبار",
            listOf(
                q("language=arabic&tag=news"),
                q("language=arabic&name=" + enc("أخبار")),
                q("language=arabic&name=" + enc("اخبار")),
                q("language=arabic&name=news")
            )
        ),
        ArSection(
            "sports", "الرياضة",
            listOf(
                q("language=arabic&tag=sports"),
                q("language=arabic&name=" + enc("رياضة")),
                q("language=arabic&name=sport")
            )
        )
    )

    fun countryQueries(cc: String): List<String> = listOf(q("countrycode=$cc", 1000))

    private val mirrors = RadioCatalog.radioBrowserMirrors

    private val staleHosts = listOf("phantomsw.com", "phvps.ddns.net", "198.244.148.50")

    // كلمات استبعاد المحتوى المسيحي، منقولة من الإضافة الأصلية (بعد التطبيع)
    private val blockWords = listOf(
        "مسيح", "كنيسه", "كنايس", "كنائس", "قبطي", "اقباط", "ارثوذكس", "كاثوليك",
        "انجيل", "الكتاب المقدس", "العهد الجديد", "العهد القديم", "يسوع",
        "ترانيم", "ترنيمه", "نور سات", "نورسات", "سات 7", "سات7", "سات-7",
        "الله محبه", "صوت الرب", "الانبا", "القمص", "البابا شنوده", "باباشنوده",
        "الفاتيكان", "راديو ماريا", "زكريا بطرس", "اغابي", "اسقف",
        "مارمرقس", "مار مرقس", "مار جرجس", "مارجرجس", "مارمينا", "مار مينا", "العذراء",
        "christ", "jesus", "church", "gospel", "bible", "coptic", "catholic",
        "orthodox", "evangel", "hymn", "sat-7", "sat7", "sat 7", "noursat", "nour sat",
        "nour-sat", "agape", "agapy", "aghapy", "vatican", "radio maria", "adventist",
        "trans world radio", "bishop", "diocese", "sermon", "zakaria botros", "pastor"
    )

    /** تطبيع عربي: يوحّد الهمزات والياء والتاء المربوطة ويشيل التشكيل. */
    fun norm(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s.lowercase()) {
            val c = when (ch) {
                'أ', 'إ', 'آ' -> 'ا'
                'ى' -> 'ي'
                'ة' -> 'ه'
                else -> ch
            }
            if (c in '\u064B'..'\u0652' || c == 'ـ') continue
            sb.append(c)
        }
        return sb.toString()
    }

    private fun isBlocked(name: String, tags: String, homepage: String): Boolean {
        val s = norm("$name $tags $homepage")
        return blockWords.any { s.contains(it) }
    }

    private fun isStale(url: String): Boolean {
        val u = url.lowercase()
        return staleHosts.any { u.contains(it) }
    }

    private suspend fun httpGetJson(path: String): String? = withContext(Dispatchers.IO) {
        for (base in mirrors) {
            val body = runCatching {
                val conn = (URL(base + path).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    setRequestProperty("User-Agent", "SmartVisionRadio/1.0")
                }
                try {
                    if (conn.responseCode == 200) conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() } else null
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (!body.isNullOrBlank() && body.length > 2) return@withContext body
        }
        null
    }

    /** ينفّذ كل الاستعلامات ويدمج النتائج. بيرجع null لو كل الاستعلامات فشلت (مفيش نت). */
    suspend fun fetchSection(queries: List<String>): List<RadioStation>? {
        val seen = HashSet<String>()
        val out = ArrayList<RadioStation>()
        var okCount = 0
        for (query in queries) {
            val body = httpGetJson(query) ?: continue
            okCount++
            runCatching {
                val arr = JSONArray(body)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val name = o.optString("name").trim()
                    var u = o.optString("url_resolved")
                    val orig = o.optString("url")
                    if (u.isBlank()) u = orig
                    if (u.isBlank() || name.isEmpty()) continue
                    if (!(u.startsWith("http://") || u.startsWith("https://"))) continue
                    if (seen.contains(u) || isStale(u)) continue
                    val tags = o.optString("tags")
                    val home = o.optString("homepage")
                    if (isBlocked(name, tags, home)) continue
                    seen.add(u)
                    out.add(
                        RadioStation(
                            id = "rb_" + u.hashCode(),
                            name = name,
                            streamUrl = u,
                            fallbackUrl = orig.takeIf { it.isNotBlank() && it != u },
                            isMaspero = false,
                            bitrateKbps = o.optInt("bitrate", 0),
                            countryCode = o.optString("countrycode"),
                            tags = tags,
                            homepage = home
                        )
                    )
                }
            }
        }
        return if (okCount == 0) null else out
    }

    // ---------- تخزين محلي ----------
    private fun cacheFile(ctx: Context, key: String) = File(ctx.filesDir, "rb_" + key.replace(Regex("[^A-Za-z0-9_]"), "_") + ".json")

    fun loadCache(ctx: Context, key: String): List<RadioStation>? {
        val f = cacheFile(ctx, key)
        if (!f.exists()) return null
        return runCatching {
            val arr = JSONArray(f.readText(Charsets.UTF_8))
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                RadioStation(
                    id = o.optString("id"),
                    name = o.getString("name"),
                    streamUrl = o.getString("u"),
                    fallbackUrl = o.optString("a").takeIf { it.isNotBlank() },
                    bitrateKbps = o.optInt("b", 0),
                    countryCode = o.optString("c"),
                    tags = o.optString("t"),
                    homepage = o.optString("h")
                )
            }
        }.getOrNull()
    }

    fun deleteCache(ctx: Context, key: String) {
        runCatching { cacheFile(ctx, key).delete() }
    }

    fun saveCache(ctx: Context, key: String, list: List<RadioStation>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { st ->
                arr.put(
                    JSONObject().apply {
                        put("id", st.id)
                        put("name", st.name)
                        put("u", st.streamUrl)
                        put("a", st.fallbackUrl ?: "")
                        put("b", st.bitrateKbps)
                        put("c", st.countryCode)
                        put("t", st.tags)
                        put("h", st.homepage)
                    }
                )
            }
            cacheFile(ctx, key).writeText(arr.toString(), Charsets.UTF_8)
        }
    }
}
