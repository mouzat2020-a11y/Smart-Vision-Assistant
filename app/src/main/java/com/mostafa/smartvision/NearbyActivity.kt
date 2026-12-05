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
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

// ================== الأماكن القريبة ==================
// بياخد قراءة موقع واحدة بس، وبيسأل خريطة الشوارع المفتوحة (OpenStreetMap عن طريق Overpass)
// عن أقرب حاجة من نوع معيّن، ويقول اسمها والمسافة بالمتر، ولو البوصلة شغالة يقول على يمينك ولا شمالك.
// المصدر مجاني ومن غير أي مفتاح. مفيش تتبع مستمر للموقع.
class NearbyActivity : Activity(), SensorEventListener {
    private val ui = Handler(Looper.getMainLooper())
    private val ownerTag = "near" + System.identityHashCode(this)
    private var destroyed = false
    private var working = false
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
        Ui.live(status)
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
        // البوصلة بتشتغل بس وقت الحاجة، وبتتقفل لوحدها بعد ثواني
        startHeading()
    }

    override fun onPause() {
        stopHeading()
        stopLocation()
        Speaker.stop()
        ui.removeCallbacksAndMessages(null)
        working = false
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        stopHeading()
        stopLocation()
        Http.cancelOwner(ownerTag)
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
            say("محتاج إنترنت عشان أدور على الأماكن القريبة.")
            return
        }
        val m = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (m == null) {
            say("ماقدرتش أوصل لخدمة الموقع في الهاتف.")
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
        try {
            @Suppress("DEPRECATION")
            m.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, ls, Looper.getMainLooper())
        } catch (e: Exception) {
            try {
                @Suppress("DEPRECATION")
                m.requestSingleUpdate(LocationManager.GPS_PROVIDER, ls, Looper.getMainLooper())
            } catch (e2: Exception) {
                stopLocation()
                working = false
                say("ماقدرتش أطلب موقعك. اتأكد إن الموقع شغال في الهاتف.")
                return
            }
        }
        val to = Runnable {
            if (working && !destroyed && singleListener != null) {
                stopLocation()
                working = false
                say("ماقدرتش ألاقي موقعك دلوقتي. جرّب في مكان مفتوح أو شغّل الإنترنت وجرّب تاني.")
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
    private fun search(cat: Cat, lat: Double, lon: Double) {
        working = true
        status.text = "بدور على أقرب " + cat.spoken + "."
        val q = "[out:json][timeout:25];nwr" + cat.filter + "(around:2000," + lat + "," + lon + ");out center 40;"
        val url = try {
            "https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(q, "UTF-8")
        } catch (e: Exception) {
            working = false
            say("حصلت مشكلة في تجهيز البحث. جرّب تاني.")
            return
        }
        Http.thread(ownerTag) {
            val headers = HashMap<String, String>()
            headers["User-Agent"] = "SmartVisionAssistant/1.0 (Android; accessibility app)"
            val res = Http.get(url, headers, 20000)
            var out: String? = null
            var name = ""
            var dist = -1
            var bearing = 0.0
            var nla = 0.0
            var nlo = 0.0
            if (res.code < 200 || res.code > 299) {
                out = "ماقدرتش أوصل لخريطة الأماكن دلوقتي. جرّب تاني بعد شوية."
            } else {
                try {
                    val arr = JSONObject(res.body).optJSONArray("elements") ?: JSONArray()
                    var best = Double.MAX_VALUE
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
                        val d = r[0].toDouble()
                        if (d < best) {
                            best = d
                            dist = Math.round(d).toInt()
                            bearing = r[1].toDouble()
                            name = nm
                            nla = la
                            nlo = lo
                        }
                    }
                } catch (e: Exception) {
                    out = "ماقدرتش أفهم رد خريطة الأماكن. جرّب تاني."
                }
                if (out == null) {
                    out = if (dist < 0) {
                        "مفيش " + cat.spoken + " في حدود كيلومترين من مكانك. جرّب نوع تاني، أو جرّب في مكان تاني."
                    } else {
                        buildText(cat, name, dist, bearing)
                    }
                }
            }
            val txt = out ?: "ماقدرتش أدور على الأماكن دلوقتي. جرّب تاني."
            val nm = name
            val dl = dist
            val pla = nla
            val plo = nlo
            runOnUiThread {
                if (destroyed) return@runOnUiThread
                working = false
                lastText = txt
                if (dl >= 0) {
                    lastLat = pla
                    lastLon = plo
                    lastName = nm
                    mapsBtn.visibility = android.view.View.VISIBLE
                }
                say(txt)
            }
        }
    }

    private fun buildText(cat: Cat, name: String, dist: Int, bearing: Double): String {
        val sb = StringBuilder()
        sb.append("أقرب " + cat.spoken)
        if (name.isNotEmpty()) sb.append(" اسمها " + name)
        sb.append("، على بعد " + distText(dist))
        val side = sideText(bearing)
        if (side.isNotEmpty()) sb.append("، و" + side)
        sb.append(".")
        if (name.isEmpty()) sb.append(" الاسم مش مكتوب على الخريطة.")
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
