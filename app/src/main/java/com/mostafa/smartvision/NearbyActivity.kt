package com.mostafa.smartvision

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import org.json.JSONObject
import java.net.URLEncoder

// ================== الأماكن القريبة ==================
// قراءة موقع واحدة بس، وبعدها سؤال لخريطة الشوارع المفتوحة (OpenStreetMap عن طريق Overpass).
// المصدر مجاني ومن غير مفتاح. بنجرّب أكتر من سيرفر، وبنصغّر نصف القطر لو السيرفرات كلها ما ردتش،
// وكل محاولة ليها وقت محدود، والمحاولات كلها بتتلغي أول ما نسيب الشاشة.
class NearbyActivity : Activity(), SensorEventListener {
    private val ui = Handler(Looper.getMainLooper())
    private val ownerTag = "near" + System.identityHashCode(this)
    private var destroyed = false
    private var working = false
    private var token = 0
    private var pendingCat: Cat? = null
    private val reqLoc = 72

    private lateinit var status: TextView
    private lateinit var mapsBtn: Button
    private lateinit var repeatBtn: Button
    private var lastText = ""
    private var lastLat = 0.0
    private var lastLon = 0.0
    private var lastName = ""

    private var lm: LocationManager? = null
    private var singleListener: LocationListener? = null
    private var locTimeout: Runnable? = null

    private var sm: SensorManager? = null
    private var heading = -1.0
    private var headingUntil = 0L

    private class Cat(val label: String, val filter: String, val spoken: String)

    private class Place(val name: String, val lat: Double, val lon: Double, val dist: Int, val bearing: Double)

    // السيرفرات اللي بتتكلم: التجربة الحقيقية بتقول الأول والثاني بيردوا في حوالي ثانية،
    // والسيرفر الرسمي بيتأخر من ٢٨ لـ ٤٨ ثانية، فبنحطه آخر واحد.
    private val instances = listOf(
        "https://overpass.kumi.systems/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass-api.de/api/interpreter"
    )
    // لو محدش رد، بنصغّر نصف القطر: الطلب الأصغر أسرع وأخف على السيرفر
    private val radii = intArrayOf(2000, 1000, 500)
    private val perTryMs = 15000
    private val budgetMs = 55000L

    private val cats = listOf(
        Cat("صيدلية", "[\"amenity\"=\"pharmacy\"]", "صيدلية"),
        Cat("مستشفى", "[\"amenity\"=\"hospital\"]", "مستشفى"),
        Cat("سوبر ماركت", "[\"shop\"=\"supermarket\"]", "سوبر ماركت"),
        Cat("مسجد", "[\"amenity\"=\"place_of_worship\"][\"religion\"=\"muslim\"]", "مسجد"),
        Cat("بنك", "[\"amenity\"=\"bank\"]", "بنك")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Speaker.init(this)
        val p = Page(this, "الأماكن القريبة")
        status = p.text("اختار نوع المكان اللي بتدور عليه، وأنا أقولك أقرب واحد فين وعلى بعد كام متر.", 17f)
        p.section("اختار النوع")
        for (c in cats) {
            p.button(c.label) { start(c) }
        }
        mapsBtn = p.pinnedButton("افتح المكان في تطبيق الخرائط") { openMaps() }
        mapsBtn.visibility = android.view.View.GONE
        repeatBtn = p.pinnedButton("قول النتيجة تاني") { repeatLast() }
        p.bottomButton("رجوع") { finish() }
    }

    override fun onResume() {
        super.onResume()
        startHeading()
    }

    override fun onPause() {
        // بنلغي أي طلب شغال، وأي نتيجة توصل بعد كده بتتطنّش
        token++
        working = false
        Http.cancelOwner(ownerTag)
        stopHeading()
        stopLocation()
        ui.removeCallbacksAndMessages(null)
        Speaker.stop()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        token++
        Http.cancelOwner(ownerTag)
        stopHeading()
        stopLocation()
        ui.removeCallbacksAndMessages(null)
        Speaker.stop()
        super.onDestroy()
    }

    private fun say(msg: String) {
        status.text = msg
        Speaker.speak(msg)
    }

    private fun repeatLast() {
        if (lastText.isEmpty()) {
            say("لسه مادورتش على حاجة. اختار نوع المكان الأول.")
            return
        }
        say(lastText)
    }

    // ---------------- البوصلة (ثواني بس) ----------------
    private fun startHeading() {
        val m = getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val s = m.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return
        sm = m
        m.registerListener(this, s, SensorManager.SENSOR_DELAY_UI)
        headingUntil = System.currentTimeMillis() + 8000L
        ui.postDelayed({ if (System.currentTimeMillis() >= headingUntil) stopHeading() }, 8500L)
    }

