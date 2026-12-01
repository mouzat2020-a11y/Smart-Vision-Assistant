package com.mostafa.smartvision.radio

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * مصدر بيانات مخصوص لسيرفرات Dailymotion (cdndirector.dailymotion.com وغيره).
 * في بعض الشبكات الاتصال العادي بالسيرفرات دي بيفضل معلّق من غير خطأ، وإضافة الـ Lua كانت بتحلها
 * بمحاولة اتصال تانية من غير اسم السيرفر في المصافحة (no-SNI). هنا نفس الفكرة:
 * نجرّب الاتصال العادي بمهلة قصيرة، ولو فشل نجرّب no-SNI، ونفتكر الطريقة اللي نجحت لكل سيرفر.
 * ملحوظة أمان: في وضع no-SNI بنتحقق من شهادة السيرفر لكن مش من اسمه، وده مقصور على سيرفرات
 * Dailymotion وبث صوت عام ومفيش فيه أي بيانات خاصة.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class DmDataSource(private val headerProfile: () -> Int) : BaseDataSource(true) {

    companion object {
        private const val UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"
        @Volatile var lastInfo: String = "المصدر لسه ما اتفتحش"
        private val noSniHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val tlsFactory: SSLSocketFactory by lazy {
            val cx = SSLContext.getInstance("TLSv1.2")
            cx.init(null, null, null)
            cx.socketFactory
        }

        fun isDailymotionHost(host: String?): Boolean {
            val h = (host ?: "").lowercase()
            return h.endsWith("dailymotion.com") || h.endsWith("dmcdn.net")
        }
    }

    private class Resp(
        val code: Int,
        val headers: Map<String, List<String>>,
        val input: InputStream?,
        val close: () -> Unit
    )

    private var spec: DataSpec? = null
    private var stream: InputStream? = null
    private var closer: (() -> Unit)? = null
    private var opened = false
    private var bytesRemaining = C.LENGTH_UNSET.toLong()
    private var currentUri: Uri? = null
    private var responseHeaders: Map<String, List<String>> = emptyMap()

    override fun getUri(): Uri? = currentUri

    override fun getResponseHeaders(): Map<String, List<String>> = responseHeaders

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        transferInitializing(dataSpec)
        var uri = dataSpec.uri
        var redirects = 0
        while (true) {
            val resp = try {
                fetch(uri, dataSpec)
            } catch (e: IOException) {
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
            val code = resp.code
            if (code in intArrayOf(301, 302, 303, 307, 308)) {
                val loc = headerValue(resp.headers, "Location")
                try { resp.close() } catch (e: Exception) { }
                if (loc.isNullOrBlank() || ++redirects > 6) {
                    throw HttpDataSource.HttpDataSourceException.createForIOException(
                        IOException("تحويلات كتير أو رابط التحويل ناقص"), dataSpec,
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN
                    )
                }
                uri = resolveLocation(uri, loc)
                continue
            }
            if (code >= 400 || resp.input == null) {
                try { resp.close() } catch (e: Exception) { }
                throw HttpDataSource.InvalidResponseCodeException(
                    code, null, null, resp.headers, dataSpec, ByteArray(0)
                )
            }
            val input = resp.input
            var skip = 0L
            if (code == 200 && dataSpec.position > 0L) {
                skip = dataSpec.position
                try {
                    skipFully(input, skip)
                } catch (e: IOException) {
                    try { resp.close() } catch (x: Exception) { }
                    throw HttpDataSource.HttpDataSourceException.createForIOException(
                        e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN
                    )
                }
            }
            val cl = headerValue(resp.headers, "Content-Length")?.trim()?.toLongOrNull() ?: -1L
            bytesRemaining = when {
                dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
                cl >= 0L -> maxOf(0L, cl - skip)
                else -> C.LENGTH_UNSET.toLong()
            }
            stream = input
            closer = resp.close
            currentUri = uri
            responseHeaders = resp.headers
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val input = stream ?: return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), bytesRemaining).toInt()
        val n = try {
            input.read(buffer, offset, toRead)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e, spec!!, HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }
        if (n == -1) return C.RESULT_END_OF_INPUT
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= n
        bytesTransferred(n)
        return n
    }

    override fun close() {
        try { closer?.invoke() } catch (e: Exception) { }
        stream = null
        closer = null
        currentUri = null
        responseHeaders = emptyMap()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    // ---------- الاتصال: عادي أولًا (أو no-SNI أولًا لو السيرفر ده اتعلّم إنه محتاجه) ----------

    private fun fetch(uri: Uri, ds: DataSpec): Resp {
        val host = uri.host ?: throw IOException("رابط من غير اسم سيرفر")
        val order = if (noSniHosts.contains(host)) listOf(true, false) else listOf(false, true)
        var err: IOException? = null
        val t0 = System.currentTimeMillis()
        for (noSni in order) {
            val name = if (noSni) "no-SNI" else "العادي"
            try {
                val r = if (noSni) viaNoSni(uri, ds) else viaDefault(uri, ds)
                if (noSni) noSniHosts.add(host) else noSniHosts.remove(host)
                lastInfo = "$name مع $host رد ${r.code} في ${System.currentTimeMillis() - t0} مللي"
                return r
            } catch (e: IOException) {
                err = e
                lastInfo = "فشل $name مع $host: ${e.javaClass.simpleName} بعد ${System.currentTimeMillis() - t0} مللي"
            }
        }
        throw err ?: IOException("فشل الاتصال")
    }

    private fun extraHeaders(): Map<String, String> {
        return when (headerProfile() % 3) {
            1 -> mapOf("Referer" to "https://www.dailymotion.com/", "Origin" to "https://www.dailymotion.com")
            2 -> mapOf("Referer" to "https://www.maspero.eg/", "Origin" to "https://www.maspero.eg")
            else -> emptyMap()
        }
    }

    private fun rangeValue(ds: DataSpec): String? {
        if (ds.position == 0L && ds.length == C.LENGTH_UNSET.toLong()) return null
        val end = if (ds.length == C.LENGTH_UNSET.toLong()) "" else (ds.position + ds.length - 1).toString()
        return "bytes=" + ds.position + "-" + end
    }

    private fun viaDefault(uri: Uri, ds: DataSpec): Resp {
        val c = URL(uri.toString()).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 6000
            c.readTimeout = 9000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "*/*")
            for ((k, v) in extraHeaders()) c.setRequestProperty(k, v)
            rangeValue(ds)?.let { c.setRequestProperty("Range", it) }
            val code = c.responseCode
            val hdrs = HashMap<String, List<String>>()
            for ((k, v) in c.headerFields) {
                if (k != null) hdrs[k] = v
            }
            val input: InputStream? = if (code >= 400) c.errorStream else c.inputStream
            return Resp(code, hdrs, input) {
                try { c.disconnect() } catch (e: Exception) { }
            }
        } catch (e: IOException) {
            try { c.disconnect() } catch (x: Exception) { }
            throw e
        }
    }

    private fun viaNoSni(uri: Uri, ds: DataSpec): Resp {
        if (uri.scheme != "https") throw IOException("no-SNI بيشتغل مع https بس")
        val host = uri.host ?: throw IOException("رابط من غير اسم سيرفر")
        val port = if (uri.port > 0) uri.port else 443
        var path = uri.encodedPath ?: "/"
        if (path.isEmpty()) path = "/"
        val q = uri.encodedQuery
        if (!q.isNullOrEmpty()) path = "$path?$q"
        val addrs = InetAddress.getAllByName(host)
        val addr = addrs.firstOrNull { it is Inet4Address } ?: addrs[0]
        val ip = addr.hostAddress ?: throw IOException("مفيش عنوان للسيرفر")
        val raw = Socket()
        var ssl: SSLSocket? = null
        try {
            raw.connect(InetSocketAddress(addr, port), 6000)
            raw.soTimeout = 12000
            // اسم السيرفر هنا هو عنوان الـ IP، فالمصافحة بتتم من غير SNI
            ssl = tlsFactory.createSocket(raw, ip, port, true) as SSLSocket
            ssl.startHandshake()
            val req = StringBuilder()
            req.append("GET ").append(path).append(" HTTP/1.0\r\n")
            req.append("Host: ").append(host).append(if (port == 443) "" else ":$port").append("\r\n")
            req.append("User-Agent: ").append(UA).append("\r\n")
            req.append("Accept: */*\r\n")
            for ((k, v) in extraHeaders()) req.append(k).append(": ").append(v).append("\r\n")
            rangeValue(ds)?.let { req.append("Range: ").append(it).append("\r\n") }
            req.append("Connection: close\r\n\r\n")
            val out = ssl.outputStream
            out.write(req.toString().toByteArray(Charsets.UTF_8))
            out.flush()
            val input = BufferedInputStream(ssl.inputStream, 16384)
            val head = StringBuilder()
            var tail = ""
            var count = 0
            while (count < 16384) {
                val b = input.read()
                if (b < 0) break
                count++
                val ch = b.toChar()
                head.append(ch)
                tail = (tail + ch).takeLast(4)
                if (tail == "\r\n\r\n") break
            }
            val lines = head.toString().split("\r\n")
            val code = lines.firstOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            if (code == 0) throw IOException("رد غير مفهوم من السيرفر")
            val hdrs = HashMap<String, MutableList<String>>()
            for (i in 1 until lines.size) {
                val line = lines[i]
                val idx = line.indexOf(':')
                if (idx > 0) {
                    hdrs.getOrPut(line.substring(0, idx).trim()) { ArrayList() }.add(line.substring(idx + 1).trim())
                }
            }
            val sslRef = ssl
            return Resp(code, hdrs, input) {
                try { sslRef.close() } catch (e: Exception) { }
                try { raw.close() } catch (e: Exception) { }
            }
        } catch (e: IOException) {
            try { ssl?.close() } catch (x: Exception) { }
            try { raw.close() } catch (x: Exception) { }
            throw e
        }
    }

    private fun headerValue(h: Map<String, List<String>>, name: String): String? {
        for ((k, v) in h) {
            if (k.equals(name, ignoreCase = true) && v.isNotEmpty()) return v[0]
        }
        return null
    }

    private fun resolveLocation(base: Uri, loc: String): Uri {
        val l = loc.trim()
        if (l.startsWith("http://") || l.startsWith("https://")) return Uri.parse(l)
        val origin = base.scheme + "://" + base.encodedAuthority
        if (l.startsWith("/")) return Uri.parse(origin + l)
        val p = base.encodedPath ?: "/"
        val dir = p.substring(0, p.lastIndexOf('/') + 1)
        return Uri.parse(origin + dir + l)
    }

    private fun skipFully(input: InputStream, n: Long) {
        var left = n
        val buf = ByteArray(8192)
        while (left > 0) {
            val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (r < 0) throw IOException("الملف أقصر من المتوقع")
            left -= r
        }
    }
}

/** بيحوّل سيرفرات Dailymotion لـ DmDataSource، وأي سيرفر تاني للمصدر العادي */
@androidx.annotation.OptIn(UnstableApi::class)
class RoutingDataSource(private val normal: DataSource, private val dm: DataSource) : DataSource {
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        normal.addTransferListener(transferListener)
        dm.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val ds = if (DmDataSource.isDailymotionHost(dataSpec.uri.host)) dm else normal
        active = ds
        return ds.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val a = active ?: return C.RESULT_END_OF_INPUT
        return a.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
        }
    }
}
