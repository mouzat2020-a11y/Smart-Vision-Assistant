package com.mostafa.smartvision.radio

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** فحص سريع: هل المحطة بترد ولا لأ؟ (من غير ما نشغّلها فعليًا) */
object RadioScanner {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"

    /** true = المحطة بترد (الرابط الأساسي أو البديل)، false = مش بترد */
    suspend fun isAlive(station: RadioStation, ctx: Context? = null): Boolean {
        if (check(station.streamUrl, ctx)) return true
        val fb = station.fallbackUrl
        return !fb.isNullOrBlank() && fb != station.streamUrl && check(fb, ctx)
    }

    private suspend fun check(url: String, ctx: Context?): Boolean {
        if (MasperoStreamResolver.isPageUrl(url) || MasperoStreamResolver.isExperimentalYoutube(url)) {
            if (MasperoStreamResolver.resolvePlayableUrl(url, ctx).isSuccess) return true
            // مشغّلات fastcast بتحتاج متصفح داخلي وقت التشغيل الفعلي، فهنا بنكتفي بإن الصفحة بترد
            return url.contains("fastcast4u.com", ignoreCase = true) && withContext(Dispatchers.IO) { probe(url) }
        }
        return withContext(Dispatchers.IO) { probe(url) }
    }

    private fun probe(url: String): Boolean {
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 7_000
                c.readTimeout = 7_000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", UA)
                val code = c.responseCode
                if (code !in 200..399) return false
                try {
                    c.inputStream.use { it.read() }
                } catch (e: Exception) {
                    // السيرفر ردّ، فنعتبرها شغّالة حتى لو القراءة اتأخرت
                }
                return true
            } finally {
                try { c.disconnect() } catch (e: Exception) { }
            }
        } catch (e: Exception) {
            // بعض إذاعات Shoutcast بترد بسطر "ICY 200 OK" وجافا بترفضه، وده معناه إن المحطة شغّالة
            val m = e.message.orEmpty()
            return m.contains("ICY", ignoreCase = true) || m.contains("status line", ignoreCase = true)
        }
    }
}
