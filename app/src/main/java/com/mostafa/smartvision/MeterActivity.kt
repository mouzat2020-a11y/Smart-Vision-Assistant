package com.mostafa.smartvision

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

// ================== قارئ العدادات ==================
// بيصوّر عداد الكهرباء أو المياه أو الغاز، ويقرا الأرقام على الجهاز نفسه (من غير إنترنت).
// الأرقام السودة بتتقري لوحدها، والأرقام الحمرا (الكسور) بتتقري لوحدها كمان،
// ولو مش قادر يقرا بوضوح بيقول كده ومش بيخترع رقم.
class MeterActivity : ShotBase() {
    private var recognizer: TextRecognizer? = null
    private var lastText = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        } catch (e: Throwable) {
            recognizer = null
        }
        super.onCreate(savedInstanceState)
    }

    override fun screenTitle() = "قارئ العدادات"
    override fun startText() = "صوّر أرقام العداد. هقرا الأرقام السودة لوحدها، والأرقام الحمرا لوحدها."
    override fun shotLabel() = "صوّر العداد واقراه"
    override fun shotPrompt() = "هصوّر العداد بعد خمس ثواني. قرّب الكاميرا من الأرقام وخليهم في النص."
    override fun surfaceHeightDp() = 180

    override fun buildExtra() {
        addButton(content, "قول القراية تاني", 18f) { repeatLast() }
    }

    override fun onScreenDestroy() {
        try { recognizer?.close() } catch (e: Throwable) { }
        recognizer = null
    }

    private fun repeatLast() {
        if (lastText.isEmpty()) {
            say("لسه ماصوّرتش عداد. اضغط " + shotBtn.text + ".")
            return
        }
        say(lastText)
    }

    override fun onPhoto(jpeg: ByteArray) {
        Http.thread(ownerTag) {
            val bmp = Colour.decode(jpeg, 1600)
            runOnUiThread {
                if (destroyed) return@runOnUiThread
                val rec = recognizer
                if (bmp == null || rec == null) {
                    setBusy(false)
                    say("قارئ الأرقام مش متاح على الجهاز ده، أو الصورة مش واضحة. جرّب تاني.")
                    return@runOnUiThread
                }
                rec.process(InputImage.fromBitmap(bmp, 0))
                    .addOnSuccessListener { t ->
                        if (destroyed) return@addOnSuccessListener
                        setBusy(false)
                        lastText = readMeter(bmp, t)
                        say(lastText)
                    }
                    .addOnFailureListener {
                        if (destroyed) return@addOnFailureListener
                        setBusy(false)
                        say("ماقدرتش أقرا أرقام العداد. قرّب الكاميرا وخلي النور على الأرقام وجرّب تاني.")
                    }
            }
        }
    }

    private fun readMeter(bmp: Bitmap, t: Text): String {
        val whole = StringBuilder()
        val red = StringBuilder()
        for (block in t.textBlocks) {
            for (line in block.lines) {
                val digits = digitsOf(line.text)
                if (digits.isEmpty()) continue
                val box = line.boundingBox
                val isRed = box != null && redBox(bmp, box)
                if (isRed) red.append(digits) else whole.append(digits)
            }
        }
        if (whole.isEmpty() && red.isEmpty()) {
            return "ماقدرتش أقرا أرقام العداد. قرّب الكاميرا من الأرقام، وخلي النور عليهم، وجرّب تاني."
        }
        if (whole.isEmpty()) {
            return "الأرقام الحمرا: " + groups(red.toString()) + ". وماقدرتش أقرا الأرقام السودة."
        }
        if (red.isEmpty()) {
            return "العداد: " + groups(whole.toString()) + ". وماقدرتش أقرا الأرقام الحمرا."
        }
        return "العداد: " + groups(whole.toString()) + ". والأرقام الحمرا: " + groups(red.toString()) + "."
    }

    // الأرقام بس، ويتحوّل العربي لإنجليزي عشان يتقرا صح
    private fun digitsOf(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            if (c in '0'..'9') {
                sb.append(c)
            } else if (c in '\u0660'..'\u0669') {
                sb.append(('0' + (c - '\u0660')))
            } else if (c in '\u06F0'..'\u06F9') {
                sb.append(('0' + (c - '\u06F0')))
            }
        }
        return sb.toString()
    }

    // كل ثلاثة أرقام مع بعض بوقفة قصيرة
    private fun groups(d: String): String {
        val sb = StringBuilder()
        for (i in d.indices) {
            if (i > 0) sb.append(if (i % 3 == 0) "، " else " ")
            sb.append(d[i])
        }
        return sb.toString()
    }

    // بنشوف لون الأرقام في السطر: أحمر ولا أسود
    private fun redBox(bmp: Bitmap, box: Rect): Boolean {
        val stepX = maxOf(1, box.width() / 24)
        val stepY = maxOf(1, box.height() / 8)
        var r = 0.0
        var g = 0.0
        var b = 0.0
        var n = 0
        var y = box.top
        while (y < box.bottom) {
            var x = box.left
            while (x < box.right) {
                val px = x.coerceIn(0, bmp.width - 1)
                val py = y.coerceIn(0, bmp.height - 1)
                val p = bmp.getPixel(px, py)
                r += (p shr 16) and 0xFF
                g += (p shr 8) and 0xFF
                b += p and 0xFF
                n++
                x += stepX
            }
            y += stepY
        }
        if (n == 0) return false
        r /= n
        g /= n
        b /= n
        return r > 90 && r > g * 1.5 && r > b * 1.5
    }
}
