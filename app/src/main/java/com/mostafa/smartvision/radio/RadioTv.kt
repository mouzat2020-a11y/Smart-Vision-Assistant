package com.mostafa.smartvision.radio

/** تصنيف القنوات التلفزيونية (صوت فقط) حسب النوع، زي أقسام القنوات في إضافة الـ Lua. */
object RadioTv {

    val categories: List<Pair<String, String>> = listOf(
        "all" to "كل القنوات",
        "eg" to "القنوات المصرية",
        "gen" to "القنوات العامة والمنوعات",
        "drama" to "قنوات الدراما والمسلسلات",
        "news" to "قنوات الأخبار",
        "sport" to "قنوات الرياضة",
        "movie" to "قنوات الأفلام والسينما",
        "music" to "قنوات الموسيقى والأغاني",
        "kids" to "قنوات الأطفال",
        "relig" to "قنوات القرآن الكريم والدين"
    )

    private val keywords: Map<String, List<String>> = mapOf(
        "sport" to listOf("sport", "رياضه", "الاهلي", "ahly", "الزمالك", "zamalek", "كوره", "الدوري", "kora"),
        "news" to listOf("news", "اخبار", "اخباريه", "extra", "اكسترا"),
        "drama" to listOf("drama", "دراما", "مسلسل", "series", "serial"),
        "movie" to listOf("movie", "film", "افلام", "فيلم", "سينما", "cinema", "aflam"),
        "music" to listOf("music", "موسيقي", "اغاني", "مزيكا", "mazzika", "aghani", "كليب"),
        "kids" to listOf("kids", "اطفال", "cartoon", "كرتون", "toyor", "طيور", "baby", "بيبي"),
        "relig" to listOf(
            "quran", "قران", "makkah", "mecca", "madina", "sunnah", "iqraa", "اقرا", "hafez", "الحافظ",
            "azhar", "الازهر", "rahma", "الرحمه", "islam", "اسلام", "relig", "سنه"
        ),
        "gen" to listOf("gen", "general", "entertainment", "عام", "منوع")
    )

    fun matches(cat: String, st: RadioStation): Boolean {
        if (cat == "all") return true
        if (cat == "eg") return st.countryCode.equals("EG", ignoreCase = true)
        val hay = RadioBrowser.norm(st.name + " " + st.category)
        return keywords[cat].orEmpty().any { hay.contains(it) }
    }

    fun title(cat: String): String = categories.firstOrNull { it.first == cat }?.second ?: "القنوات"
}
