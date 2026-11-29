package com.mostafa.smartvision.radio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class RadioStore(context: Context) {

    private val prefs = context.getSharedPreferences("smart_vision_radio_store", Context.MODE_PRIVATE)

    // ---------- المفضلة (تُحفظ بتفاصيل المحطة عشان تظهر حتى لو القائمة الأصلية مش متحمّلة) ----------
    fun getFavoriteStations(): List<RadioStation> = readStations("favorites_json")

    fun isFavorite(streamUrl: String): Boolean = getFavoriteStations().any { it.streamUrl == streamUrl }

    /** يرجع true لو اتضافت، false لو اتشالت */
    fun toggleFavorite(st: RadioStation): Boolean {
        val list = getFavoriteStations().toMutableList()
        val idx = list.indexOfFirst { it.streamUrl == st.streamUrl }
        val added: Boolean
        if (idx >= 0) {
            list.removeAt(idx)
            added = false
        } else {
            list.add(st.copy(customName = null))
            added = true
        }
        writeStations("favorites_json", list)
        return added
    }

    // ---------- المخفي والمعطّل ----------
    fun getHiddenStations(): List<RadioStation> = readStations("hidden_stations_json")

    fun getHiddenUrls(): Set<String> {
        val old = prefs.getStringSet("hidden_urls", emptySet())?.toSet() ?: emptySet()
        return old + getHiddenStations().map { it.streamUrl }
    }

    fun hideStation(st: RadioStation) {
        val l = getHiddenStations().toMutableList()
        if (l.none { it.streamUrl == st.streamUrl }) {
            l.add(st.copy(customName = null))
            writeStations("hidden_stations_json", l)
        }
    }

    fun unhide(streamUrl: String) {
        writeStations("hidden_stations_json", getHiddenStations().filterNot { it.streamUrl == streamUrl })
        val old = prefs.getStringSet("hidden_urls", emptySet())?.toMutableSet() ?: mutableSetOf()
        if (old.remove(streamUrl)) prefs.edit().putStringSet("hidden_urls", old).apply()
    }

    fun restoreAllHidden() {
        prefs.edit().remove("hidden_urls").remove("hidden_stations_json").apply()
    }

    // المحطة المعطّلة بتفضل في القائمة بعلامة "لا يعمل حاليًا"، ومش بتتمسح
    fun getDeadUrls(): Set<String> = prefs.getStringSet("dead_urls", emptySet())?.toSet() ?: emptySet()

    fun markDeadUrl(streamUrl: String) {
        val current = getDeadUrls().toMutableSet()
        current.add(streamUrl)
        prefs.edit().putStringSet("dead_urls", current).apply()
    }

    fun clearDeadUrl(streamUrl: String) {
        val current = getDeadUrls().toMutableSet()
        if (current.remove(streamUrl)) prefs.edit().putStringSet("dead_urls", current).apply()
    }

    // ---------- آخر محطة ومؤقت النوم ----------
    fun getLastPlayedUrl(): String? = prefs.getString("last_played_url", null)

    fun setLastPlayedUrl(url: String?) {
        prefs.edit().putString("last_played_url", url).apply()
    }

    fun getSleepTimerMinutes(): Int = prefs.getInt("sleep_timer_minutes", 0)

    fun setSleepTimerMinutes(minutes: Int) {
        prefs.edit().putInt("sleep_timer_minutes", minutes).apply()
    }

    // ---------- الأسماء المخصصة ----------
    fun getCustomNames(): Map<String, String> {
        val raw = prefs.getString("custom_names_json", null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = mutableMapOf<String, String>()
            obj.keys().forEach { k -> map[k] = obj.getString(k) }
            map
        }.getOrDefault(emptyMap())
    }

    fun setCustomName(streamUrl: String, newName: String?) {
        val map = getCustomNames().toMutableMap()
        if (newName.isNullOrBlank()) map.remove(streamUrl) else map[streamUrl] = newName.trim()
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        prefs.edit().putString("custom_names_json", obj.toString()).apply()
    }

    // ---------- المحطات المضافة يدويًا ----------
    fun getUserStations(): List<RadioStation> =
        readStations("user_stations_json").map { it.copy(isUserAdded = true) }

    fun addUserStation(name: String, streamUrl: String) {
        val list = getUserStations().toMutableList()
        list.add(
            RadioStation(
                id = "user_${System.currentTimeMillis()}",
                name = name.trim(),
                streamUrl = streamUrl.trim(),
                isUserAdded = true
            )
        )
        writeStations("user_stations_json", list)
    }

    fun removeUserStation(streamUrl: String) {
        writeStations("user_stations_json", getUserStations().filterNot { it.streamUrl == streamUrl })
    }

    // ---------- قوائم M3U ----------
    fun saveCachedM3u(key: String, content: String) {
        prefs.edit()
            .putString("cache_m3u_$key", content)
            .putLong("cache_m3u_ts_$key", System.currentTimeMillis())
            .apply()
    }

    fun getCachedM3u(key: String): String? = prefs.getString("cache_m3u_$key", null)

    fun getCustomM3uUrls(): List<String> {
        val raw = prefs.getString("custom_m3u_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.getString(it) }
        }.getOrDefault(emptyList())
    }

    fun addCustomM3uUrl(url: String) {
        val list = getCustomM3uUrls().toMutableList()
        if (!list.contains(url)) list.add(url)
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs.edit().putString("custom_m3u_json", arr.toString()).apply()
    }

    // ---------- ترتيب المحطات داخل كل قسم (النقل لأعلى وأسفل) ----------
    fun getOrder(sectionKey: String): List<String> {
        val raw = prefs.getString("order_" + sectionKey, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.getString(it) }
        }.getOrDefault(emptyList())
    }

    fun setOrder(sectionKey: String, urls: List<String>) {
        val arr = JSONArray()
        urls.forEach { arr.put(it) }
        prefs.edit().putString("order_" + sectionKey, arr.toString()).apply()
    }

    // ---------- آخر محطة اتشغلت (بتفاصيلها، عشان زر "آخر محطة سمعتها") ----------
    fun getLastStation(): RadioStation? = readStations("last_station_json").firstOrNull()

    fun setLastStation(st: RadioStation) {
        writeStations("last_station_json", listOf(st))
    }

    // ---------- تنظيم الأقسام والترتيب ----------
    fun getCustomSections(): List<Pair<String, String>> {
        val raw = prefs.getString("sec_custom_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                o.getString("id") to o.getString("name")
            }
        }.getOrDefault(emptyList())
    }

    private fun saveCustomSections(list: List<Pair<String, String>>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.first).put("name", it.second)) }
        prefs.edit().putString("sec_custom_json", arr.toString()).apply()
    }

    fun addCustomSection(name: String): String {
        val id = "c_" + System.currentTimeMillis()
        saveCustomSections(getCustomSections() + (id to name.trim()))
        return id
    }

    fun removeCustomSection(id: String) {
        saveCustomSections(getCustomSections().filterNot { it.first == id })
        setSectionName(id, null)
        setStationOrder(id, null)
        val ov = getStationOverrides()
        for ((u, sec) in ov) if (sec == id) setStationOverride(u, null)
        setSectionOrder(getSectionOrder().filterNot { it == id })
    }

    private fun readStringMap(key: String): Map<String, String> {
        val raw = prefs.getString(key, null) ?: return emptyMap()
        return runCatching {
            val o = JSONObject(raw)
            val m = LinkedHashMap<String, String>()
            o.keys().forEach { k -> m[k] = o.getString(k) }
            m
        }.getOrDefault(emptyMap())
    }

    private fun writeStringMap(key: String, m: Map<String, String>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, v) }
        prefs.edit().putString(key, o.toString()).apply()
    }

    fun getSectionNames(): Map<String, String> = readStringMap("sec_names_json")

    fun setSectionName(id: String, name: String?) {
        val m = getSectionNames().toMutableMap()
        if (name.isNullOrBlank()) m.remove(id) else m[id] = name.trim()
        writeStringMap("sec_names_json", m)
    }

    fun getSectionOrder(): List<String> {
        val raw = prefs.getString("sec_order_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.getString(it) }
        }.getOrDefault(emptyList())
    }

    fun setSectionOrder(ids: List<String>) {
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        prefs.edit().putString("sec_order_json", arr.toString()).apply()
    }

    fun getStationOverrides(): Map<String, String> = readStringMap("station_over_json")

    fun setStationOverride(streamUrl: String, secId: String?) {
        val m = getStationOverrides().toMutableMap()
        if (secId == null) m.remove(streamUrl) else m[streamUrl] = secId
        writeStringMap("station_over_json", m)
    }

    fun getStationOrder(secId: String): List<String> {
        val raw = prefs.getString("station_order_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONObject(raw).optJSONArray(secId) ?: return emptyList()
            List(arr.length()) { arr.getString(it) }
        }.getOrDefault(emptyList())
    }

    fun setStationOrder(secId: String, urls: List<String>?) {
        val o = runCatching { JSONObject(prefs.getString("station_order_json", null) ?: "{}") }.getOrDefault(JSONObject())
        if (urls == null) {
            o.remove(secId)
        } else {
            val arr = JSONArray()
            urls.forEach { arr.put(it) }
            o.put(secId, arr)
        }
        prefs.edit().putString("station_order_json", o.toString()).apply()
    }

    // محطات اتنقلت من قوائم الإنترنت لأقسامك، فلازم تفضل موجودة
    fun getExtraStations(): List<RadioStation> = readStations("extra_stations_json")

    fun addExtraStation(st: RadioStation) {
        val l = getExtraStations().toMutableList()
        if (l.none { it.streamUrl == st.streamUrl }) {
            l.add(st)
            writeStations("extra_stations_json", l)
        }
    }

    /** ترتيب المفضلة: القائمة الجديدة الأول، وبعدها أي مفضلة مش فيها */
    fun setFavoriteOrder(list: List<RadioStation>) {
        val seen = HashSet<String>()
        val out = ArrayList<RadioStation>()
        for (st in list) if (seen.add(st.streamUrl)) out.add(st.copy(customName = null))
        for (st in getFavoriteStations()) if (seen.add(st.streamUrl)) out.add(st)
        writeStations("favorites_json", out)
    }

    // ---------- مساعدات داخلية ----------
    private fun readStations(key: String): List<RadioStation> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { idx ->
                val o = arr.getJSONObject(idx)
                RadioStation(
                    id = o.optString("id", "s_$idx"),
                    name = o.getString("name"),
                    streamUrl = o.getString("streamUrl"),
                    fallbackUrl = o.optString("fallbackUrl").takeIf { it.isNotBlank() },
                    isMaspero = o.optBoolean("isMaspero", false),
                    countryCode = o.optString("countryCode", ""),
                    category = o.optString("category", "")
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writeStations(key: String, list: List<RadioStation>) {
        val arr = JSONArray()
        list.forEach { st ->
            arr.put(
                JSONObject().apply {
                    put("id", st.id)
                    put("name", st.name)
                    put("streamUrl", st.streamUrl)
                    put("fallbackUrl", st.fallbackUrl ?: "")
                    put("isMaspero", st.isMaspero)
                    put("countryCode", st.countryCode)
                    put("category", st.category)
                }
            )
        }
        prefs.edit().putString(key, arr.toString()).apply()
    }
}
