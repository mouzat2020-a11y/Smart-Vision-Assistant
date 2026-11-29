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
    fun getHiddenUrls(): Set<String> = prefs.getStringSet("hidden_urls", emptySet())?.toSet() ?: emptySet()

    fun hideUrl(streamUrl: String) {
        val current = getHiddenUrls().toMutableSet()
        current.add(streamUrl)
        prefs.edit().putStringSet("hidden_urls", current).apply()
    }

    fun restoreAllHidden() {
        prefs.edit().remove("hidden_urls").apply()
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

    // ---------- آخر محطة اتشغلت (بتفاصيلها، عشان زر "آخر محطة سمعتها") ----------
    fun getLastStation(): RadioStation? = readStations("last_station_json").firstOrNull()

    fun setLastStation(st: RadioStation) {
        writeStations("last_station_json", listOf(st))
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
