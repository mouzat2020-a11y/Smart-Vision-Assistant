package com.mostafa.smartvision

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.PI
import kotlin.math.sin

// الصوت للمحادثة الحية: الميكروفون (16 كيلوهرتز) والسماعة (24 كيلوهرتز) ونغمات التنبيه.
// الميكروفون بمصدر "اتصال صوتي" عشان يشتغل إلغاء الصدى في الهاتف، ووضع الصوت وقت المحادثة "مكالمة".
class LiveAudio(private val ctx: Context) {

    companion object {
        const val TONE_READY = 0
        const val TONE_STOP = 1
        const val TONE_ERROR = 2
        const val TONE_NONE = -1
        private const val IN_RATE = 16000
        private const val OUT_RATE = 24000
        private const val CHUNK_BYTES = 1280 // 40 ملي ثانية
    }

    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val lock = Object()
    private val queue = LinkedBlockingQueue<ByteArray>()

    @Volatile private var running = false
    @Volatile var micMuted = false
    @Volatile var halfDuplex = false
    @Volatile private var track: AudioTrack? = null
    @Volatile private var expectedEnd = 0L

    private var micThread: Thread? = null
    private var playThread: Thread? = null
    private var echo: AcousticEchoCanceler? = null
    private var noise: NoiseSuppressor? = null
    private var prevMode = AudioManager.MODE_NORMAL
    private var routed = false
    private var focusReq: AudioFocusRequest? = null

    private val attrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    // ---------- المسار والتركيز ----------

    fun headsetConnected(): Boolean {
        return try {
            val devs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            devs.any { isHeadsetType(it.type) }
        } catch (e: Exception) {
            false
        }
    }

