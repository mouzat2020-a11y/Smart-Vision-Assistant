package com.mostafa.smartvision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color

// ================== تحليل الألوان على الجهاز نفسه ==================
// من غير إنترنت ومن غير أي خدمة خارجية: بناخد الصورة ونقصّرها، وبعدين نحسب الغالب فيها.
object Colour {

    class Hit(val name: String, val share: Double, val hue: Double, val neutral: Boolean)

    class Result(val hits: List<Hit>, val light: Double, val tooDark: Boolean, val tooBright: Boolean) {
        fun top(): Hit? = hits.firstOrNull()
    }

    // أسماء الألوان المصرية اللي بنستخدمها
    private const val RED = "أحمر"
    private const val ORANGE = "برتقالي"
    private const val YELLOW = "أصفر"
    private const val GREEN = "أخضر"
    private const val TURQ = "تركوازي"
    private const val BLUE = "أزرق"
    private const val PURPLE = "بنفسجي"
    private const val PINK = "بمبي"
    private const val BROWN = "بني"
    private const val WHITE = "أبيض"
    private const val GRAY = "رمادي"
    private const val BLACK = "أسود"

    fun decode(jpeg: ByteArray, maxSide: Int): Bitmap? {
        try {
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
            var sample = 1
            val long = maxOf(o.outWidth, o.outHeight)
            while (long / sample > maxSide) sample *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o2)
        } catch (e: Throwable) {
            return null
        }
    }

    private fun hueName(h: Double, s: Double, v: Double): String {
        // البني مش درجة لون لوحده، هو برتقالي أو أحمر غامق وقليل النور
        if (v < 0.5 && s > 0.15 && h >= 8 && h < 55) return BROWN
        return when {
            h < 15 || h >= 345 -> RED
            h < 40 -> ORANGE
            h < 68 -> YELLOW
            h < 165 -> GREEN
            h < 200 -> TURQ
            h < 255 -> BLUE
            h < 290 -> PURPLE
            else -> PINK
        }
    }

    fun analyse(bmp: Bitmap): Result {
        val w = 64
        val hRatio = bmp.height.toDouble() / bmp.width.toDouble()
        val h = maxOf(1, Math.round(w * hRatio).toInt())
        val small = Bitmap.createScaledBitmap(bmp, w, h, false)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== bmp) small.recycle()

        val hsv = FloatArray(3)
        val counts = HashMap<String, Double>()
        val hueSum = HashMap<String, Double>()
        var sumV = 0.0
        var sumS = 0.0
        var n = 0
        for (p in px) {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            Color.RGBToHSV(r, g, b, hsv)
            val hue = hsv[0].toDouble()
            val s = hsv[1].toDouble()
            val v = hsv[2].toDouble()
            sumV += v
            sumS += s
            n++
            val name: String = when {
                v < 0.13 -> BLACK
                s < 0.18 -> if (v > 0.78) WHITE else GRAY
                else -> hueName(hue, s, v)
            }
            counts[name] = (counts[name] ?: 0.0) + 1.0
            hueSum[name] = (hueSum[name] ?: 0.0) + hue
        }
        if (n == 0) return Result(emptyList(), 0.0, true, false)

        val meanV = sumV / n
        val meanS = sumS / n
        val total = n.toDouble()
        val list = ArrayList<Hit>()
        for ((name, c) in counts) {
            val share = c / total
            val neutral = name == WHITE || name == GRAY || name == BLACK
            val hue = if (neutral) -1.0 else (hueSum[name] ?: 0.0) / c
            list.add(Hit(name, share, hue, neutral))
        }
        list.sortWith(Comparator { a, b -> b.share.compareTo(a.share) })
        val kept = ArrayList<Hit>()
        for (x in list) {
            if (kept.size >= 3) break
            if (x.share < 0.14) continue
            kept.add(x)
        }
        if (kept.isEmpty()) kept.add(list[0])
        val tooDark = meanV < 0.12
        val tooBright = meanV > 0.93 && meanS < 0.08
        return Result(kept, meanV, tooDark, tooBright)
    }

    // جملة قصيرة تشرح اللون الغالب والباقي
    fun describe(res: Result): String {
        if (res.tooDark) return "الإضاءة مش كفاية عشان أحكم على اللون. جرّب في نور أحسن."
        if (res.tooBright) return "الصورة فاتحة أوي والنور قوي عليها. جرّب تبعد عن النور المباشر أو تلف الموبايل شوية."
        val top = res.top() ?: return "ماقدرتش أحدد اللون. جرّب تاني."
        val sb = StringBuilder("ده لونه " + top.name + ".")
        val others = ArrayList<String>()
        for (i in 1 until res.hits.size) {
            if (res.hits[i].share >= 0.2) others.add(res.hits[i].name)
        }
        if (others.isNotEmpty()) {
            sb.append(" وفيه كمان ")
            sb.append(others.joinToString(" و"))
            sb.append(".")
        }
        return sb.toString()
    }

    // مقارنة لونين للملابس: بنقول ينفعوا مع بعض ولا لأ، وفي جملة واحدة
    fun match(a: Hit?, b: Hit?): String {
        if (a == null || b == null) return "ماقدرتش أحدد لون القطعتين. جرّب تصورهم تاني في نور كويس."
        val one = "القطعة الأولى " + a.name + "، والتانية " + b.name + "."
        if (a.neutral && b.neutral) return one + " الاتنين ألوان هادية وبيجيبوا مع بعض."
        if (a.neutral || b.neutral) return one + " اللون الهادي بيمشي مع أي لون تاني، فينفعوا مع بعض."
        if (a.name == b.name) return one + " نفس اللون تقريبًا، وده ينفع مع بعض."
        if (a.hue < 0 || b.hue < 0) return one + " مش قادر أحكم عليهم أكيد، بس جرّبهم وشوف."
        var d = Math.abs(a.hue - b.hue)
        if (d > 180) d = 360 - d
        if (d <= 35) return one + " ألوان قريبة من بعض وبتنفع مع بعض."
        if (d >= 150) return one + " ألوان متقابلة، والتباين بينهم حلو وينفعوا مع بعض."
        return one + " الألوان دي قريبة بس مش متناسقة، ممكن تبان غلط مع بعض."
    }
}
