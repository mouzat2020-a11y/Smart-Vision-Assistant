package com.mostafa.smartvision.radio

/** تنظيم الأقسام والترتيب (منقول من ORG في إضافة الـ Lua): أقسام أساسية + أقسام من عندك + نقل المحطات بينهم. */
class RadioOrg(private val store: RadioStore) {

    companion object {
        val BASE_IDS: List<String> = listOf("masp", "other", "all", "fav", "mine")
        val BASE_NAMES: Map<String, String> = mapOf(
            "masp" to "إذاعات ماسبيرو",
            "other" to "المحطات الرقمية والخاصة (الباقي)",
            "all" to "كل المحطات",
            "fav" to "المفضلة",
            "mine" to "محطات أضفتها أنت"
        )
    }

    fun isCustom(id: String): Boolean = id.startsWith("c_")

    /** الأقسام بالترتيب اللي اخترته: (المعرّف، الاسم) */
    fun sections(): List<Pair<String, String>> {
        val names = store.getSectionNames()
        val all = ArrayList<Pair<String, String>>()
        for (id in BASE_IDS) all.add(id to (names[id] ?: BASE_NAMES.getValue(id)))
        for (c in store.getCustomSections()) all.add(c.first to (names[c.first] ?: c.second))
        val order = store.getSectionOrder()
        if (order.isEmpty()) return all
        val pos = HashMap<String, Int>()
        order.forEachIndexed { i, id -> pos[id] = i }
        return all.withIndex().sortedBy { pos[it.value.first] ?: (1000 + it.index) }.map { it.value }
    }

    fun sectionName(id: String): String = sections().firstOrNull { it.first == id }?.second ?: id

    fun customIds(): Set<String> = store.getCustomSections().map { it.first }.toSet()

    private fun natural(st: RadioStation): String =
        if (st.isUserAdded) "mine" else if (st.isMaspero) "masp" else "other"

    fun secOf(
        st: RadioStation,
        overrides: Map<String, String> = store.getStationOverrides(),
        customs: Set<String> = customIds()
    ): String {
        val o = overrides[st.streamUrl]
        if (o != null && (o == "masp" || o == "other" || o == "mine" || customs.contains(o))) return o
        return natural(st)
    }

    fun applyOrder(id: String, list: List<RadioStation>): List<RadioStation> {
        val ord = store.getStationOrder(id)
        if (ord.isEmpty()) return list
        val pos = HashMap<String, Int>()
        ord.forEachIndexed { i, u -> if (!pos.containsKey(u)) pos[u] = i }
        return list.withIndex().sortedBy { pos[it.value.streamUrl] ?: (100000 + it.index) }.map { it.value }
    }

    fun relocate(list: List<RadioStation>, from: Int, to: Int): List<RadioStation> {
        val m = list.toMutableList()
        val x = m.removeAt(from)
        m.add(to, x)
        return m
    }

    fun commit(id: String, list: List<RadioStation>) {
        if (id == "fav") store.setFavoriteOrder(list) else store.setStationOrder(id, list.map { it.streamUrl })
    }

    fun newSection(name: String): String = store.addCustomSection(name)

    fun moveToSection(st: RadioStation, target: String) {
        store.setStationOverride(st.streamUrl, target)
        store.addExtraStation(st.copy(customName = null))
    }
}
