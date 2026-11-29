package com.mostafa.smartvision

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper

// نغمة راديو قصيرة بتشتغل لما تنتقل لتبويب الراديو: خشخشة خفيفة، ثم صوت ضبط محطة صاعد، ثم نغمتين هادئتين.
// بتتولد بالكود بدون أي ملف صوت، وبتتبع نفس خيار "نغمة فتح التطبيق" في الإعدادات.
// بتتقفل لوحدها لما تخلص (من غير ما نستنى بـ Thread.sleep)، وبتتوقف فورًا لما محطة تبدأ.
object RadioJingle {

    private var track: AudioTrack? = null

    fun play() {
        if (!Store.chimeOn()) return
        Thread { render() }.start()
    }

    /** إيقاف النغمة فورًا (بيتنادى لما محطة تبدأ تشتغل) */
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

    // نغمة بصوت ناعم (أصل وتوافقياته) مع بداية سريعة وخفوت تدريجي
    private fun addNote(mix: DoubleArray, rate: Int, freq: Double, start: Double, dur: Double, vol: Double) {
        val s0 = (start * rate).toInt()
        val len = (dur * rate).toInt()
        val weights = doubleArrayOf(1.0, 0.4, 0.2, 0.1)
        for (i in 0 until len) {
            val idx = s0 + i
            if (idx >= mix.size) break
            val t = i.toDouble() / rate
            val att = if (t < 0.01) t / 0.01 else 1.0
            val rel = if (t > dur - 0.05) (dur - t) / 0.05 else 1.0
            val env = att * rel * Math.exp(-t * (1.4 / dur))
            var w = 0.0
            for (h in weights.indices) {
                w += weights[h] * Math.sin(2.0 * Math.PI * freq * (h + 1) * t)
            }
            mix[idx] += w * env * vol
        }
    }

    // خشخشة راديو (ضوضاء بتخفت)
    private fun addStatic(mix: DoubleArray, rate: Int, start: Double, dur: Double, vol: Double) {
        val rnd = java.util.Random(7L)
        val s0 = (start * rate).toInt()
        val len = (dur * rate).toInt()
        for (i in 0 until len) {
            val idx = s0 + i
            if (idx >= mix.size) break
            val env = 1.0 - i.toDouble() / len
            mix[idx] += (rnd.nextDouble() * 2.0 - 1.0) * env * vol
        }
    }

    // صوت ضبط المحطة: تردد بيطلع تدريجيًا
    private fun addSweep(mix: DoubleArray, rate: Int, f0: Double, f1: Double, start: Double, dur: Double, vol: Double) {
        val s0 = (start * rate).toInt()
        val len = (dur * rate).toInt()
        var phase = 0.0
        for (i in 0 until len) {
            val idx = s0 + i
            if (idx >= mix.size) break
            val t = i.toDouble() / len
            val f = f0 + (f1 - f0) * t
            phase += 2.0 * Math.PI * f / rate
            val env = Math.sin(Math.PI * t)
            mix[idx] += Math.sin(phase) * env * vol
        }
    }

    private fun render() {
        try {
            val rate = 22050
            val total = (rate * 2.5).toInt()
            val mix = DoubleArray(total)
            addStatic(mix, rate, 0.00, 0.30, 0.10)
            addSweep(mix, rate, 500.0, 1500.0, 0.22, 0.48, 0.12)
            addStatic(mix, rate, 0.62, 0.16, 0.06)
            addNote(mix, rate, 659.25, 0.80, 0.45, 0.20)
            addNote(mix, rate, 880.00, 1.15, 1.20, 0.20)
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
            // بدل Thread.sleep: لما النغمة تخلص بيتنادى المستمع ويقفل المشغّل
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
