package com.mostafa.smartvision

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper

// نغمات دخول قصيرة لتبويبي الرؤية والصوت (نغمة الراديو ونغمة الأخبار ليهم ملفاتهم).
// الرؤية: نقرة غالق كاميرا ثم ثلاث نغمات صاعدة بصوت جرس.
// الصوت: ثلاث نغمات هابطة دافئة بصوت ناعم.
// بتتولد بالكود بدون أي ملف صوت، وبتتبع نفس خيار "نغمة عند فتح التطبيق" في الإعدادات.
// بتتقفل لوحدها لما تخلص، وبتتوقف فورًا لو نغمة تانية بدأت.
object TabJingle {

    private var track: AudioTrack? = null

    fun playVision() {
        if (!Store.chimeOn()) return
        Thread { render(true) }.start()
    }

    fun playAudio() {
        if (!Store.chimeOn()) return
        Thread { render(false) }.start()
    }

    @Synchronized
    fun stop() {
        val t = track ?: return
        track = null
        try {
            t.stop()
        } catch (e: Exception) {
        }
        try {
            t.release()
        } catch (e: Exception) {
        }
    }

    @Synchronized
    private fun finished(t: AudioTrack) {
        if (track === t) track = null
        try {
            t.release()
        } catch (e: Exception) {
        }
    }

    // نغمة بصوت جرس (توافقيات غير منتظمة) مع بداية سريعة وخفوت
    private fun addBell(mix: DoubleArray, rate: Int, freq: Double, start: Double, dur: Double, vol: Double) {
        val s0 = (start * rate).toInt()
        val len = (dur * rate).toInt()
        val ratios = doubleArrayOf(1.0, 2.76, 5.4)
        val weights = doubleArrayOf(1.0, 0.35, 0.12)
        for (i in 0 until len) {
            val idx = s0 + i
            if (idx >= mix.size) break
            val t = i.toDouble() / rate
            val att = if (t < 0.004) t / 0.004 else 1.0
            val rel = if (t > dur - 0.05) (dur - t) / 0.05 else 1.0
            val env = att * rel * Math.exp(-t * (4.0 / dur))
            var w = 0.0
            for (h in ratios.indices) {
                w += weights[h] * Math.sin(2.0 * Math.PI * freq * ratios[h] * t)
            }
            mix[idx] += w * env * vol
        }
    }

    // نغمة دافئة ناعمة (أصل وتوافقي ثاني) بخفوت أبطأ
    private fun addSoft(mix: DoubleArray, rate: Int, freq: Double, start: Double, dur: Double, vol: Double) {
        val s0 = (start * rate).toInt()
        val len = (dur * rate).toInt()
        for (i in 0 until len) {
            val idx = s0 + i
            if (idx >= mix.size) break
            val t = i.toDouble() / rate
            val att = if (t < 0.02) t / 0.02 else 1.0
            val rel = if (t > dur - 0.08) (dur - t) / 0.08 else 1.0
            val env = att * rel * Math.exp(-t * (2.2 / dur))
            val w = Math.sin(2.0 * Math.PI * freq * t) + 0.3 * Math.sin(4.0 * Math.PI * freq * t)
            mix[idx] += w * env * vol
        }
    }

    // نقرة قصيرة (غالق كاميرا)
    private fun addClick(mix: DoubleArray, rate: Int, start: Double, dur: Double, vol: Double) {
        val rnd = java.util.Random(11L)
        val s0 = (start * rate).toInt()
        val len = (dur * rate).toInt()
        for (i in 0 until len) {
            val idx = s0 + i
            if (idx >= mix.size) break
            val env = Math.exp(-i.toDouble() / len * 6.0)
            mix[idx] += (rnd.nextDouble() * 2.0 - 1.0) * env * vol
        }
    }

    private fun render(vision: Boolean) {
        try {
            val rate = 22050
            val total = (rate * 1.5).toInt()
            val mix = DoubleArray(total)
            if (vision) {
                addClick(mix, rate, 0.00, 0.05, 0.25)
                addBell(mix, rate, 880.00, 0.10, 0.30, 0.20)
                addBell(mix, rate, 1108.73, 0.24, 0.30, 0.20)
                addBell(mix, rate, 1318.51, 0.38, 0.90, 0.20)
            } else {
                addSoft(mix, rate, 587.33, 0.00, 0.40, 0.24)
                addSoft(mix, rate, 440.00, 0.20, 0.40, 0.24)
                addSoft(mix, rate, 293.66, 0.40, 1.00, 0.26)
            }
            val pcm = ShortArray(total)
            for (i in 0 until total) {
                var v = mix[i]
                if (v > 1.0) v = 1.0
                if (v < -1.0) v = -1.0
                pcm[i] = (v * 30000.0).toInt().toShort()
            }
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val fmt = AudioFormat.Builder()
                .setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val tr = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            synchronized(this) {
                val old = track
                track = tr
                if (old != null) {
                    try {
                        old.stop()
                        old.release()
                    } catch (e: Exception) {
                    }
                }
            }
            tr.write(pcm, 0, pcm.size)
            tr.setNotificationMarkerPosition(pcm.size - 1)
            tr.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(t: AudioTrack?) {
                    if (t != null) finished(t)
                }

                override fun onPeriodicNotification(t: AudioTrack?) {
                }
            }, Handler(Looper.getMainLooper()))
            tr.play()
        } catch (e: Exception) {
            // النغمة اختيارية: أي فشل فيها لا يؤثر على التطبيق
        }
    }
}
