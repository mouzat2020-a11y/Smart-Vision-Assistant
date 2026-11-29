package com.mostafa.smartvision.radio

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class RadioActivity : Activity() {

    private lateinit var store: RadioStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var radioService: RadioService? = null
    private var isBound = false

    private lateinit var statusView: TextView
    private lateinit var sectionView: TextView
    private lateinit var searchInput: EditText
    private lateinit var listView: ListView
    private lateinit var btnPlayPause: Button
    private lateinit var btnFavCurrent: Button
    private lateinit var btnRecord: Button

    // مفاتيح الأقسام: masp | all | fav | mine | tv:<cat> | ar:<key> | cc:<CC>
    private var sectionKey = "masp"
    private var sectionTitle = "إذاعات ماسبيرو"
    private var displayed: List<RadioStation> = emptyList()
    private var lastSelected: RadioStation? = null
    private var scanJob: Job? = null
    private var lastStatusMsg = ""

    private var tvStations: List<RadioStation> = emptyList()
    private var egDirectory: List<RadioStation> = emptyList()
    private val dynamicLists = HashMap<String, List<RadioStation>>()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? RadioService.LocalBinder ?: return
            radioService = binder.getService()
            isBound = true
            observeServiceState()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isBound = false
            radioService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = RadioStore(this)
        title = "الراديو والقنوات"
        buildUi()
        requestNotificationPermission()
        startAndBindService()
        loadTvChannels(forceRefresh = false)
        loadEgyptDirectory(forceRefresh = false)
        openFromIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFromIntent(intent)
    }

    private fun openFromIntent(i: Intent?) {
        val key = i?.getStringExtra("section") ?: "masp"
        openSection(key, titleFor(key))
    }

    private fun titleFor(key: String): String = when {
        key == "masp" -> "إذاعات ماسبيرو"
        key == "all" -> "كل الإذاعات"
        key == "fav" -> "المفضلة"
        key == "mine" -> "محطات أضفتها"
        key.startsWith("tv:") -> "القنوات التلفزيونية، " + RadioTv.title(key.removePrefix("tv:"))
        key.startsWith("ar:") -> RadioBrowser.sections.firstOrNull { it.key == key.removePrefix("ar:") }?.title ?: "إذاعات عربية"
        key.startsWith("cc:") -> "إذاعات " + (RadioBrowser.countries.firstOrNull { it.first == key.removePrefix("cc:") }?.second ?: "")
        else -> "الراديو والقنوات"
    }

    // ---------------- الواجهة ----------------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(24, 24, 24, 24)
        }

        sectionView = TextView(this).apply {
            text = "الراديو والقنوات"
            textSize = 22f
            setPadding(8, 8, 8, 8)
            if (Build.VERSION.SDK_INT >= 28) setAccessibilityHeading(true)
        }
        root.addView(sectionView, matchWrap())

        statusView = TextView(this).apply {
            text = "جاهز. اختر محطة للتشغيل"
            textSize = 17f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(8, 8, 8, 12)
        }
        root.addView(statusView, matchWrap())

        val row1 = horizontalRow()
        row1.addView(actionButton("ماسبيرو", "عرض إذاعات ماسبيرو") { openSection("masp", titleFor("masp")) }, weighted())
        row1.addView(actionButton("كل الإذاعات", "عرض جميع الإذاعات") { openSection("all", titleFor("all")) }, weighted())
        row1.addView(actionButton("القنوات", "اختيار قسم القنوات التلفزيونية، صوت فقط") { chooseTvCategory() }, weighted())
        root.addView(row1)

        val row2 = horizontalRow()
        row2.addView(actionButton("إذاعات عربية", "اختيار قسم من الإذاعات العربية مثل القرآن والأخبار والموسيقى") { chooseArabicSection() }, weighted())
        row2.addView(actionButton("حسب الدولة", "اختيار دولة لعرض إذاعاتها") { chooseCountry() }, weighted())
        row2.addView(actionButton("المفضلة", "عرض المحطات المفضلة") { openSection("fav", titleFor("fav")) }, weighted())
        root.addView(row2)

        val row3 = horizontalRow()
        row3.addView(actionButton("مضافة يدوياً", "عرض المحطات التي أضفتها بنفسك") { openSection("mine", titleFor("mine")) }, weighted())
        row3.addView(actionButton("إضافة محطة", "إضافة رابط محطة جديد") { showAddStationDialog() }, weighted())
        row3.addView(actionButton("المزيد", "خيارات إضافية: تحديث القائمة، إضافة قائمة M3U، استعادة المحطات المخفية") { showMoreDialog() }, weighted())
        root.addView(row3)

        searchInput = EditText(this).apply {
            hint = "ابحث بالاسم عن إذاعة أو قناة"
            contentDescription = "مربع البحث بالاسم داخل القسم الحالي"
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = showList(announce = false)
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        root.addView(searchInput, matchWrap())

        listView = ListView(this).apply {
            contentDescription = "قائمة المحطات والقنوات"
            setOnItemClickListener { _, _, position, _ ->
                val st = displayed.getOrNull(position) ?: return@setOnItemClickListener
                lastSelected = st
                radioService?.setQueueAndPlay(displayed, position)
            }
            setOnItemLongClickListener { _, _, position, _ ->
                displayed.getOrNull(position)?.let {
                    lastSelected = it
                    showStationOptionsDialog(it)
                }
                true
            }
        }
        root.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val c1 = horizontalRow()
        c1.addView(actionButton("السابقة", "تشغيل المحطة السابقة") { radioService?.playPrevious() }, weighted())
        btnPlayPause = actionButton("تشغيل", "تشغيل أو إيقاف مؤقت للبث") { radioService?.togglePlayPause() }
        c1.addView(btnPlayPause, weighted())
        c1.addView(actionButton("التالية", "تشغيل المحطة التالية") { radioService?.playNext() }, weighted())
        root.addView(c1)

        val c2 = horizontalRow()
        btnFavCurrent = actionButton("إضافة للمفضلة", "إضافة أو إزالة المحطة المحددة من المفضلة") { toggleFavoriteOfSelected() }
        c2.addView(btnFavCurrent, weighted())
        c2.addView(actionButton("خيارات المحطة", "خيارات المحطة المحددة: إعادة تسمية أو إخفاء") {
            val st = lastSelected
            if (st == null) status("اختر محطة من القائمة أولاً") else showStationOptionsDialog(st)
        }, weighted())
        root.addView(c2)

        val c3 = horizontalRow()
        c3.addView(actionButton("مؤقت النوم", "ضبط مؤقت إيقاف الراديو تلقائياً") { showSleepTimerDialog() }, weighted())
        btnRecord = actionButton("تسجيل", "بدء أو إيقاف تسجيل البث الصوتي") { radioService?.toggleRecording() }
        c3.addView(btnRecord, weighted())
        c3.addView(actionButton("إيقاف تام", "إيقاف البث نهائياً وإغلاق الإشعار") { radioService?.stopPlayback() }, weighted())
        root.addView(c3)

        val c4 = horizontalRow()
        c4.addView(actionButton("إيه اللي شغال؟", "اعرف اسم البرنامج أو الأغنية اللي شغالة دلوقتي") { announceNowPlaying() }, weighted())
        c4.addView(actionButton("آخر محطة سمعتها", "تشغيل آخر محطة سمعتها على طول") { playLastStation() }, weighted())
        root.addView(c4)

        setContentView(root)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 71)
        }
    }

    private fun startAndBindService() {
        startService(Intent(this, RadioService::class.java))
        val bindIntent = Intent(this, RadioService::class.java).apply { action = RadioService.ACTION_LOCAL_BIND }
        bindService(bindIntent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun observeServiceState() {
        val srv = radioService ?: return
        scope.launch {
            srv.playbackState.collectLatest { state ->
                if (state.statusMessage != lastStatusMsg) {
                    lastStatusMsg = state.statusMessage
                    statusView.text = state.statusMessage
                }
                btnPlayPause.text = if (state.isPlaying) "إيقاف مؤقت" else "تشغيل"
                btnRecord.text = if (state.isRecording) "إيقاف التسجيل" else "تسجيل"
            }
        }
    }

    // ---------------- الأقسام والقوائم ----------------

    private fun openSection(key: String, title: String) {
        sectionKey = key
        sectionTitle = title
        sectionView.text = title
        searchInput.setText("")
        when {
            key.startsWith("ar:") -> {
                val sec = RadioBrowser.sections.firstOrNull { it.key == key.removePrefix("ar:") }
                if (sec != null) loadDynamic(key, title, sec.queries, forceRefresh = false)
            }
            key.startsWith("cc:") -> {
                val cc = key.removePrefix("cc:")
                loadDynamic(key, title, RadioBrowser.countryQueries(cc), forceRefresh = false)
            }
            else -> showList(announce = true)
        }
    }

    private fun loadDynamic(key: String, title: String, queries: List<String>, forceRefresh: Boolean) {
        scope.launch {
            if (!forceRefresh) {
                val have = dynamicLists[key] ?: RadioBrowser.loadCache(this@RadioActivity, key)
                if (have != null) {
                    dynamicLists[key] = have
                    if (sectionKey == key) showList(announce = true)
                    return@launch
                }
            }
            status("جاري تحميل $title، استنى شوية...")
            val list = RadioBrowser.fetchSection(queries)
            if (list == null) {
                val cached = RadioBrowser.loadCache(this@RadioActivity, key)
                if (cached != null) {
                    dynamicLists[key] = cached
                    if (sectionKey == key) showList(announce = true)
                    status("تعذر التحديث، بعرض القائمة المحفوظة")
                } else {
                    status("تعذر الاتصال بدليل المحطات. اتأكد من النت")
                }
                return@launch
            }
            if (list.isEmpty()) {
                status("مفيش نتايج للقسم ده")
                return@launch
            }
            RadioBrowser.saveCache(this@RadioActivity, key, list)
            dynamicLists[key] = list
            if (sectionKey == key) showList(announce = true)
        }
    }

    private fun loadEgyptDirectory(forceRefresh: Boolean) {
        scope.launch {
            if (!forceRefresh) {
                RadioBrowser.loadCache(this@RadioActivity, RadioBrowser.EGYPT_KEY)?.let {
                    egDirectory = it
                    if (sectionKey == "all") showList(announce = false)
                }
            }
            val fresh = RadioBrowser.fetchSection(listOf(RadioBrowser.EGYPT_QUERY))
            if (fresh != null && fresh.isNotEmpty()) {
                RadioBrowser.saveCache(this@RadioActivity, RadioBrowser.EGYPT_KEY, fresh)
                egDirectory = fresh
                if (sectionKey == "all") showList(announce = false)
            }
        }
    }

    private fun loadTvChannels(forceRefresh: Boolean) {
        val fixed = RadioCatalog.fixedTvChannels
        tvStations = fixed.map { it.toStation() }
        scope.launch {
            val sources = RadioCatalog.dynamicM3uSources.map { it.id to it.url } +
                store.getCustomM3uUrls().mapIndexed { i, u -> "custom_$i" to u }

            fun rebuild() {
                val all = ArrayList<TvChannel>()
                sources.forEach { (id, _) ->
                    val txt = store.getCachedM3u(id)
                    if (txt != null) all.addAll(M3uParser.parse(txt, if (id == "m3u_eg") "EG" else ""))
                }
                tvStations = M3uParser.mergeAndDedupe(fixed, all).map { it.toStation() }
                if (sectionKey.startsWith("tv:") || sectionKey == "fav") showList(announce = false)
            }

            rebuild()
            for ((id, url) in sources) {
                if (!forceRefresh && store.getCachedM3u(id) != null && id.startsWith("m3u_")) continue
                val text = M3uParser.fetchText(url)
                if (text != null) {
                    store.saveCachedM3u(id, text)
                    rebuild()
                }
            }
        }
    }

    private fun TvChannel.toStation(): RadioStation = RadioStation(
        id = id,
        name = name,
        streamUrl = streamUrl,
        fallbackUrl = fallbackUrl?.takeIf { it != streamUrl },
        countryCode = countryCode,
        category = categories.joinToString(",")
    )

    private fun poolRadio(): List<RadioStation> {
        val hidden = store.getHiddenUrls()
        val custom = store.getCustomNames()
        val seenUrls = HashSet<String>()
        val seenNames = HashSet<String>()
        val out = ArrayList<RadioStation>()
        for (st in RadioCatalog.builtinStations + store.getUserStations()) {
            seenUrls.add(st.streamUrl)
            seenNames.add(RadioBrowser.norm(st.name))
            out.add(st)
        }
        for (st in egDirectory) {
            val n = RadioBrowser.norm(st.name)
            if (seenUrls.contains(st.streamUrl) || seenNames.contains(n)) continue
            seenUrls.add(st.streamUrl)
            seenNames.add(n)
            out.add(st)
        }
        return out.filterNot { hidden.contains(it.streamUrl) }.map { it.copy(customName = custom[it.streamUrl]) }
    }

    private fun baseList(): List<RadioStation> {
        val hidden = store.getHiddenUrls()
        val custom = store.getCustomNames()
        fun fix(l: List<RadioStation>) = l.filterNot { hidden.contains(it.streamUrl) }.map { it.copy(customName = custom[it.streamUrl]) }
        return when {
            sectionKey == "masp" -> poolRadio().filter { it.isMaspero }
            sectionKey == "all" -> poolRadio()
            sectionKey == "mine" -> fix(store.getUserStations())
            sectionKey == "fav" -> store.getFavoriteStations().map { it.copy(customName = custom[it.streamUrl]) }
            sectionKey.startsWith("tv:") -> {
                val cat = sectionKey.removePrefix("tv:")
                fix(tvStations.filter { RadioTv.matches(cat, it) })
            }
            sectionKey.startsWith("ar:") || sectionKey.startsWith("cc:") -> fix(dynamicLists[sectionKey].orEmpty())
            else -> emptyList()
        }
    }

    private fun showList(announce: Boolean) {
        val query = RadioBrowser.norm(searchInput.text?.toString()?.trim().orEmpty())
        val base = baseList()
        displayed = if (query.isEmpty()) base else base.filter {
            RadioBrowser.norm(it.displayName()).contains(query) || RadioBrowser.norm(it.name).contains(query)
        }
        val favs = store.getFavoriteStations().map { it.streamUrl }.toSet()
        val dead = store.getDeadUrls()
        val labels = displayed.mapIndexed { idx, st ->
            val fav = if (favs.contains(st.streamUrl)) "، في المفضلة" else ""
            val bad = if (dead.contains(st.streamUrl)) "، لا يعمل حاليًا" else ""
            "${idx + 1}. ${st.displayName()}$fav$bad"
        }
        listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        if (announce) status("$sectionTitle: ${displayed.size} محطة")
    }

    // ---------------- اختيار الأقسام ----------------

    private fun chooseTvCategory() {
        val cats = RadioTv.categories
        AlertDialog.Builder(this)
            .setTitle("القنوات التلفزيونية (صوت فقط)")
            .setItems(cats.map { it.second }.toTypedArray()) { _, i ->
                val key = "tv:" + cats[i].first
                openSection(key, titleFor(key))
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun chooseArabicSection() {
        val secs = RadioBrowser.sections
        AlertDialog.Builder(this)
            .setTitle("إذاعات عربية")
            .setItems(secs.map { it.title }.toTypedArray()) { _, i ->
                val key = "ar:" + secs[i].key
                openSection(key, titleFor(key))
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun chooseCountry() {
        val cs = RadioBrowser.countries
        AlertDialog.Builder(this)
            .setTitle("اختار الدولة")
            .setItems(cs.map { it.second }.toTypedArray()) { _, i ->
                val key = "cc:" + cs[i].first
                openSection(key, titleFor(key))
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    // ---------------- المفضلة والخيارات ----------------

    private fun toggleFavoriteOfSelected() {
        val st = lastSelected
        if (st == null) {
            status("اختر محطة من القائمة أولاً")
            return
        }
        val added = store.toggleFavorite(st)
        status(if (added) "تمت إضافة ${st.displayName()} إلى المفضلة" else "تمت إزالة ${st.displayName()} من المفضلة")
        updateFavoriteLabel()
        if (sectionKey == "fav") showList(announce = false)
    }

    private fun updateFavoriteLabel() {
        val st = lastSelected
        btnFavCurrent.text = if (st != null && store.isFavorite(st.streamUrl)) "إزالة من المفضلة" else "إضافة للمفضلة"
    }

    private fun showStationOptionsDialog(station: RadioStation) {
        val isFav = store.isFavorite(station.streamUrl)
        val items = ArrayList<String>()
        items.add("تشغيل المحطة")
        items.add(if (isFav) "إزالة من المفضلة" else "إضافة إلى المفضلة")
        items.add("إعادة تسمية المحطة")
        items.add("إخفاء المحطة من القائمة")
        if (station.isUserAdded) items.add("حذف المحطة نهائيًا")
        AlertDialog.Builder(this)
            .setTitle(station.displayName())
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    0 -> {
                        val idx = displayed.indexOfFirst { it.streamUrl == station.streamUrl }
                        if (idx >= 0) radioService?.setQueueAndPlay(displayed, idx)
                    }
                    1 -> {
                        val added = store.toggleFavorite(station)
                        status(if (added) "تمت الإضافة للمفضلة" else "تمت الإزالة من المفضلة")
                        updateFavoriteLabel()
                        showList(announce = false)
                    }
                    2 -> showRenameDialog(station)
                    3 -> {
                        store.hideUrl(station.streamUrl)
                        status("تم إخفاء ${station.displayName()}. تقدر تسترجعها من زر المزيد")
                        showList(announce = false)
                    }
                    4 -> {
                        store.removeUserStation(station.streamUrl)
                        status("تم حذف المحطة")
                        showList(announce = false)
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showRenameDialog(station: RadioStation) {
        val input = EditText(this).apply {
            setText(station.displayName())
            contentDescription = "اكتب الاسم الجديد للمحطة"
        }
        AlertDialog.Builder(this)
            .setTitle("إعادة تسمية المحطة")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                store.setCustomName(station.streamUrl, input.text.toString())
                showList(announce = false)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showAddStationDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 8)
        }
        val nameInput = EditText(this).apply {
            hint = "اسم المحطة"
            contentDescription = "اسم المحطة الجديدة"
        }
        val urlInput = EditText(this).apply {
            hint = "رابط البث (http:// أو https://)"
            contentDescription = "رابط البث المباشر للمحطة"
        }
        container.addView(nameInput)
        container.addView(urlInput)
        AlertDialog.Builder(this)
            .setTitle("إضافة محطة يدوية")
            .setView(container)
            .setPositiveButton("إضافة") { _, _ ->
                val name = nameInput.text.toString().trim()
                val url = urlInput.text.toString().trim()
                if (name.isNotEmpty() && (url.startsWith("http://") || url.startsWith("https://"))) {
                    store.addUserStation(name, url)
                    openSection("mine", titleFor("mine"))
                } else {
                    status("أدخل اسماً ورابطاً صحيحاً يبدأ بـ http أو https")
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showMoreDialog() {
        val scanning = scanJob?.isActive == true
        val items = arrayOf(
            "تحديث القسم الحالي من الإنترنت",
            "إضافة قائمة M3U برابط",
            "استعادة كل المحطات المخفية",
            if (scanning) "إيقاف فحص المحطات" else "فحص المحطات اللي مش شغّالة في القسم الحالي"
        )
        AlertDialog.Builder(this)
            .setTitle("المزيد")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> refreshCurrentSection()
                    1 -> showAddM3uDialog()
                    2 -> {
                        store.restoreAllHidden()
                        status("تم استرجاع كل المحطات المخفية")
                        showList(announce = false)
                    }
                    3 -> if (scanning) stopScan() else startScan()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun refreshCurrentSection() {
        val key = sectionKey
        when {
            key.startsWith("ar:") -> RadioBrowser.sections.firstOrNull { it.key == key.removePrefix("ar:") }
                ?.let { loadDynamic(key, sectionTitle, it.queries, forceRefresh = true) }
            key.startsWith("cc:") -> loadDynamic(key, sectionTitle, RadioBrowser.countryQueries(key.removePrefix("cc:")), forceRefresh = true)
            key.startsWith("tv:") -> {
                status("جاري تحديث قوائم القنوات...")
                loadTvChannels(forceRefresh = true)
            }
            key == "all" || key == "masp" -> {
                status("جاري تحديث دليل المحطات المصرية...")
                loadEgyptDirectory(forceRefresh = true)
            }
            else -> status("القسم ده مش محتاج تحديث")
        }
    }

    private fun showAddM3uDialog() {
        val input = EditText(this).apply {
            hint = "رابط قائمة M3U"
            contentDescription = "رابط قائمة القنوات بصيغة M3U"
        }
        AlertDialog.Builder(this)
            .setTitle("إضافة قائمة M3U")
            .setView(input)
            .setPositiveButton("إضافة") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    store.addCustomM3uUrl(url)
                    status("تمت إضافة القائمة، جاري تحميلها...")
                    loadTvChannels(forceRefresh = true)
                } else {
                    status("الرابط لازم يبدأ بـ http أو https")
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showSleepTimerDialog() {
        val labels = arrayOf("15 دقيقة", "30 دقيقة", "45 دقيقة", "60 دقيقة", "90 دقيقة", "إلغاء المؤقت", "وقت مخصص بالدقايق")
        val mins = intArrayOf(15, 30, 45, 60, 90, 0, -1)
        AlertDialog.Builder(this)
            .setTitle("مؤقت النوم")
            .setItems(labels) { _, i ->
                if (mins[i] == -1) showCustomSleepDialog() else radioService?.setSleepTimer(mins[i])
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showCustomSleepDialog() {
        val input = EditText(this).apply {
            hint = "عدد الدقايق"
            contentDescription = "اكتب عدد الدقايق قبل ما الراديو يقف لوحده"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this)
            .setTitle("مؤقت النوم بوقت مخصص")
            .setView(input)
            .setPositiveButton("ضبط") { _, _ ->
                val m = input.text.toString().trim().toIntOrNull()
                if (m == null || m < 1 || m > 720) {
                    status("اكتب رقم من 1 لـ 720 دقيقة")
                } else {
                    radioService?.setSleepTimer(m)
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    // ---------------- إيه اللي شغال؟ وآخر محطة ----------------

    private fun announceNowPlaying() {
        val st = radioService?.playbackState?.value
        if (st == null || st.currentTitle.isBlank() || !(st.isPlaying || st.isPaused)) {
            status("مفيش محطة شغالة دلوقتي")
            return
        }
        status(
            if (st.nowPlaying.isNotBlank()) "${st.currentTitle}: شغال دلوقتي ${st.nowPlaying}"
            else "${st.currentTitle}: الإذاعة دي مش بتبعت اسم البرنامج أو الأغنية"
        )
    }

    private fun playLastStation() {
        val st = store.getLastStation()
        if (st == null) {
            status("لسه ما سمعتش أي محطة")
            return
        }
        lastSelected = st
        val idx = displayed.indexOfFirst { it.streamUrl == st.streamUrl }
        if (idx >= 0) radioService?.setQueueAndPlay(displayed, idx) else radioService?.setQueueAndPlay(listOf(st), 0)
    }

    // ---------------- فحص المحطات ----------------

    private fun startScan() {
        val list = displayed.take(400)
        if (list.isEmpty()) {
            status("مفيش محطات في القسم ده تتفحص")
            return
        }
        status("بدأ فحص ${list.size} محطة، ممكن ياخد دقايق. تقدر توقفه من زر المزيد")
        scanJob = scope.launch {
            val sem = Semaphore(8)
            val done = AtomicInteger(0)
            val ok = AtomicInteger(0)
            val total = list.size
            list.map { st ->
                async {
                    sem.withPermit {
                        val alive = RadioScanner.isAlive(st)
                        if (alive) {
                            store.clearDeadUrl(st.streamUrl)
                            ok.incrementAndGet()
                        } else {
                            store.markDeadUrl(st.streamUrl)
                        }
                        val d = done.incrementAndGet()
                        if (d % 25 == 0 && d < total) status("اتفحص $d من $total")
                    }
                }
            }.awaitAll()
            status("خلص الفحص: ${ok.get()} شغّالة و${total - ok.get()} لا تعمل. اللي لا تعمل اتعلّمت في القائمة")
            showList(announce = false)
        }
    }

    private fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        status("تم إيقاف الفحص")
        showList(announce = false)
    }

    // ---------------- مساعدات ----------------

    private fun status(message: String) {
        statusView.text = message
    }

    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun horizontalRow(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
    }

    private fun weighted(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(4, 4, 4, 4) }

    private fun actionButton(text: String, description: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            contentDescription = description
            setOnClickListener { onClick() }
        }

    override fun onDestroy() {
        scope.cancel()
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        super.onDestroy()
    }
}
