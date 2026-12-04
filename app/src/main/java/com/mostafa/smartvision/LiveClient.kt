package com.mostafa.smartvision

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// اتصال WebSocket بواجهة Gemini Live. كل اتصال له كائن مستقل. كل الاستدعاءات بترجع من خيط الشبكة،
// والشاشة هي اللي بتنقلها للخيط الرئيسي. مفتاح الاتصال لا يُسجَّل ولا يظهر في أي رسالة.
class LiveClient(private val apiKey: String, private val cfg: Config, private val cb: Callback) {

    class Config(
        val model: String,
        val voice: String,
        val lang: String,
        val withLang: Boolean,
        val systemText: String,
        val resumeHandle: String,
        val greeting: String
    )

    interface Callback {
        fun onReady()
        fun onAudio(pcm: ByteArray)
        fun onInterrupted()
        fun onTurnComplete()
        fun onInputText(t: String)
        fun onOutputText(t: String)
        fun onResumeHandle(h: String)
        fun onGoAway()
        fun onClosed(code: Int, reason: String)
        fun onFailure(httpCode: Int, msg: String)
    }

    companion object {
        private const val HOST =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private val http: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build()
        }
    }

    @Volatile private var ws: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var closed = false

    val isReady: Boolean get() = ready

    fun connect() {
        val req = Request.Builder().url(HOST + "?key=" + apiKey).build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupJson())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handle(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handle(bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                try { webSocket.close(1000, null) } catch (e: Exception) { }
                ready = false
                if (!closed) cb.onClosed(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                ready = false
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                ready = false
                if (closed) return
                cb.onFailure(response?.code ?: 0, t.javaClass.simpleName)
            }
        })
    }

    private fun setupJson(): String {
        val speech = JSONObject()
            .put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", cfg.voice)))
        if (cfg.withLang) speech.put("languageCode", cfg.lang)
        val gen = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("speechConfig", speech)
        val resume = JSONObject()
        if (cfg.resumeHandle.isNotEmpty()) resume.put("handle", cfg.resumeHandle)
        val setup = JSONObject()
            .put("model", "models/" + cfg.model)
            .put("generationConfig", gen)
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", cfg.systemText)))
            )
            .put("sessionResumption", resume)
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
        return JSONObject().put("setup", setup).toString()
    }

    private fun handle(raw: String) {
        if (closed) return
        val o: JSONObject
        try {
            o = JSONObject(raw)
        } catch (e: Exception) {
            return
        }
        if (o.has("setupComplete")) {
            ready = true
            cb.onReady()
            if (cfg.greeting.isNotEmpty()) {
                try {
                    ws?.send(JSONObject().put("realtimeInput", JSONObject().put("text", cfg.greeting)).toString())
                } catch (e: Exception) {
                }
            }
        }
        val sc = o.optJSONObject("serverContent")
        if (sc != null) {
            val mt = sc.optJSONObject("modelTurn")
            val parts = mt?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val inl = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    val mime = inl.optString("mimeType", "")
                    val data = inl.optString("data", "")
                    if (data.isNotEmpty() && mime.startsWith("audio/")) {
                        try {
                            cb.onAudio(Base64.decode(data, Base64.DEFAULT))
                        } catch (e: Exception) {
                        }
                    }
                }
            }
            if (sc.optBoolean("interrupted", false)) cb.onInterrupted()
            val inT = sc.optJSONObject("inputTranscription")?.optString("text", "") ?: ""
            if (inT.isNotEmpty()) cb.onInputText(inT)
            val outT = sc.optJSONObject("outputTranscription")?.optString("text", "") ?: ""
            if (outT.isNotEmpty()) cb.onOutputText(outT)
            if (sc.optBoolean("turnComplete", false)) cb.onTurnComplete()
        }
        val sr = o.optJSONObject("sessionResumptionUpdate")
        if (sr != null && sr.optBoolean("resumable", false)) {
            val h = sr.optString("newHandle", "")
            if (h.isNotEmpty()) cb.onResumeHandle(h)
        }
        if (o.has("goAway")) cb.onGoAway()
    }

    fun sendAudio(pcm: ByteArray) {
        if (!ready || closed) return
        val b64 = Base64.encodeToString(pcm, Base64.NO_WRAP)
        ws?.send("{\"realtimeInput\":{\"audio\":{\"data\":\"" + b64 + "\",\"mimeType\":\"audio/pcm;rate=16000\"}}}")
    }

    // صورة JPEG واحدة (الواجهة بتقبل الصور كفيديو، بحد أقصى صورة في الثانية)
    fun sendImage(b64: String) {
        if (!ready || closed) return
        ws?.send("{\"realtimeInput\":{\"video\":{\"data\":\"" + b64 + "\",\"mimeType\":\"image/jpeg\"}}}")
    }

    fun sendText(text: String) {
        if (!ready || closed) return
        try {
            ws?.send(JSONObject().put("realtimeInput", JSONObject().put("text", text)).toString())
        } catch (e: Exception) {
        }
    }

    fun close() {
        closed = true
        ready = false
        try { ws?.close(1000, "bye") } catch (e: Exception) { }
        ws = null
    }
}