    private fun isHeadsetType(t: Int): Boolean {
        return t == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            t == AudioDeviceInfo.TYPE_USB_HEADSET ||
            t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET)
    }

    @Suppress("DEPRECATION")
    private fun routeOn() {
        prevMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        routed = true
        if (Build.VERSION.SDK_INT >= 31) {
            val devs = am.availableCommunicationDevices
            val pick = devs.firstOrNull { isHeadsetType(it.type) }
                ?: devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (pick != null) am.setCommunicationDevice(pick)
        } else {
            am.isSpeakerphoneOn = !headsetConnected()
        }
    }

    @Suppress("DEPRECATION")
    private fun routeOff() {
        if (!routed) return
        routed = false
        try {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice() else am.isSpeakerphoneOn = false
        } catch (e: Exception) {
        }
        try {
            am.mode = prevMode
        } catch (e: Exception) {
        }
    }

    private fun focusOn(onLost: () -> Unit): Boolean {
        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onLost()
        }
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(listener)
            .build()
        focusReq = req
        return am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun focusOff() {
        val r = focusReq ?: return
        focusReq = null
        try {
            am.abandonAudioFocusRequest(r)
        } catch (e: Exception) {
        }
    }

    // ---------- التشغيل ----------

    // يرجع null لو نجح، أو رسالة الخطأ. onMic بيستلم قطع الصوت من الميكروفون (16 بت، 16 كيلوهرتز).
    fun start(onMic: (ByteArray) -> Unit, onFocusLost: () -> Unit, onError: (String) -> Unit): String? {
        if (running) return null
        routeOn()
        if (!focusOn(onFocusLost)) {
            routeOff()
            focusOff()
            return "تطبيق تاني ماسك الصوت دلوقتي (مكالمة مثلًا). جرّب بعد ما تخلص."
        }
        val minOut = AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t: AudioTrack
        try {
            t = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(OUT_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minOut * 2, OUT_RATE / 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            routeOff()
            focusOff()
            return "تعذّر تجهيز السماعة."
        }
        val minIn = AudioRecord.getMinBufferSize(IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec: AudioRecord
        try {
            rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                IN_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minIn * 2, 4096)
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                t.release()
                routeOff()
                focusOff()
                return "تعذّر تشغيل الميكروفون. اتأكد إن إذن الميكروفون مسموح."
            }
        } catch (e: Exception) {
            t.release()
            routeOff()
            focusOff()
            return "تعذّر تشغيل الميكروفون. اتأكد إن إذن الميكروفون مسموح."
        }
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                echo = AcousticEchoCanceler.create(rec.audioSessionId)
                echo?.enabled = true
            }
        } catch (e: Exception) {
        }
        try {
            if (NoiseSuppressor.isAvailable()) {
                noise = NoiseSuppressor.create(rec.audioSessionId)
                noise?.enabled = true
            }
        } catch (e: Exception) {
        }
        track = t
        queue.clear()
        expectedEnd = 0L
        running = true
        try {
            t.play()
            rec.startRecording()
        } catch (e: Exception) {
            running = false
            try { rec.release() } catch (x: Exception) { }
            try { t.release() } catch (x: Exception) { }
            track = null
            routeOff()
            focusOff()
            return "تعذّر بدء الصوت."
        }
        micThread = Thread {
            val buf = ByteArray(CHUNK_BYTES)
            try {
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) {
                        if (!micMuted && !(halfDuplex && isSpeaking())) onMic(buf.copyOf(n))
                    } else if (n < 0) {
                        if (running) onError("الميكروفون وقف فجأة.")
                        break
                    }
                }
            } catch (e: Exception) {
                if (running) onError("الميكروفون وقف فجأة.")
            } finally {
                try { rec.stop() } catch (e: Exception) { }
                try { rec.release() } catch (e: Exception) { }
            }
        }
        micThread?.start()
        playThread = Thread {
            try {
                while (running) {
                    val c = queue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                    val tr = track ?: break
                    tr.write(c, 0, c.size)
                }
            } catch (e: Exception) {
            }
        }
        playThread?.start()
        return null
    }

    fun enqueue(pcm: ByteArray) {
        if (!running || pcm.isEmpty()) return
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            expectedEnd = maxOf(now, expectedEnd) + pcm.size / 48
        }
        queue.put(pcm)
    }

    // يوقف الكلام الحالي فورًا (مقاطعة)
    fun clearPlayback() {
        queue.clear()
        synchronized(lock) { expectedEnd = 0L }
        try {
            val t = track
            t?.pause()
            t?.flush()
            t?.play()
        } catch (e: Exception) {
        }
    }

    fun isSpeaking(): Boolean {
        return SystemClock.elapsedRealtime() < expectedEnd + 250
    }

    // يقفل كل حاجة. لو في نغمة تنبيه بتتشغل أولًا ثم يرجع وضع الصوت لأصله
    fun shutdown(toneKind: Int) {
        val wasRunning = running
        running = false
        queue.clear()
        if (toneKind != TONE_NONE) tone(toneKind)
        val t = track
        track = null
        Thread {
            try { Thread.sleep(if (toneKind != TONE_NONE) 450 else 50) } catch (e: Exception) { }
            try { micThread?.join(500) } catch (e: Exception) { }
            try { playThread?.join(500) } catch (e: Exception) { }
            try { t?.stop() } catch (e: Exception) { }
            try { t?.release() } catch (e: Exception) { }
            try { echo?.release() } catch (e: Exception) { }
            try { noise?.release() } catch (e: Exception) { }
            echo = null
            noise = null
            if (wasRunning || routed) {
                routeOff()
                focusOff()
            }
        }.start()
    }

    // ---------- نغمات قصيرة (بدل الكلام فوق صوت الذكاء الاصطناعي) ----------

    fun tone(kind: Int) {
        val seq: List<Pair<Int, Int>> = when (kind) {
            TONE_READY -> listOf(Pair(660, 90), Pair(880, 130))
            TONE_STOP -> listOf(Pair(880, 90), Pair(560, 150))
            else -> listOf(Pair(320, 140), Pair(0, 60), Pair(320, 200))
        }
        try {
            var total = 0
            for (s in seq) total += OUT_RATE * s.second / 1000
            val buf = ShortArray(total)
            var pos = 0
            for (s in seq) {
                val n = OUT_RATE * s.second / 1000
                val fade = OUT_RATE * 8 / 1000
                for (i in 0 until n) {
                    if (s.first == 0) {
                        buf[pos + i] = 0
                    } else {
                        var a = 0.35
                        if (i < fade) a *= i.toDouble() / fade
                        if (i > n - fade) a *= (n - i).toDouble() / fade
                        buf[pos + i] = (sin(2.0 * PI * s.first * i / OUT_RATE) * a * 32767.0).toInt().toShort()
                    }
                }
                pos += n
            }
            val t = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(OUT_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(buf.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            t.write(buf, 0, buf.size)
            t.play()
            val ms = total * 1000L / OUT_RATE + 300
            Handler(Looper.getMainLooper()).postDelayed({
                try { t.release() } catch (e: Exception) { }
            }, ms)
        } catch (e: Exception) {
        }
    }
}
