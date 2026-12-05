package com.mostafa.smartvision

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// حسابات الاتجاهات والقبلة (بدون إنترنت)
object QiblaMath {
    private const val KAABA_LAT = 21.4225
    private const val KAABA_LON = 39.8262

    // اتجاه القبلة بالدرجات من الشمال الحقيقي، في اتجاه عقارب الساعة (0 إلى 360)
    fun bearing(lat: Double, lon: Double): Double {
        val p1 = Math.toRadians(lat)
        val p2 = Math.toRadians(KAABA_LAT)
        val dl = Math.toRadians(KAABA_LON - lon)
        val y = Math.sin(dl) * Math.cos(p2)
        val x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl)
        return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0
    }

    // الفرق الموقّع بين اتجاهين: موجب يعني الهدف على يمينك، سالب على شمالك (من -180 إلى 180)
    fun diff(target: Double, heading: Double): Double {
        var d = (target - heading) % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }

    private val names = arrayOf(
        "الشمال", "الشمال الشرقي", "الشرق", "الجنوب الشرقي",
        "الجنوب", "الجنوب الغربي", "الغرب", "الشمال الغربي"
    )

    fun name(deg: Double): String {
        val i = (((deg + 22.5) % 360.0) / 45.0).toInt() % 8
        return names[i]
    }
}

// ================== شاشة الاتجاهات والقبلة ==================
// بوصلة بالصوت: بتقول الاتجاه الحالي بالاسم والدرجات، وبتقول القبلة على يمينك أو شمالك بكام درجة.
// الموقع بيتاخد مرة واحدة بس عشان نحسب القبلة، وبعد كده بتشتغل من غير إنترنت.
class CompassActivity : Activity(), SensorEventListener {
    private val ui = Handler(Looper.getMainLooper())
    private var destroyed = false
    private var running = false

    private lateinit var status: TextView
    private lateinit var lockBtn: Button

    private var sm: SensorManager? = null
    private var rotSensor: Sensor? = null
    private var magSensor: Sensor? = null
    private val rot = FloatArray(9)
    private val rot2 = FloatArray(9)
    private val ori = FloatArray(3)

    // متوسط متحرّك للاتجاه (جيب وجيب التمام عشان الانتقال من 359 إلى 0 يمشي صح)
    private var sinAvg = 0.0
    private var cosAvg = 0.0
    private var samples = 0
    private var lastFlat = true
    private var magAcc = SensorManager.SENSOR_STATUS_ACCURACY_HIGH

    // الموقع والقبلة
    // 0 بنستنى، 1 جاهز، 2 فشل
    private var locState = 0
    private var locFailMsg = ""
    private var declination = 0.0
    private var qibla = -1.0
    private var lm: LocationManager? = null
    private var singleListener: LocationListener? = null
    private val reqLoc = 53

    private var startedAt = 0L
    private var introDone = false
    private var qiblaLateSpoken = false
    private var lastEightAt = 0L

    // وضع تثبيت القبلة
    private var locking = false
    private var facing = false
    private var lastGuideAt = 0L
    private var lastFacingBeepAt = 0L

    // نغمة واحدة نعيد استخدامها بدل ما نعمل ToneGenerator جديد كل مرة
    private var tone: ToneGenerator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Speaker.init(this)
        sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        rotSensor = sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        magSensor = sm?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()
        val scroll = ScrollView(this)
        scroll.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.layoutDirection = View.LAYOUT_DIRECTION_RTL
        content.setPadding(pad, pad, pad, pad)
        scroll.addView(content)

