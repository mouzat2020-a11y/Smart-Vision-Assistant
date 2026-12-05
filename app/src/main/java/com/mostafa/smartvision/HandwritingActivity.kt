package com.mostafa.smartvision

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream

// ================== الخط اليدوي ==================
// بيصوّر ورقة مكتوبة بإيد حد ويقراها بصوت عالي، عن طريق مسار الذكاء الاصطناعي الموجود في التطبيق أصلًا.
// الصورة بتتبعت مرة واحدة لكل قراية، ومش بتتحفظ على الجهاز، والشاشة نفسها ممنوع تتاخد منها لقطات.
class HandwritingActivity : ShotBase() {
    private var lastText = ""
    private var session = 0

    private fun prefs() = getSharedPreferences("hand_ok", Context.MODE_PRIVATE)

    override fun screenTitle() = "الخط اليدوي"
    override fun startText() = "صوّر ورقة مكتوبة بإيد حد وهقراها بصوت عالي."
    override fun shotLabel() = "صوّر الورقة واقراها"
    override fun shotPrompt() = "هصوّر الورقة بعد خمس ثواني. خليها مسطحة وفي نور كويس."
    override fun surfaceHeightDp() = 180
    override fun secureScreen() = true

    override fun buildExtra() {
        addButton(content, "قول القراية تاني", 18f) { repeatLast() }
    }

    override fun onScreenPause() {
        session++
    }

    override fun onScreenDestroy() {
        session++
    }

    private fun repeatLast() {
        if (lastText.isEmpty()) {
            say("لسه ماصوّرتش ورقة. اضغط " + shotBtn.text + ".")
            return
        }
        say(lastText)
    }

    override fun onPhoto(jpeg: ByteArray) {
        if (prefs().getBoolean("ok", false)) {
            read(jpeg)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("إرسال الصورة لجوجل")
            .setMessage("عشان أقرا الخط اليدوي، صورة الورقة هتتبعت لجوجل (Gemini) مرة واحدة لكل قراية. التطبيق مش بيحفظ الصورة. موافق؟")
            .setPositiveButton("موافق") { _, _ ->
                prefs().edit().putBoolean("ok", true).apply()
                read(jpeg)
            }
            .setNegativeButton("مش دلوقتي") { _, _ ->
                setBusy(false)
                say("تمام، مش هبعت الصورة.")
            }
            .show()
    }

    private fun read(jpeg: ByteArray) {
        if (!Store.hasKey("gemini")) {
            setBusy(false)
            Ui.message(this, "مفتاح Gemini", "قراءة الخط اليدوي تحتاج مفتاح Gemini. أضفه من الإعدادات أولًا.")
            return
        }
        if (!Net.isOnline()) {
            setBusy(false)
            say("مفيش إنترنت دلوقتي. قراءة الخط اليدوي محتاجة إنترنت.")
            return
        }
        session++
        val my = session
        say("بقرا الورقة. استنى شوية.")
        Http.thread(ownerTag) {
            val b64 = shrink(jpeg)
            if (b64 == null) {
                runOnUiThread {
                    if (destroyed) return@runOnUiThread
                    setBusy(false)
                    say("ماقدرتش أجهز الصورة. جرّب تاني.")
                }
                return@thread
            }
            val r = Ai.askGeminiModel("", listOf(Msg("user", PROMPT, listOf(b64))), { my != session || destroyed }, { })
            runOnUiThread {
                if (destroyed || my != session) return@runOnUiThread
                setBusy(false)
                val t = r.text
                if (t != null && t.isNotBlank()) {
                    lastText = t.trim()
                    say(lastText)
                } else {
                    say(r.error ?: "ماقدرتش أقرا الورقة. جرّب صورة أوضح وفي نور أحسن.")
                }
            }
        }
    }

    // نصغّر الصورة في الذاكرة ونحوّلها base64، من غير أي حفظ على الجهاز
    private fun shrink(jpeg: ByteArray): String? {
        try {
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / sample > 2000) sample *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            var bmp: Bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o2) ?: return null
            val longSide = maxOf(bmp.width, bmp.height)
            if (longSide > 1600) {
                val k = 1600.0 / longSide
                val w = Math.max(1, (bmp.width * k).toInt())
                val h = Math.max(1, (bmp.height * k).toInt())
                val small = Bitmap.createScaledBitmap(bmp, w, h, true)
                if (small !== bmp) bmp.recycle()
                bmp = small
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            bmp.recycle()
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (e: Throwable) {
            return null
        }
    }

    companion object {
        private const val PROMPT = "اقرأ الكتابة اليدوية اللي في الصورة، واكتبها زي ما هي بالعربي، " +
            "من غير أي تعليق أو وصف أو مقدمة. سطر بسطر. لو كلمة مش واضحة اكتب مكانها [مش واضح]."
    }
}