    private fun stopHeading() {
        try { sm?.unregisterListener(this) } catch (e: Exception) { }
        sm = null
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        try {
            val rot = FloatArray(9)
            val ori = FloatArray(3)
            SensorManager.getRotationMatrixFromVector(rot, e.values)
            SensorManager.getOrientation(rot, ori)
            heading = ((Math.toDegrees(ori[0].toDouble()) % 360.0) + 360.0) % 360.0
        } catch (ex: Exception) { }
    }

    // ---------------- الموقع: قراءة واحدة بس ----------------
    private fun hasPerm(): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun start(cat: Cat) {
        if (working) {
            say("استنى شوية، لسه بدور.")
            return
        }
        pendingCat = cat
        if (!hasPerm()) {
            say("محتاج إذن الموقع عشان ألاقي أقرب " + cat.spoken + " ليك. اضغط سماح.")
            if (Build.VERSION.SDK_INT >= 23) {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), reqLoc)
            }
            return
        }
        if (!Net.isOnline()) {
            say("مفيش إنترنت دلوقتي. البحث عن الأماكن القريبة محتاج إنترنت.")
            return
        }
        val m = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (m == null) {
            say("خدمة الموقع مش متاحة في الهاتف ده.")
            return
        }
        lm = m
        var best: Location? = null
        for (p in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            try {
                val l = m.getLastKnownLocation(p)
                if (l != null && (best == null || l.time > best.time)) best = l
            } catch (e: Exception) { }
        }
        if (best != null && System.currentTimeMillis() - best.time < 10 * 60 * 1000L) {
            search(cat, best.latitude, best.longitude)
            return
        }
        working = true
        say("بحدد موقعك، استنى شوية.")
        val ls = object : LocationListener {
            override fun onLocationChanged(l: Location) {
                if (destroyed) return
                stopLocation()
                search(cat, l.latitude, l.longitude)
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        singleListener = ls
        var asked = false
        try {
            @Suppress("DEPRECATION")
            m.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, ls, Looper.getMainLooper())
            asked = true
        } catch (e: Exception) { }
        if (!asked) {
            try {
                @Suppress("DEPRECATION")
                m.requestSingleUpdate(LocationManager.GPS_PROVIDER, ls, Looper.getMainLooper())
                asked = true
            } catch (e: Exception) { }
        }
        if (!asked) {
            stopLocation()
            working = false
            say("ماقدرتش أطلب موقعك. اتأكد إن الموقع شغال في الهاتف، وجرّب تاني.")
            return
        }
        val to = Runnable {
            if (working && !destroyed && singleListener != null) {
                stopLocation()
                working = false
                say("مش لاقي موقعك دلوقتي. اتأكد إن الموقع شغال في الهاتف، وجرّب في مكان مفتوح.")
            }
        }
        locTimeout = to
        ui.postDelayed(to, 25000L)
    }

    private fun stopLocation() {
        val l = singleListener
        if (l != null) {
            try { lm?.removeUpdates(l) } catch (e: Exception) { }
        }
        singleListener = null
        locTimeout?.let { ui.removeCallbacks(it) }
        locTimeout = null
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != reqLoc) return
        val cat = pendingCat
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (cat != null) start(cat)
        } else {
            say("من غير إذن الموقع مش هعرف ألاقي أقرب حاجة ليك. تقدر تسمح بالموقع من إعدادات التطبيق في الهاتف.")
        }
    }

    // ---------------- البحث ----------------
    private fun query(radius: Int, lat: Double, lon: Double, cat: Cat): String {
        return "[out:json][timeout:25];nwr" + cat.filter + "(around:" + radius + "," + lat + "," + lon + ");out tags center 40;"
    }

    private fun search(cat: Cat, lat: Double, lon: Double) {
        working = true
        token++
        val my = token
        status.text = "بدور على أقرب " + cat.spoken + ". استنى شوية."
        // لو الخريطة اتأخرت، بنقول مرة واحدة إننا لسه بنحاول
        ui.postDelayed({
            if (!destroyed && my == token && working) {
                status.text = "الخريطة بترد ببطء. لسه بحاول."
                Speaker.speak("الخريطة بطيئة شوية. لسه بحاول.")
            }
        }, 9000L)
        val headers = HashMap<String, String>()
        headers["User-Agent"] = "SmartVisionAssistant/1.0 (Android; accessibility app)"
        headers["Accept"] = "application/json"
        Http.thread(ownerTag) {
            val started = System.currentTimeMillis()
            var found: Place? = null
            var answered = false
            var radiusUsed = radii[0]
            var rIdx = 0
            loop@ while (rIdx < radii.size) {
                val radius = radii[rIdx]
                var thisRadiusAnswered = false
                for (inst in instances) {
                    val left = budgetMs - (System.currentTimeMillis() - started)
                    if (left < 4000L) break@loop
                    val url = try {
                        inst + "?data=" + URLEncoder.encode(query(radius, lat, lon, cat), "UTF-8")
                    } catch (e: Exception) {
                        continue
                    }
                    val wait = Math.min(left, perTryMs.toLong()).toInt()
                    val res = Http.get(url, headers, wait)
                    if (res.code < 200 || res.code > 299) continue
                    val list = parse(res.body, lat, lon)
                    if (list == null) continue
                    thisRadiusAnswered = true
                    answered = true
                    radiusUsed = radius
                    if (list.isNotEmpty()) {
                        found = list[0]
                        break@loop
                    }
                    break
                }
                if (thisRadiusAnswered) break
                rIdx++
            }
            val p = found
            val anyAnswer = answered
            val radius = radiusUsed
            runOnUiThread {
                if (destroyed || my != token) return@runOnUiThread
                working = false
                if (p != null) {
                    lastLat = p.lat
                    lastLon = p.lon
                    lastName = p.name
                    mapsBtn.visibility = android.view.View.VISIBLE
                    lastText = buildText(cat, p)
                    say(lastText)
                } else if (anyAnswer) {
                    lastText = ""
                    val within = if (radius >= 1000) "في حدود " + (radius / 1000) + " كيلومتر" else "في حدود " + radius + " متر"
                    say("مفيش " + cat.spoken + " " + within + " من مكانك. جرّب نوع تاني، أو جرّب في مكان تاني.")
                } else {
                    say("خريطة الأماكن مش بترد دلوقتي. جرّب تاني بعد شوية.")
                }
            }
        }
    }

    private fun parse(body: String, lat: Double, lon: Double): List<Place>? {
        try {
            val arr = JSONObject(body).optJSONArray("elements") ?: return null
            val out = ArrayList<Place>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                var la = o.optDouble("lat", Double.NaN)
                var lo = o.optDouble("lon", Double.NaN)
                if (la.isNaN() || lo.isNaN()) {
                    val c = o.optJSONObject("center")
                    if (c != null) {
                        la = c.optDouble("lat", Double.NaN)
                        lo = c.optDouble("lon", Double.NaN)
                    }
                }
                if (la.isNaN() || lo.isNaN()) continue
                val tags = o.optJSONObject("tags")
                var nm = ""
                if (tags != null) {
                    nm = tags.optString("name:ar")
                    if (nm.isEmpty()) nm = tags.optString("name")
                }
                val r = FloatArray(2)
                Location.distanceBetween(lat, lon, la, lo, r)
                out.add(Place(nm, la, lo, Math.round(r[0]).toInt(), r[1].toDouble()))
            }
            out.sortWith(Comparator { a, b -> a.dist.compareTo(b.dist) })
            return out
        } catch (e: Exception) {
            return null
        }
    }

    private fun buildText(cat: Cat, p: Place): String {
        val sb = StringBuilder()
        sb.append("أقرب " + cat.spoken)
        if (p.name.isNotEmpty()) sb.append(" اسمها " + p.name)
        sb.append("، على بعد " + distText(p.dist))
        val side = sideText(p.bearing)
        if (side.isNotEmpty()) sb.append("، و" + side)
        sb.append(".")
        if (p.name.isEmpty()) sb.append(" الاسم مش مكتوب على الخريطة.")
        return sb.toString()
    }

    private fun distText(m: Int): String {
        if (m < 1000) return m.toString() + " متر"
        val km = m / 1000
        val rem = ((m % 1000) / 100) * 100
        return if (rem == 0) "حوالي " + km + " كيلومتر" else "حوالي " + km + " كيلو و " + rem + " متر"
    }

    private fun sideText(bearing: Double): String {
        if (heading < 0.0) return ""
        if (System.currentTimeMillis() > headingUntil) return ""
        var d = bearing - heading
        d = ((d % 360.0) + 360.0) % 360.0
        return when {
            d <= 30.0 || d >= 330.0 -> "قدامك"
            d < 150.0 -> "على يمينك"
            d <= 210.0 -> "وراك"
            else -> "على شمالك"
        }
    }

    // ---------------- الخرائط ----------------
    private fun openMaps() {
        if (lastText.isEmpty()) {
            say("لسه مادورتش على حاجة. اختار نوع المكان الأول.")
            return
        }
        val label = if (lastName.isEmpty()) "المكان" else lastName
        val uri = Uri.parse("geo:0,0?q=" + lastLat + "," + lastLon + "(" + Uri.encode(label) + ")")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
            say("فتحت المكان في تطبيق الخرائط.")
        } catch (e: Exception) {
            say("مفيش تطبيق خرائط على الجهاز ده.")
        }
    }
}