        val title = TextView(this)
        title.text = "الاتجاهات والقبلة"
        title.textSize = 22f
        title.gravity = android.view.Gravity.CENTER
        title.setPadding(pad, pad, pad, pad)
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true)
        content.addView(title, LinearLayout.LayoutParams(-1, -2))

        status = TextView(this)
        status.textSize = 20f
        status.setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
        status.text = "جاري تجهيز البوصلة. أمسك الموبايل مسطح في إيدك."
        content.addView(status, LinearLayout.LayoutParams(-1, -2))

        val again = addButton(content, "قول تاني", 22f) { sayAgain() }
        lockBtn = addButton(content, "ثبّت القبلة", 20f) { toggleLock() }
        setLockLabel(false)
        addButton(content, "رجوع", 16f) { finish() }
        again.contentDescription = "قول تاني: الاتجاه الحالي والقبلة"

        setContentView(scroll)
    }

    private fun addButton(parent: LinearLayout, text: String, size: Float, action: () -> Unit): Button {
        val b = Button(this)
        b.textSize = size
        b.isAllCaps = false
        b.text = text
        b.setOnClickListener { action() }
        parent.addView(b, LinearLayout.LayoutParams(-1, -2))
        return b
    }

    // ---------------- دورة الحياة ----------------
    override fun onResume() {
        super.onResume()
        startSensors()
        if (locState == 0 && qibla < 0.0 && singleListener == null) startLocation()
    }

    override fun onPause() {
        stopSensors()
        stopLocation()
        locking = false
        facing = false
        setLockLabel(false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try { tone?.release() } catch (e: Exception) { }
        tone = null
        ui.removeCallbacksAndMessages(null)
        running = false
        Speaker.stop()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        stopSensors()
        stopLocation()
        try { tone?.release() } catch (e: Exception) { }
        tone = null
        ui.removeCallbacksAndMessages(null)
        Speaker.stop()
        super.onDestroy()
    }

    private fun startSensors() {
        val s = sm
        val r = rotSensor
        if (s == null || r == null) {
            status.text = "الجهاز ده مفيهوش حساس بوصلة، فمش هقدر أقول الاتجاه."
            Speaker.speak(status.text.toString())
            return
        }
        samples = 0
        introDone = false
        qiblaLateSpoken = false
        startedAt = System.currentTimeMillis()
        s.registerListener(this, r, SensorManager.SENSOR_DELAY_UI)
        val m = magSensor
        // حساس المغناطيسية مش محتاج سرعة عالية، الشغل كله على حساس الاتجاه
        if (m != null) s.registerListener(this, m, SensorManager.SENSOR_DELAY_NORMAL)
        running = true
        ui.postDelayed({ tick() }, 300L)
    }

    private fun stopSensors() {
        try { sm?.unregisterListener(this) } catch (e: Exception) { }
    }

    // ---------------- الحساسات ----------------
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor != null && sensor.type == Sensor.TYPE_MAGNETIC_FIELD) magAcc = accuracy
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_MAGNETIC_FIELD) {
            // بعض الأجهزة بتبلّغ الدقة مع القراءة بدل رد الدقة
            if (e.accuracy >= 0) magAcc = e.accuracy
            return
        }
        if (e.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        // الموبايل مسطح (الشاشة لفوق) ولا واقف؟ لو مسطح الاتجاه هو اتجاه أعلى الموبايل، ولو واقف فهو اتجاه ضهر الموبايل
        val flat = Math.abs(rot[8]) > 0.7f
        if (flat != lastFlat) {
            lastFlat = flat
            samples = 0
            sinAvg = 0.0
            cosAvg = 0.0
        }
        val az: Double
        if (flat) {
            SensorManager.getOrientation(rot, ori)
            az = Math.toDegrees(ori[0].toDouble())
        } else {
            SensorManager.remapCoordinateSystem(rot, SensorManager.AXIS_X, SensorManager.AXIS_Z, rot2)
            SensorManager.getOrientation(rot2, ori)
            az = Math.toDegrees(ori[0].toDouble())
        }
        val rad = Math.toRadians(az)
        if (samples == 0) {
            sinAvg = Math.sin(rad)
            cosAvg = Math.cos(rad)
        } else {
            val a = 0.15
            sinAvg += a * (Math.sin(rad) - sinAvg)
            cosAvg += a * (Math.cos(rad) - cosAvg)
        }
        samples++
    }

    // الاتجاه الحالي بالنسبة للشمال الحقيقي (لو معانا موقع) أو المغناطيسي
    private fun heading(): Double {
        val a = Math.toDegrees(Math.atan2(sinAvg, cosAvg)) + declination
        return ((a % 360.0) + 360.0) % 360.0
    }

    private fun accuracyGood(): Boolean {
        return magAcc >= SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM
    }

    // ---------------- الموقع ----------------
    private fun hasLocPerm(): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun prefs(): android.content.SharedPreferences {
        return getSharedPreferences("compass_loc", Context.MODE_PRIVATE)
    }

    private fun startLocation() {
        if (!hasLocPerm()) {
            if (useCached()) return
            status.text = "التطبيق يطلب إذن الموقع عشان يحسب القبلة. اضغط سماح."
            if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), reqLoc)
            return
        }
        val m = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        lm = m
        if (m == null) {
            failLocation("ماقدرتش أحدد القبلة لأن الموقع مش متاح في الهاتف. أنا شغّال كبوصلة بس.")
            return
        }
        var best: Location? = null
        for (p in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            try {
                val l = m.getLastKnownLocation(p)
                if (l != null && (best == null || l.time > best.time)) best = l
            } catch (e: Exception) { }
        }
        if (best != null) {
            setLocation(best.latitude, best.longitude, best.altitude)
            return
        }
        if (useCached()) return
        var enabled = false
        try { enabled = m.isProviderEnabled(LocationManager.NETWORK_PROVIDER) } catch (e: Exception) { }
        if (!enabled) {
            failLocation("الموقع مقفول في الهاتف. شغّله من الإعدادات عشان أحدد القبلة. أنا شغّال كبوصلة بس.")
            return
        }
        val ls = object : LocationListener {
            override fun onLocationChanged(l: Location) {
                if (destroyed) return
                stopLocation()
                setLocation(l.latitude, l.longitude, l.altitude)
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        singleListener = ls
        try {
            @Suppress("DEPRECATION")
            m.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, ls, Looper.getMainLooper())
            ui.postDelayed({
                if (locState == 0 && !destroyed) {
                    stopLocation()
                    failLocation("ماقدرتش ألاقي موقعك دلوقتي. جرّب تشغّل الإنترنت أو تقف في مكان مفتوح. أنا شغّال كبوصلة بس.")
                }
            }, 20000L)
        } catch (e: Exception) {
            failLocation("ماقدرتش أحدد القبلة لأن الموقع مش متاح. أنا شغّال كبوصلة بس.")
        }
    }

    private fun stopLocation() {
        val l = singleListener
        if (l != null) {
            try { lm?.removeUpdates(l) } catch (e: Exception) { }
        }
        singleListener = null
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqLoc) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startLocation()
            } else {
                failLocation("ماقدرتش أحدد القبلة لأن إذن الموقع مش متاح. أنا شغّال كبوصلة بس. تقدر تسمح بالموقع من إعدادات التطبيق في الهاتف.")
            }
        }
    }

    // آخر موقع اتحفظ (تقريبي لحد كيلومتر): بيخلّي القبلة شغالة حتى لو الموقع مش متاح المرة دي
    private fun useCached(): Boolean {
        val p = prefs()
        if (!p.contains("lat")) return false
        setLocation(p.getFloat("lat", 0f).toDouble(), p.getFloat("lon", 0f).toDouble(), 0.0, false)
        return true
    }

    private fun setLocation(lat: Double, lon: Double, alt: Double, save: Boolean = true) {
        if (save) {
            val rl = Math.round(lat * 100.0) / 100.0
            val ro = Math.round(lon * 100.0) / 100.0
            prefs().edit().putFloat("lat", rl.toFloat()).putFloat("lon", ro.toFloat()).apply()
        }
        qibla = QiblaMath.bearing(lat, lon)
        declination = try {
            GeomagneticField(lat.toFloat(), lon.toFloat(), alt.toFloat(), System.currentTimeMillis()).declination.toDouble()
        } catch (e: Exception) {
            0.0
        }
        locState = 1
        // لو المقدمة اتقالت من غير القبلة، نقولها دلوقتي
        if (introDone && !qiblaLateSpoken) {
            qiblaLateSpoken = true
            sayAgain()
        }
    }

    private fun failLocation(msg: String) {
        locState = 2
        locFailMsg = msg
        if (introDone && !qiblaLateSpoken) {
            qiblaLateSpoken = true
            speak(msg)
        }
    }

    // ---------------- الكلام ----------------
    private fun speak(msg: String) {
        status.text = msg
        Speaker.speak(msg)
    }

    private fun roundTo5(d: Double): Int {
        return (Math.round(Math.abs(d) / 5.0) * 5L).toInt()
    }

    private fun directionText(): String {
        val h = heading()
        return QiblaMath.name(h) + "، " + Math.round(h).toInt() % 360 + " درجة"
    }

    private fun qiblaText(): String {
        if (qibla < 0.0) {
            return if (locState == 0) "لسه بحدد موقعك عشان القبلة." else locFailMsg
        }
        val d = QiblaMath.diff(qibla, heading())
        val a = Math.abs(d)
        if (a <= 5.0) return "إنت قدام القبلة."
        if (a > 150.0) return "القبلة وراك تقريبًا. لف نص لفة."
        val side = if (d > 0) "يمينك" else "شمالك"
        return "القبلة على " + side + " بحوالي " + roundTo5(d) + " درجة."
    }

    private fun eightMsg(): String {
        return "البوصلة مش دقيقة دلوقتي. حرّك الموبايل في الهوا على شكل رقم تمانية كذا مرة، وابعد عن المعادن والمغناطيس."
    }

    private fun sayAgain() {
        if (samples < 3) {
            speak("لسه بجهّز البوصلة. استنى ثانية وجرّب تاني.")
            return
        }
        if (!accuracyGood()) {
            speak(eightMsg() + " الاتجاه الحالي تقريبي: " + directionText() + ".")
            return
        }
        speak(directionText() + ". " + qiblaText())
    }

    // ---------------- المؤقت الرئيسي ----------------
    private fun tick() {
        if (destroyed || !running) return
        val now = System.currentTimeMillis()
        if (!introDone) {
            if (samples >= 12) {
                val waitLoc = locState == 0 && now - startedAt < 6000L
                val waited = now - startedAt
                if (!waitLoc) {
                    if (accuracyGood() || waited > 20000L) {
                        introDone = true
                        qiblaLateSpoken = locState != 0
                        if (accuracyGood()) {
                            speak(directionText() + ". " + qiblaText())
                        } else {
                            speak("الاتجاه تقريبي وممكن يكون غلط: " + directionText() + ". " + eightMsg())
                        }
                    } else if (now - lastEightAt > 12000L) {
                        lastEightAt = now
                        speak(eightMsg())
                    }
                }
            }
        } else if (locking) {
            lockTick(now)
        }
        // المؤقت بيقف لوحده لما المقدمة تخلص ومفيش تثبيت شغال، عشان ما يفضلش شغال على الفاضي
        if (!introDone || locking) ui.postDelayed({ tick() }, 300L)
    }

    // ---------------- ثبّت القبلة ----------------
    // اسم الزر ووصفه الصوتي بيقولوا حالته، عشان قارئ الشاشة يقول الحالة لما تقف على الزر
    private fun setLockLabel(on: Boolean) {
        lockBtn.text = if (on) "إيقاف تثبيت القبلة" else "ثبّت القبلة"
        lockBtn.contentDescription = if (on) "تثبيت القبلة شغال. اضغط لإيقافه" else "ثبّت القبلة: يفضل ينبهك لما تبقى قدام القبلة"
    }

    private fun toggleLock() {
        if (locking) {
            locking = false
            facing = false
            setLockLabel(false)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            speak("تم إيقاف تثبيت القبلة.")
            return
        }
        if (qibla < 0.0) {
            speak(if (locState == 0) "لسه بحدد موقعك عشان القبلة. استنى شوية وجرّب تاني." else locFailMsg)
            return
        }
        locking = true
        facing = false
        lastGuideAt = 0L
        lastFacingBeepAt = 0L
        setLockLabel(true)
        // الشاشة تفضل صاحية طول ما التثبيت شغال بس، عشان ما تطفاش في نص الاستخدام
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ui.postDelayed({ tick() }, 300L)
        speak("تثبيت القبلة شغّال. لف ببطء، وهقولك لما تبقى قدامها.")
    }

    private fun beep() {
        try {
            val tg = tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 80).also { tone = it }
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 150)
        } catch (e: Throwable) { }
    }

    private fun lockTick(now: Long) {
        if (!accuracyGood()) {
            if (now - lastEightAt > 12000L) {
                lastEightAt = now
                facing = false
                speak(eightMsg())
            }
            return
        }
        val d = QiblaMath.diff(qibla, heading())
        val a = Math.abs(d)
        if (!facing && a <= 4.0) {
            facing = true
            lastFacingBeepAt = now
            beep()
            speak("إنت قدام القبلة.")
            return
        }
        if (facing) {
            if (a > 9.0) {
                facing = false
                lastGuideAt = now
                val side = if (d > 0) "يمين" else "شمال"
                speak("خرجت عن القبلة. لف " + side + " حوالي " + roundTo5(d) + " درجة.")
            } else if (now - lastFacingBeepAt > 2000L) {
                // نغمة قصيرة كل ثانيتين طول ما إنت قدام القبلة، من غير كلام
                lastFacingBeepAt = now
                beep()
            }
            return
        }
        // لسه مش قدام القبلة: إرشاد قصير كل 3 ثواني ونص، بعد ما الكلام اللي قبله يخلص
        if (now - lastGuideAt > 3500L && !Speaker.isSpeaking()) {
            lastGuideAt = now
            if (a > 150.0) {
                speak("القبلة وراك. لف نص لفة.")
            } else {
                val side = if (d > 0) "يمين" else "شمال"
                speak("لف " + side + " حوالي " + roundTo5(d) + " درجة.")
            }
        }
    }
}
