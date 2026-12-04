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
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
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
import kotlinx.coroutines.withContext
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
    private lateinit var btnToggleStop: Button
    private lateinit var btnPause: Button
    private lateinit var btnFavCurrent: Button
    private lateinit var btnRecord: Button
    private lateinit var btnSleep: Button
    private lateinit var org: RadioOrg
    private var suppressSearch = false
    private var searchQuery = ""
    private var searchResults: List<RadioStation> = emptyList()

    // مفاتيح الأقسام: masp | all | fav | mine | tv:<cat> | ar:<key> | cc:<CC>
    private var sectionKey = "masp"
    private var sectionTitle = "إذاعات ماسبيرو"
    private var displayed: List<RadioStation> = emptyList()
    private var lastSelected: RadioStation? = null
    private var scanJob: Job? = null
    private var lastStatusMsg = ""
    // آخر محطة وقف عليها قارئ الشاشة في القايمة، وهل القارئ واقف على القايمة دلوقتي
    private var focusedPos = 0
    private var listFocused = false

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
        org = RadioOrg(store)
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
        if (key == "menu:arabic") {
            openSection("masp", titleFor("masp"))
            chooseArabicMenu()
        } else {
            openSection(key, titleFor(key))
        }
    }

    private fun titleFor(key: String): String = when {
        key == "masp" -> "إذاعات ماسبيرو"
        key == "other" -> "المحطات الرقمية والخاصة (الباقي)"
        key == "all" -> "كل المحطات"
        key == "arall" -> "كل الإذاعات العربية اللي اتحملت"
        key == "fav" -> "المفضلة"
        key == "mine" -> "محطات أضفتها أنت"
        key == "hidden" -> "المحطات المخفية"
        key == "search" -> "نتيجة البحث: " + searchQuery
        key.startsWith("tv:") -> "القنوات التلفزيونية، " + RadioTv.title(key.removePrefix("tv:"))
        key.startsWith("ar:") -> RadioBrowser.sections.firstOrNull { it.key == key.removePrefix("ar:") }?.title ?: "إذاعات عربية"
        key.startsWith("cc:") -> "إذاعات " + (RadioBrowser.countries.firstOrNull { it.first == key.removePrefix("cc:") }?.second ?: "")
        else -> "الراديو والقنوات"
    }

    // ---------------- الواجهة ----------------

    private fun buildUi() {
        val root = object : LinearLayout(this) {
            override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
                // لو قارئ الشاشة راح لأي عنصر برة القايمة نعرف إنه سابها
                if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED && child !== listView) listFocused = false
                return super.onRequestSendAccessibilityEvent(child, event)
            }
        }.apply {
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

        // الصف 1: السابقة والتالية
        val r1 = horizontalRow()
        r1.addView(actionButton("المحطة السابقة", "تشغيل المحطة السابقة") { radioService?.playPrevious() }, weighted())
        r1.addView(actionButton("المحطة التالية", "تشغيل المحطة التالية") { radioService?.playNext() }, weighted())
        root.addView(r1)

        // الصف 2: مؤقت النوم والمفضلة وبحث في كل المحطات
        val r2 = horizontalRow()
        btnSleep = actionButton("مؤقت النوم", null) { showSleepTimerDialog() }
        r2.addView(btnSleep, weighted())
        btnFavCurrent = actionButton("إضافة للمفضلة", null) { toggleFavoriteOfSelected() }
        r2.addView(btnFavCurrent, weighted())
        r2.addView(actionButton("بحث في كل المحطات", "بحث بالاسم في كل الأقسام المحمّلة والمحفوظة") { showGlobalSearchDialog() }, weighted())
        root.addView(r2)

        // الصف 3: الأقسام والإذاعات العربية وخيارات أخرى
        val r3 = horizontalRow()
        r3.addView(actionButton("اختيار القسم", "اختيار قسم المحطات: ماسبيرو، الرقمية، كل المحطات، المفضلة، اللي أضفتها") { chooseSection() }, weighted())
        r3.addView(actionButton("الإذاعات العربية", "الإذاعات العربية حسب القسم والدولة والقنوات التلفزيونية صوت فقط") { chooseArabicMenu() }, weighted())
        r3.addView(actionButton("خيارات أخرى", "خيارات أخرى: معلومات المحطة، إضافة محطة، تحديث، فحص المحطات") { showMoreDialog() }, weighted())
        root.addView(r3)

        searchInput = EditText(this).apply {
            hint = "ابحث بالاسم داخل القسم الحالي"
            contentDescription = "مربع البحث بالاسم داخل القسم الحالي"
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (!suppressSearch) showList(announce = false, keepPos = false)
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        root.addView(searchInput, matchWrap())

        listView = object : ListView(this) {
            override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
                if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
                    val pos = getPositionForView(child)
                    if (pos >= 0) {
                        focusedPos = pos
                        listFocused = true
                    }
                }
                return super.onRequestSendAccessibilityEvent(child, event)
            }
        }.apply {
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

        // شريط التحكم الثابت تحت (فوق أزرار الرئيسية والنظرة العامة والرجوع)
        val bar = horizontalRow()
        btnToggleStop = actionButton("تشغيل", null) { onToggleStop() }
        bar.addView(btnToggleStop, weighted())
        btnPause = actionButton("إيقاف مؤقت", null) { onPauseResume() }
        bar.addView(btnPause, weighted())
        btnRecord = actionButton("تسجيل", null) { onRecordClick() }
        bar.addView(btnRecord, weighted())
        root.addView(bar)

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
                val active = state.isPlaying || state.isPaused || state.isBuffering
                btnToggleStop.text = if (active) "إيقاف" else "تشغيل"
                btnPause.text = if (state.isPaused) "استئناف" else "إيقاف مؤقت"
                btnRecord.text = if (state.isRecording) "التسجيل شغّال" else "تسجيل"
                btnSleep.text = if (state.sleepRemainingMin > 0) "مؤقت النوم: باقي " + state.sleepRemainingMin + " د" else "مؤقت النوم"
                updateFavoriteLabel()
            }
        }
    }

    // زر واحد: لو في بث شغّال يوقفه نهائيًا، وإلا يشغّل آخر محطة
    private fun onToggleStop() {
        val st = radioService?.playbackState?.value
        val active = st != null && (st.isPlaying || st.isPaused || st.isBuffering)
        if (active) radioService?.stopPlayback() else startPlayback()
    }

    private fun startPlayback() {
        val st = lastSelected ?: store.getLastStation() ?: displayed.firstOrNull()
        if (st == null) {
            status("اختار محطة الأول")
            return
        }
        lastSelected = st
        val idx = displayed.indexOfFirst { it.streamUrl == st.streamUrl }
        if (idx >= 0) radioService?.setQueueAndPlay(displayed, idx) else radioService?.setQueueAndPlay(listOf(st), 0)
    }

    private fun onPauseResume() {
        val st = radioService?.playbackState?.value
        if (st != null && (st.isPlaying || st.isPaused)) radioService?.togglePlayPause() else status("مفيش بث شغّال دلوقتي")
    }

    private fun mmss(sec: Long): String = String.format(java.util.Locale.US, "%02d:%02d", sec / 60, sec % 60)

    private fun recInfoText(): String {
        val st = radioService?.playbackState?.value
        val sec = st?.recSeconds ?: 0L
        val mb = String.format(java.util.Locale.US, "%.1f", st?.recMb ?: 0.0)
        return "المدة " + mmss(sec) + "، الحجم " + mb + " ميجابايت"
    }

    // لو مفيش تسجيل: يبدأ. ولو شغّال: قايمة فيها (إيقاف وحفظ / إلغاء وحذف) وعداد حي للمدة والحجم
    private fun onRecordClick() {
        val st = radioService?.playbackState?.value
        if (st == null || !st.isRecording) {
            radioService?.toggleRecording()
            return
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("التسجيل شغّال")
            .setMessage(recInfoText())
            .setPositiveButton("إيقاف وحفظ") { _, _ -> radioService?.toggleRecording() }
            .setNegativeButton("إلغاء وحذف التسجيل") { _, _ -> radioService?.cancelRecording() }
            .setNeutralButton("إغلاق", null)
            .create()
        dlg.show()
        val h = Handler(Looper.getMainLooper())
        val tick = object : Runnable {
            override fun run() {
                if (!dlg.isShowing) return
                dlg.setMessage(recInfoText())
                h.postDelayed(this, 1000L)
            }
        }
        h.postDelayed(tick, 1000L)
    }

    private fun openSection(key: String, title: String) {
        sectionKey = key
        sectionTitle = title
        sectionView.text = title
        if (searchInput.text.isNotEmpty()) {
            suppressSearch = true
            searchInput.setText("")
            suppressSearch = false
        }
        when {
            key == "arall" -> {
                scope.launch {
                    loadAllCachedArabic()
                    if (sectionKey == key) showList(announce = true)
                }
            }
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
                dynamicLists[key] = emptyList()
                if (sectionKey == key) showList(announce = false)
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
        // محطات اتنقلت من أقسام تانية (زي الإذاعات العربية) لقسم من الأقسام الأساسية
        for (st in store.getExtraStations()) {
            if (seenUrls.add(st.streamUrl)) out.add(st)
        }
        return out.filterNot { hidden.contains(it.streamUrl) }.map { it.copy(customName = custom[it.streamUrl]) }
    }

    private fun baseList(): List<RadioStation> = applyOrder(sectionKey, listFor(sectionKey))

    // الترتيب اللي المستخدم عمله بالنقل لأعلى وأسفل، والباقي بعده بنفس ترتيبه الأصلي
    private fun applyOrder(key: String, list: List<RadioStation>): List<RadioStation> {
        val order = store.getOrder(key)
        if (order.isEmpty()) return list
        val pos = HashMap<String, Int>()
        order.forEachIndexed { i, u -> pos[u] = i }
        val parts = list.partition { pos.containsKey(it.streamUrl) }
        return parts.first.sortedBy { pos[it.streamUrl] ?: 0 } + parts.second
    }

    private fun listFor(key: String): List<RadioStation> {
        val hidden = store.getHiddenUrls()
        val custom = store.getCustomNames()
        fun fix(l: List<RadioStation>) = l.filterNot { hidden.contains(it.streamUrl) }.map { it.copy(customName = custom[it.streamUrl]) }
        return when {
            key == "masp" || key == "other" || key == "mine" -> {
                val ov = store.getStationOverrides()
                val cs = org.customIds()
                poolRadio().filter { org.secOf(it, ov, cs) == key }
            }
            key == "all" -> poolRadio()
            key == "fav" -> store.getFavoriteStations().map { it.copy(customName = custom[it.streamUrl]) }
            key == "hidden" -> store.getHiddenStations().map { it.copy(customName = custom[it.streamUrl]) }
            key == "search" -> searchResults
            key == "arall" -> fix(allArabicLoaded())
            key.startsWith("tv:") -> {
                val cat = key.removePrefix("tv:")
                fix(tvStations.filter { RadioTv.matches(cat, it) })
            }
            key.startsWith("ar:") || key.startsWith("cc:") -> fix(dynamicLists[key].orEmpty())
            else -> emptyList()
        }
    }

    private fun allArabicLoaded(): List<RadioStation> {
        val seen = HashSet<String>()
        val out = ArrayList<RadioStation>()
        for ((k, v) in dynamicLists) {
            if (!(k.startsWith("ar:") || k.startsWith("cc:"))) continue
            for (st in v) if (seen.add(st.streamUrl)) out.add(st)
        }
        return out
    }

    // قراءة الكاش من القرص على خيط الخلفية (مش على خيط الشاشة)
    private suspend fun loadAllCachedArabic() {
        val keys = RadioBrowser.sections.map { "ar:" + it.key } + RadioBrowser.countries.map { "cc:" + it.first }
        val missing = keys.filter { !dynamicLists.containsKey(it) }
        if (missing.isEmpty()) return
        val loaded = withContext(Dispatchers.IO) {
            missing.mapNotNull { k -> RadioBrowser.loadCache(this@RadioActivity, k)?.let { k to it } }
        }
        for ((k, v) in loaded) dynamicLists[k] = v
    }

    // بحث شامل: كل الأقسام المحمّلة والمحفوظة والقنوات والمفضلة، بتطبيع عربي/إنجليزي موحّد
    private fun showGlobalSearchDialog() {
        val input = EditText(this).apply {
            hint = "اكتب اسم المحطة أو القناة"
            contentDescription = "اكتب اسم المحطة أو القناة للبحث في كل الأقسام"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("بحث في كل المحطات")
            .setView(input)
            .setPositiveButton("بحث") { _, _ -> runGlobalSearch(input.text.toString().trim()) }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun runGlobalSearch(query: String) {
        if (query.isEmpty()) {
            status("اكتب كلمة للبحث")
            return
        }
        scope.launch {
            status("بدوّر عن $query...")
            loadAllCachedArabic()
            val tokens = RadioBrowser.norm(query).split(" ").filter { it.isNotEmpty() }
            val seen = HashSet<String>()
            val found = ArrayList<RadioStation>()
            val sources = ArrayList<RadioStation>()
            sources.addAll(poolRadio())
            sources.addAll(tvStations)
            sources.addAll(store.getFavoriteStations())
            sources.addAll(allArabicLoaded())
            val hidden = store.getHiddenUrls()
            for (st in sources) {
                if (hidden.contains(st.streamUrl)) continue
                val n = RadioBrowser.norm(st.displayName() + " " + st.name)
                if (tokens.all { n.contains(it) } && seen.add(st.streamUrl)) found.add(st)
            }
            searchQuery = query
            searchResults = found
            openSection("search", titleFor("search"))
        }
    }

    // ننقل تركيز قارئ الشاشة لمحطة معينة في القايمة (بعد ما القايمة تتبني)
    private fun focusListItem(pos: Int, delayMs: Long) {
        listView.postDelayed({
            if (displayed.isEmpty()) return@postDelayed
            val p = pos.coerceIn(0, displayed.size - 1)
            val child = listView.getChildAt(p - listView.firstVisiblePosition) ?: return@postDelayed
            child.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }, delayMs)
    }

    private fun showList(announce: Boolean, keepPos: Boolean = true) {
        val keepIdx = listView.firstVisiblePosition
        val keepTop = listView.getChildAt(0)?.top ?: 0
        val wasFocused = listFocused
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
        if (announce) {
            // فتح قسم جديد: أول سحبة لقارئ الشاشة تكون على أول محطة
            focusedPos = 0
            listView.setSelection(0)
            status("$sectionTitle: ${displayed.size} محطة")
            focusListItem(0, 700)
        } else if (keepPos && displayed.isNotEmpty()) {
            // تحديث نفس القايمة (مفضلة، إخفاء...): نرجّع التمرير ومكان قارئ الشاشة زي ما كانوا
            listView.setSelectionFromTop(keepIdx.coerceIn(0, displayed.size - 1), keepTop)
            if (wasFocused) focusListItem(focusedPos, 450)
        }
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

    // اختيار القسم بنفس ترتيب إضافة الـ Lua
    private fun chooseSection() {
        val keys = ArrayList<String>(listOf("masp", "other", "all", "fav", "mine"))
        if (store.getHiddenStations().isNotEmpty()) keys.add("hidden")
        val labels = keys.map { titleFor(it) + " (" + listFor(it).size + ")" }
        AlertDialog.Builder(this)
            .setTitle("اختار القسم")
            .setItems(labels.toTypedArray()) { _, i -> openSection(keys[i], titleFor(keys[i])) }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun chooseArabicMenu() {
        val secs = RadioBrowser.sections
        val labels = ArrayList<String>()
        for (sec in secs) {
            val cnt = dynamicLists["ar:" + sec.key]?.size ?: RadioBrowser.loadCache(this, "ar:" + sec.key)?.size
            labels.add(sec.title + (if (cnt != null) " ($cnt)" else ""))
        }
        val n = secs.size
        labels.add("الإذاعات حسب الدولة")
        labels.add("كل الإذاعات العربية اللي اتحملت")
        labels.add("تحميل كل الدول دفعة واحدة")
        labels.add("القنوات التلفزيونية المصرية (صوت فقط)")
        labels.add("قنوات تلفزيونية عربية بتشتغل صوت بس")
        labels.add("مسح الأقسام المحفوظة وتحميلها من جديد")
        AlertDialog.Builder(this)
            .setTitle("الإذاعات العربية")
            .setItems(labels.toTypedArray()) { _, i ->
                when {
                    i < n -> {
                        val key = "ar:" + secs[i].key
                        openSection(key, titleFor(key))
                    }
                    i == n -> chooseCountry()
                    i == n + 1 -> openSection("arall", titleFor("arall"))
                    i == n + 2 -> downloadAllCountries()
                    i == n + 3 -> openSection("tv:eg", titleFor("tv:eg"))
                    i == n + 4 -> chooseTvCategory()
                    else -> clearArabicCaches()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun downloadAllCountries() {
        scope.launch {
            val cs = RadioBrowser.countries
            var okCount = 0
            var failed = 0
            for ((i, c) in cs.withIndex()) {
                if (i % 5 == 0) status("بحمّل إذاعات الدول (${i + 1} من ${cs.size})...")
                val list = RadioBrowser.fetchSection(RadioBrowser.countryQueries(c.first))
                if (list != null && list.isNotEmpty()) {
                    RadioBrowser.saveCache(this@RadioActivity, "cc:" + c.first, list)
                    dynamicLists["cc:" + c.first] = list
                    okCount++
                } else {
                    failed++
                }
            }
            status("خلص التحميل: $okCount دولة اتحملت" + (if (failed > 0) "، و$failed مش اتحملت" else ""))
            if (sectionKey == "arall") showList(announce = false)
        }
    }

    private fun clearArabicCaches() {
        val keys = RadioBrowser.sections.map { "ar:" + it.key } + RadioBrowser.countries.map { "cc:" + it.first } + RadioBrowser.EGYPT_KEY
        for (k in keys) {
            RadioBrowser.deleteCache(this, k)
            dynamicLists.remove(k)
        }
        egDirectory = emptyList()
        status("اتمسحت الأقسام المحفوظة. هتتحمل من جديد لما تفتح أي قسم")
        showList(announce = false)
        loadEgyptDirectory(forceRefresh = true)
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

    private fun favTarget(): RadioStation? = radioService?.currentStation() ?: lastSelected

    private fun toggleFavoriteOfSelected() {
        val st = favTarget()
        if (st == null) {
            status("اختار محطة الأول")
            return
        }
        val added = store.toggleFavorite(st)
        status(if (added) "تمت إضافة ${st.displayName()} إلى المفضلة" else "تمت إزالة ${st.displayName()} من المفضلة")
        updateFavoriteLabel()
        if (sectionKey == "fav") showList(announce = false)
    }

    private fun updateFavoriteLabel() {
        val st = favTarget()
        btnFavCurrent.text = if (st != null && store.isFavorite(st.streamUrl)) "إزالة من المفضلة" else "إضافة للمفضلة"
    }

    // كل خيارات الضغط المطول على المحطة (منقولة من إضافة الـ Lua)
    private fun streamInfoParts(station: RadioStation): List<String> {
        val parts = ArrayList<String>()
        if (station.bitrateKbps > 0) parts.add("الجودة " + station.bitrateKbps + " كيلوبت")
        val cur = radioService?.currentStation()
        val ps = radioService?.playbackState?.value
        if (cur != null && ps != null && cur.streamUrl == station.streamUrl) {
            if (ps.streamType.isNotBlank()) parts.add("نوع البث " + ps.streamType)
            if (ps.playerType.isNotBlank()) parts.add("المشغّل " + ps.playerType)
            if (ps.nowPlaying.isNotBlank()) parts.add("شغال دلوقتي " + ps.nowPlaying)
        }
        return parts
    }

    // كل خيارات الضغط المطول على المحطة (منقولة من إضافة الـ Lua)
    private fun showStationOptionsDialog(station: RadioStation) {
        val items = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        fun add(label: String, fn: () -> Unit) {
            items.add(label)
            acts.add(fn)
        }
        val name = station.displayName()
        val isFav = store.isFavorite(station.streamUrl)
        val canOrder = searchInput.text.isNullOrBlank() && sectionKey != "search" && sectionKey != "hidden"
        val baseIdx = baseList().indexOfFirst { it.streamUrl == station.streamUrl }
        val total = baseList().size
        val overrides = store.getStationOverrides()

        add("تشغيل") {
            val idx = displayed.indexOfFirst { it.streamUrl == station.streamUrl }
            if (idx >= 0) radioService?.setQueueAndPlay(displayed, idx) else radioService?.setQueueAndPlay(listOf(station), 0)
        }
        add(if (isFav) "إزالة من المفضلة" else "إضافة إلى المفضلة") {
            val added = store.toggleFavorite(station)
            status(if (added) "اتضافت للمفضلة: $name" else "اتشالت من المفضلة: $name")
            updateFavoriteLabel()
            showList(announce = false)
        }
        if (canOrder && baseIdx >= 0) {
            add("نقل لأعلى") { moveStation(station, baseIdx - 1) }
            add("نقل لأسفل") { moveStation(station, baseIdx + 1) }
            add("نقل إلى أول القائمة") { moveStation(station, 0) }
            add("نقل إلى آخر القائمة") { moveStation(station, total - 1) }
            add("نقل إلى رقم معيّن") { askPositionDialog(station, total) }
        }
        add("نقل إلى قسم آخر") { chooseTargetSection(station) }
        if (overrides.containsKey(station.streamUrl)) {
            add("إرجاعها لقسمها الأصلي") {
                store.setStationOverride(station.streamUrl, null)
                status("رجعت لقسمها الأصلي: $name")
                showList(announce = false)
            }
        }
        add("إعادة تسمية المحطة") { showRenameDialog(station) }
        if (store.getCustomNames().containsKey(station.streamUrl)) {
            add("إرجاع الاسم الأصلي") {
                store.setCustomName(station.streamUrl, null)
                status("رجع الاسم الأصلي: " + station.name)
                showList(announce = false)
            }
        }
        if (sectionKey == "hidden") {
            add("إظهار المحطة") {
                store.unhide(station.streamUrl)
                status("رجعت المحطة للقوائم: $name")
                showList(announce = false)
            }
        } else if (sectionKey != "fav") {
            add("إخفاء المحطة من القوائم") {
                store.hideStation(station)
                status("اتخفت: $name. بترجّعها من قسم المحطات المخفية")
                showList(announce = false)
            }
        }
        if (station.isUserAdded) {
            add("حذف المحطة نهائيًا") {
                confirmDialog("تأكيد حذف $name", "نعم، احذفها") {
                    store.removeUserStation(station.streamUrl)
                    store.setCustomName(station.streamUrl, null)
                    if (store.isFavorite(station.streamUrl)) store.toggleFavorite(station)
                    status("اتحذفت: $name")
                    showList(announce = false)
                }
            }
        } else {
            add("حذف المحطة (مش شغّالة)") {
                confirmDialog("تأكيد حذف $name", "نعم، احذفها") {
                    store.hideStation(station)
                    if (store.isFavorite(station.streamUrl)) store.toggleFavorite(station)
                    status("اتحذفت: $name. لو حبيت ترجعها: قسم المحطات المخفية")
                    showList(announce = false)
                }
            }
        }
        add("معلومات المحطة") {
            val parts = ArrayList<String>()
            parts.add(name)
            if (store.getCustomNames().containsKey(station.streamUrl)) parts.add("الاسم الأصلي: " + station.name)
            if (baseIdx >= 0) parts.add("ترتيبها " + (baseIdx + 1) + " من " + total)
            parts.add("القسم: " + sectionTitle)
            parts.addAll(streamInfoParts(station))
            if (station.isMaspero) parts.add("من إذاعات ماسبيرو")
            if (isFav) parts.add("في المفضلة")
            status(parts.joinToString("، "))
        }
        add("نسخ رابط البث") {
            val ok = runCatching {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("station", station.streamUrl))
            }.isSuccess
            status(if (ok) "اتنسخ رابط البث" else "معرفتش أنسخ الرابط")
        }
        add("مشاركة رابط المحطة") {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, name)
                putExtra(Intent.EXTRA_TEXT, name + "\n" + station.streamUrl)
            }
            runCatching { startActivity(Intent.createChooser(send, "مشاركة رابط المحطة")) }
        }
        add("فحص اتصال المحطة") {
            status("بفحص $name...")
            scope.launch {
                val ok = RadioScanner.isAlive(station, applicationContext)
                status(if (ok) "$name: الاتصال شغّال" else "$name: المحطة مش بترد دلوقتي")
            }
        }

        AlertDialog.Builder(this)
            .setTitle("خيارات: $name")
            .setItems(items.toTypedArray()) { _, i -> acts[i]() }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    // نقل محطة لقسم تاني من الأقسام الأساسية (ماسبيرو، الرقمية والخاصة، اللي أضفتها أنت)
    private fun chooseTargetSection(station: RadioStation) {
        val current = org.secOf(station)
        val targets = listOf("masp", "other", "mine").filter { it != current }
        val labels = targets.map { org.sectionName(it) }
        AlertDialog.Builder(this)
            .setTitle("انقل " + station.displayName() + " إلى")
            .setItems(labels.toTypedArray()) { _, i ->
                org.moveToSection(station, targets[i])
                status("اتنقلت " + station.displayName() + " إلى " + labels[i])
                showList(announce = false)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun confirmDialog(title: String, yes: String, onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun moveStation(st: RadioStation, target: Int) {
        val urls = baseList().map { it.streamUrl }.toMutableList()
        val from = urls.indexOf(st.streamUrl)
        if (from < 0) return
        if (target < 0) {
            status("المحطة في أول القائمة بالفعل")
            return
        }
        if (target > urls.lastIndex) {
            status("المحطة في آخر القائمة بالفعل")
            return
        }
        if (target == from) {
            status("المحطة في المكان ده بالفعل")
            return
        }
        val u = urls.removeAt(from)
        urls.add(target, u)
        store.setOrder(sectionKey, urls)
        showList(announce = false)
        status(st.displayName() + " بقت رقم " + (target + 1) + " من " + urls.size)
    }

    private fun askPositionDialog(st: RadioStation, total: Int) {
        val input = EditText(this).apply {
            hint = "رقم من 1 إلى $total"
            contentDescription = "اكتب رقم المكان الجديد من 1 إلى $total"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this)
            .setTitle("نقل إلى رقم معيّن")
            .setView(input)
            .setPositiveButton("نقل") { _, _ ->
                val n = input.text.toString().trim().toIntOrNull()
                if (n == null || n < 1 || n > total) status("الرقم لازم يكون من 1 إلى $total") else moveStation(st, n - 1)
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
        val recording = radioService?.playbackState?.value?.isRecording == true
        val items = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        fun add(label: String, fn: () -> Unit) {
            items.add(label)
            acts.add(fn)
        }
        add("خيارات المحطة المحددة (زي الضغط المطول)") {
            val st = lastSelected ?: radioService?.currentStation()
            if (st == null) status("اختار محطة من القائمة الأول") else showStationOptionsDialog(st)
        }
        add("معلومات المحطة الحالية") { showStationInfo() }
        add("بحث في كل المحطات") { showGlobalSearchDialog() }
        add("إضافة محطة يدويًا") { showAddStationDialog() }
        add("حذف محطة من اللي أضفتها") { showDeleteUserStationDialog() }
        add("تحديث القسم الحالي من الإنترنت") { refreshCurrentSection() }
        add("إضافة قائمة M3U برابط") { showAddM3uDialog() }
        add(if (scanning) "إيقاف فحص المحطات" else "فحص المحطات اللي مش شغّالة في القسم الحالي") {
            if (scanning) stopScan() else startScan()
        }
        add("إرجاع المحطات المخفية (" + store.getHiddenUrls().size + ")") {
            store.restoreAllHidden()
            status("تم استرجاع كل المحطات المخفية")
            showList(announce = false)
        }
        add("إيه اللي شغال؟") { announceNowPlaying() }
        add("آخر محطة سمعتها") { playLastStation() }
        if (recording) add("إلغاء التسجيل وحذف الملف") { radioService?.cancelRecording() }
        AlertDialog.Builder(this)
            .setTitle("خيارات أخرى")
            .setItems(items.toTypedArray()) { _, i -> acts[i]() }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showStationInfo() {
        val st = radioService?.currentStation() ?: lastSelected
        if (st == null) {
            status("مفيش محطة شغّالة")
            return
        }
        val parts = ArrayList<String>()
        parts.add(st.displayName())
        parts.addAll(streamInfoParts(st))
        if (st.homepage.isNotBlank()) parts.add("الموقع " + st.homepage)
        if (st.isMaspero) parts.add("من إذاعات ماسبيرو")
        status(parts.joinToString("، "))
    }

    private fun showDeleteUserStationDialog() {
        val mine = store.getUserStations()
        if (mine.isEmpty()) {
            status("مفيش محطات مضافة منك")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("اختار المحطة اللي هتتحذف")
            .setItems(mine.map { it.name }.toTypedArray()) { _, i ->
                store.removeUserStation(mine[i].streamUrl)
                status("اتحذفت: " + mine[i].name)
                showList(announce = false)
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
        val rem = radioService?.getSleepRemainingSec() ?: 0L
        val labels = arrayOf("15 دقيقة", "30 دقيقة", "45 دقيقة", "60 دقيقة", "90 دقيقة", "إلغاء المؤقت", "وقت مخصص بالدقايق")
        val mins = intArrayOf(15, 30, 45, 60, 90, 0, -1)
        AlertDialog.Builder(this)
            .setTitle(if (rem > 0) "مؤقت النوم: باقي " + mmss(rem) + " (اختار مدة جديدة أو الغيه)" else "مؤقت النوم")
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
                        val alive = RadioScanner.isAlive(st, applicationContext)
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

    private fun actionButton(text: String, description: String?, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            if (description != null) contentDescription = description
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
