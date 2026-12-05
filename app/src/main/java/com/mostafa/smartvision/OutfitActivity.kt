package com.mostafa.smartvision

// ================== مطابقة الملابس ==================
// صورتين ورا بعض: القطعة الأولى ثم التانية، وبعدهم يقول ينفعوا مع بعض ولا لأ وليه، في جملة أو اتنين.
class OutfitActivity : ShotBase() {
    private var step = 1
    private var piece1: Colour.Hit? = null
    private var piece2: Colour.Hit? = null
    private var lastText = ""

    override fun screenTitle() = "مطابقة الملابس"
    override fun startText() = "هصوّر قطعتين ورا بعض، وأقولك ينفعوا مع بعض ولا لأ وليه."
    override fun shotLabel() = "صوّر القطعة الأولى"
    override fun shotPrompt() = "هصوّر القطعة الأولى بعد خمس ثواني."
    override fun surfaceHeightDp() = 160

    override fun buildExtra() {
        addButton(content, "قول النتيجة تاني", 18f) { repeatLast() }
        addButton(content, "من الأول", 16f) { restart() }
    }

    private fun restart() {
        step = 1
        piece1 = null
        piece2 = null
        lastText = ""
        setShotLabel("صوّر القطعة الأولى")
        say("من الأول. صوّر القطعة الأولى.")
    }

    private fun repeatLast() {
        if (lastText.isEmpty()) {
            say("لسه ماصوّرتش القطعتين. اضغط " + shotBtn.text + ".")
            return
        }
        say(lastText)
    }

    override fun onPhoto(jpeg: ByteArray) {
        val myStep = step
        Http.thread(ownerTag) {
            val bmp = Colour.decode(jpeg, 800)
            val res = if (bmp == null) null else Colour.analyse(bmp)
            runOnUiThread {
                if (destroyed) return@runOnUiThread
                setBusy(false)
                if (res == null) {
                    say("ماقدرتش أقرا الصورة. جرّب تاني.")
                    return@runOnUiThread
                }
                if (res.tooDark) {
                    say("الإضاءة مش كفاية عشان أشوف لون القطعة. جرّب في نور أحسن وصوّرها تاني.")
                    return@runOnUiThread
                }
                val hit = res.top()
                if (myStep == 1) {
                    piece1 = hit
                    step = 2
                    setShotLabel("صوّر القطعة التانية")
                    val n = if (hit == null) "مش واضحة" else hit.name
                    say("القطعة الأولى " + n + ". حط القطعة التانية قدام الكاميرا واضغط صوّر القطعة التانية.")
                } else {
                    piece2 = hit
                    step = 1
                    setShotLabel("صوّر القطعة الأولى من الأول")
                    lastText = Colour.match(piece1, piece2)
                    say(lastText)
                }
            }
        }
    }
}
