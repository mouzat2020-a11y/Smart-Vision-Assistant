package com.mostafa.smartvision

// ================== الألوان ==================
// بيصوّر أي حاجة ويقول لونها بالمصري. التحليل كله على الجهاز، من غير إنترنت ومن غير أي مفتاح.
class ColorsActivity : ShotBase() {
    private var lastText = ""

    override fun screenTitle() = "الألوان"
    override fun startText() = "صوّر أي حاجة وهقولك لونها. خلّي الحاجة قريبة ومالية الصورة، في نور كويس."
    override fun shotLabel() = "صوّر وقول اللون"
    override fun shotPrompt() = "هصوّر بعد خمس ثواني. ثبّت الموبايل على الحاجة."

    override fun buildExtra() {
        addButton(content, "قول اللون تاني", 18f) { repeatLast() }
    }

    private fun repeatLast() {
        if (lastText.isEmpty()) {
            say("لسه ماصوّرتش حاجة. اضغط صوّر الأول.")
            return
        }
        say(lastText)
    }

    override fun onPhoto(jpeg: ByteArray) {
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
                lastText = Colour.describe(res)
                say(lastText)
            }
        }
    }
}
