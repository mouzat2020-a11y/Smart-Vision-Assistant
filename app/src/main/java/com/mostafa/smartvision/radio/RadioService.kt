package com.mostafa.smartvision.radio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@androidx.annotation.OptIn(UnstableApi::class)
class RadioService : MediaSessionService() {

    inner class LocalBinder : Binder() {
        fun getService(): RadioService = this@RadioService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private lateinit var store: RadioStore

    private var playlist: List<RadioStation> = RadioCatalog.builtinStations
    private var currentIndex: Int = 0
    private var usingFallback: Boolean = false
    private var reconnectAttempts: Int = 0
    private var resolveJob: Job? = null
    private var sleepRunnable: Runnable? = null
    private var reconnectRunnable: Runnable? = null
    private var lastPlayableUrl: String = ""
    private var bufferWatchdog: Runnable? = null
    private var lastFailReason: String = ""
    private var lastLoadError: String = ""
    // عدّادات تشخيص: إيه اللي اتحمّل فعلًا من البث (بتظهر في رسالة الفشل)
    private var dbgStarted = 0
    private var dbgManifestOk = 0
    private var dbgMediaOk = 0
    private var dbgMediaBytes = 0L
    private var dbgAudioTracks = -1
    private var dbgAudioSelected = -1

    @Volatile private var recActive = false
    @Volatile private var recCancel = false
    @Volatile private var recStopped = false
    @Volatile private var recBytes = 0L
    @Volatile private var recConn: HttpURLConnection? = null
    private var recStartMs = 0L
    private var recTicker: Runnable? = null
    private var recThread: Thread? = null
    private var sleepEndMs = 0L
    private var sleepTicker: Runnable? = null

    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        store = RadioStore(this)
        createNotificationChannel()

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(BROWSER_UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)

        // سيرفرات الجزيرة (getaj.net) بترفض أي طلب مش جاي من موقع الجزيرة، فبنضيف Referer وOrigin ليها بس
        val upstream = DefaultDataSource.Factory(this, http)
        val withHeaders = ResolvingDataSource.Factory(
            upstream,
            ResolvingDataSource.Resolver { spec ->
                val host = spec.uri.host.orEmpty()
                if (host.endsWith("getaj.net")) {
                    spec.withAdditionalHeaders(
                        mapOf("Referer" to "https://www.aljazeera.net/", "Origin" to "https://www.aljazeera.net")
                    )
                } else if (host.contains("dailymotion") || host.contains("dmcdn") || host.contains("maspero")) {
                    // زي إضافة الـ Lua: أول محاولة من غير ترويسات، والمحاولات اللي بعدها بتجرّب Referer مختلف
                    when (reconnectAttempts % 3) {
                        1 -> spec.withAdditionalHeaders(
                            mapOf("Referer" to "https://www.dailymotion.com/", "Origin" to "https://www.dailymotion.com")
                        )
                        2 -> spec.withAdditionalHeaders(
                            mapOf("Referer" to "https://www.maspero.eg/", "Origin" to "https://www.maspero.eg")
                        )
                        else -> spec
                    }
                } else {
                    spec
                }
            }
        )

        // سيرفرات Dailymotion (زي cdndirector) بتتفتح بمصدر مخصوص بيجرّب الاتصال العادي ثم no-SNI زي إضافة الـ Lua
        val routed = DataSource.Factory {
            RoutingDataSource(withHeaders.createDataSource(), DmDataSource { reconnectAttempts })
        }

        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(routed))
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .apply {
                // نعطّل مسار الفيديو تمامًا: القنوات التلفزيونية بتشتغل صوت فقط وبتوفّر نت
                trackSelectionParameters = TrackSelectionParameters.Builder(this@RadioService)
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
            }

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (webMode) return
                val station = playlist.getOrNull(currentIndex)
                val title = station?.displayName().orEmpty()
                when (state) {
                    Player.STATE_BUFFERING -> if (station != null) {
                        updateState(isPlaying = false, isPaused = false, isBuffering = true, msg = connectingMsg(title))
                        if (bufferWatchdog == null) armBufferWatchdog(station)
                    }
                    Player.STATE_READY -> if (station != null) {
                        reconnectAttempts = 0
                        store.clearDeadUrl(station.streamUrl)
                        updateState(
                            isPlaying = exo.playWhenReady,
                            isPaused = !exo.playWhenReady,
                            isBuffering = false,
                            msg = if (exo.playWhenReady) "شغّال الآن: $title" else "إيقاف مؤقت: $title"
                        )
                        updateNotification(title, exo.playWhenReady)
                    }
                    Player.STATE_ENDED -> if (station != null) scheduleReconnect(station)
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (webMode) return
                val station = playlist.getOrNull(currentIndex) ?: return
                if (player?.playbackState != Player.STATE_READY) return
                val title = station.displayName()
                updateState(
                    isPlaying = isPlaying,
                    isPaused = !isPlaying,
                    isBuffering = false,
                    msg = if (isPlaying) "شغّال الآن: $title" else "متوقف مؤقتاً: $title"
                )
                updateNotification(title, isPlaying)
            }

            // اسم الأغنية أو البرنامج لو الإذاعة بتبعته مع البث (ICY / ID3)
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                if (webMode) return
                val station = playlist.getOrNull(currentIndex) ?: return
                val t = mediaMetadata.title?.toString()?.trim().orEmpty()
                val a = mediaMetadata.artist?.toString()?.trim().orEmpty()
                val parts = ArrayList<String>()
                if (t.isNotEmpty() && t != station.displayName() && t != APP_TAG) parts.add(t)
                if (a.isNotEmpty() && a != APP_TAG && a != t) parts.add(a)
                if (parts.isNotEmpty()) updateState(nowPlaying = parts.joinToString(" - "))
            }

            override fun onPlayerError(error: PlaybackException) {
                if (webMode) return
                val station = playlist.getOrNull(currentIndex) ?: return
                cancelBufferWatchdog()
                handleFailure(station, describeError(error))
            }
        })

        // ExoPlayer بيعيد محاولات تحميل البث كتير من غير ما يطلّع خطأ، فبنلتقط أخطاء التحميل ونعرضها
        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadStarted(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData
            ) {
                dbgStarted++
            }

            override fun onLoadCompleted(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData
            ) {
                if (mediaLoadData.dataType == C.DATA_TYPE_MEDIA) {
                    dbgMediaOk++
                    dbgMediaBytes += loadEventInfo.bytesLoaded
                } else {
                    dbgManifestOk++
                }
            }

            override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: Tracks) {
                var total = 0
                var selected = 0
                for (g in tracks.groups) {
                    if (g.type == C.TRACK_TYPE_AUDIO) {
                        total++
                        if (g.isSelected) selected++
                    }
                }
                dbgAudioTracks = total
                dbgAudioSelected = selected
            }

            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean
            ) {
                if (webMode || wasCanceled) return
                val code = (error as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                val host = loadEventInfo.uri.host ?: "السيرفر"
                lastLoadError = (if (code != null) "HTTP $code" else error.javaClass.simpleName) + " من " + host
                val station = playlist.getOrNull(currentIndex) ?: return
                if (_playbackState.value.isBuffering) {
                    updateState(msg = connectingMsg(station.displayName()))
                }
            }
        })

        player = exo
        mediaSession = MediaSession.Builder(this, exo).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    // إشعارنا الخاص هو المستخدم (فيه سابقة/تالية/إيقاف)، فنمنع إشعار Media3 الافتراضي عشان ميتكررش
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        // لا شيء
    }

    override fun onBind(intent: Intent?): IBinder? {
        return if (intent?.action == ACTION_LOCAL_BIND) binder else super.onBind(intent)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> togglePlayPause()
            ACTION_NEXT -> playNext()
            ACTION_PREV -> playPrevious()
            ACTION_STOP -> stopPlayback()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    // ---------------- التشغيل ----------------

    fun setQueueAndPlay(stations: List<RadioStation>, index: Int) {
        if (stations.isEmpty()) return
        playlist = stations
        currentIndex = index.coerceIn(0, stations.lastIndex)
        usingFallback = false
        reconnectAttempts = 0
        resetDiag()
        playStationInternal(playlist[currentIndex], useFallback = false)
    }

    private fun playStationInternal(station: RadioStation, useFallback: Boolean) {
        resolveJob?.cancel()
        cancelReconnect()
        cancelBufferWatchdog()
        resetDbg()
        player?.stop()
        stopWeb()
        val rawUrl = if (useFallback && !station.fallbackUrl.isNullOrBlank()) station.fallbackUrl else station.streamUrl

        store.setLastPlayedUrl(station.streamUrl)
        store.setLastStation(station)
        updateState(
            isPlaying = false,
            isPaused = false,
            isBuffering = true,
            nowPlaying = "",
            playerType = "",
            streamType = "",
            title = station.displayName(),
            url = station.streamUrl,
            msg = "جاري تجهيز البث لـ ${station.displayName()}..."
        )
        startForegroundNotification(station.displayName(), isPlaying = true)

        // الجزيرة: سيرفراتها بتشتغل بس من جوّه صفحة على موقع الجزيرة، فبنشغّلها بمتصفح داخلي زي إضافة الـ Lua
        if (rawUrl.contains("getaj.net", ignoreCase = true)) {
            playViaWebView(station, rawUrl)
            return
        }

        resolveJob = serviceScope.launch {
            val resolved = MasperoStreamResolver.resolvePlayableUrl(rawUrl, applicationContext)
            resolved.onSuccess { playableUrl ->
                val exo = player ?: return@onSuccess
                lastPlayableUrl = playableUrl
                updateState(playerType = "ExoPlayer", streamType = streamTypeOf(playableUrl))
                val itemBuilder = MediaItem.Builder().setUri(playableUrl)
                // روابط HLS من Dailymotion ممكن ما يبقاش في آخرها .m3u8 واضح، فنحدد النوع بنفسنا
                if (playableUrl.lowercase().contains(".m3u8")) itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
                val item = itemBuilder
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(station.displayName())
                            .setArtist(APP_TAG)
                            .build()
                    )
                    .build()
                exo.setMediaItem(item)
                exo.prepare()
                exo.playWhenReady = true
                armBufferWatchdog(station)
            }.onFailure {
                if (!useFallback && !station.fallbackUrl.isNullOrBlank() && station.fallbackUrl != station.streamUrl) {
                    usingFallback = true
                    updateState(isBuffering = true, msg = "بجرب الرابط البديل لـ ${station.displayName()}...")
                    playStationInternal(station, useFallback = true)
                } else {
                    scheduleReconnect(station, it.message?.take(100))
                }
            }
        }
    }

    // رسالة "جاري الاتصال" بتفضل فيها آخر مشكلة وعدد المحاولات، عشان السبب يبان حتى لو الرسالة اتبدّلت بسرعة
    private fun connectingMsg(title: String): String {
        val extra = ArrayList<String>()
        if (reconnectAttempts > 0) extra.add("محاولة $reconnectAttempts")
        if (lastLoadError.isNotBlank()) extra.add("آخر خطأ تحميل: $lastLoadError")
        else if (lastFailReason.isNotBlank()) extra.add("آخر مشكلة: $lastFailReason")
        return "جاري الاتصال بـ $title..." + (if (extra.isEmpty()) "" else " (" + extra.joinToString("، ") + ")")
    }

    private fun resetDiag() {
        lastFailReason = ""
        lastLoadError = ""
    }

    private fun resetDbg() {
        dbgStarted = 0
        dbgManifestOk = 0
        dbgMediaOk = 0
        dbgMediaBytes = 0L
        dbgAudioTracks = -1
        dbgAudioSelected = -1
    }

    // ملخص بالعربي لإيه اللي حصل فعلًا في التحميل، عشان نعرف السبب لو البث فضل واقف
    private fun diagSummary(): String {
        val tr = if (dbgAudioTracks < 0) "المسارات لسه ما اتحددتش" else "مسارات الصوت: $dbgAudioTracks (مختار $dbgAudioSelected)"
        return "قايمة البث اتحمّلت $dbgManifestOk مرة، وملفات الصوت والفيديو اتحمّل منها $dbgMediaOk (${dbgMediaBytes / 1024} ك.ب)، " +
            "وبدأ تحميل $dbgStarted، $tr. الاتصال: ${DmDataSource.lastInfo}. البث: ${MasperoStreamResolver.lastInfo}"
    }

    private fun hostOf(u: String): String =
        try { java.net.URI(u).host ?: "السيرفر" } catch (e: Exception) { "السيرفر" }

    // سبب الفشل بالعربي (بدل الصمت): نوع الخطأ وكود رد السيرفر لو موجود واسم السيرفر
    private fun describeError(e: PlaybackException): String {
        val http = generateSequence(e as Throwable) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()
        val why = when {
            http != null -> "السيرفر رفض الطلب (HTTP ${http.responseCode})"
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "انتهت مهلة الاتصال"
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "فشل الاتصال بالسيرفر"
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> "صيغة البث مش مفهومة"
            e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED -> "تعذّر فك تشفير الصوت"
            else -> e.errorCodeName
        }
        return why + " من " + hostOf(lastPlayableUrl)
    }

    // لو البث فضل يحمّل 30 ثانية من غير ما يطلع صوت، نعتبره فشل ونقول السبب بدل ما يفضل معلّق
    private fun armBufferWatchdog(station: RadioStation) {
        cancelBufferWatchdog()
        val r = Runnable {
            bufferWatchdog = null
            val exo = player ?: return@Runnable
            if (webMode || playlist.getOrNull(currentIndex)?.id != station.id) return@Runnable
            if (exo.playWhenReady && !exo.isPlaying) {
                val why = "التحميل واقف: مفيش صوت بعد 45 ثانية من " + hostOf(lastPlayableUrl) +
                    (if (lastLoadError.isNotBlank()) " ($lastLoadError)" else "") + ". " + diagSummary()
                exo.stop()
                handleFailure(station, why)
            }
        }
        bufferWatchdog = r
        mainHandler.postDelayed(r, 45_000L)
    }

    private fun cancelBufferWatchdog() {
        bufferWatchdog?.let { mainHandler.removeCallbacks(it) }
        bufferWatchdog = null
    }

    private fun handleFailure(station: RadioStation, reason: String? = null) {
        if (playlist.getOrNull(currentIndex)?.id != station.id) return
        if (!usingFallback && !station.fallbackUrl.isNullOrBlank() && station.fallbackUrl != station.streamUrl) {
            usingFallback = true
            updateState(isPlaying = false, isPaused = false, isBuffering = true, msg = "بجرب الرابط البديل لـ ${station.displayName()}...")
            playStationInternal(station, useFallback = true)
        } else {
            scheduleReconnect(station, reason)
        }
    }

    private fun scheduleReconnect(station: RadioStation, reason: String? = null) {
        if (playlist.getOrNull(currentIndex)?.id != station.id) return
        cancelReconnect()
        // الرابط اللي اتحلّ قبل كده ممكن يكون هو سبب الفشل، فنمسحه عشان المحاولة الجاية تحلّه من جديد
        MasperoStreamResolver.forget(station.streamUrl)
        station.fallbackUrl?.let { MasperoStreamResolver.forget(it) }
        if (!reason.isNullOrBlank()) lastFailReason = reason
        if (reconnectAttempts >= MAX_RECONNECTS) {
            store.markDeadUrl(station.streamUrl)
            updateState(
                isPlaying = false, isPaused = false, isBuffering = false,
                msg = "البث توقف بعد عدة محاولات. المحطة اتعلّمت إنها لا تعمل حاليًا." +
                    (if (lastFailReason.isNotBlank()) " آخر سبب: $lastFailReason." else "") +
                    " اضغط تشغيل لإعادة المحاولة"
            )
            return
        }
        reconnectAttempts += 1
        val delays = longArrayOf(2000L, 3000L, 5000L, 8000L, 12000L, 15000L)
        val delayMs = delays[(reconnectAttempts - 1).coerceIn(0, delays.lastIndex)]
        updateState(isPlaying = false, isPaused = false, isBuffering = true, msg = (if (reason != null) "تعذر فتح البث: ${reason.take(420)}. " else "البث انقطع، ") + "جاري إعادة الاتصال ($reconnectAttempts)...")
        val r = Runnable {
            reconnectRunnable = null
            if (playlist.getOrNull(currentIndex)?.id == station.id) {
                usingFallback = false
                playStationInternal(station, useFallback = false)
            }
        }
        reconnectRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelReconnect() {
        reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        reconnectRunnable = null
    }

    /** المحطة اللي شغّالة أو اتشغلت آخر مرة (null لو لسه ما اتشغّلش حاجة) */
    fun currentStation(): RadioStation? =
        if (_playbackState.value.currentUrl.isBlank()) null else playlist.getOrNull(currentIndex)

    fun togglePlayPause() {
        if (webMode) {
            val v = webView ?: return
            val title = playlist.getOrNull(currentIndex)?.displayName().orEmpty()
            if (webPaused) {
                v.evaluateJavascript(WEB_PLAY_JS, null)
                webPaused = false
                updateState(isPlaying = true, isPaused = false, isBuffering = false, msg = "شغّال الآن: $title")
                updateNotification(title, true)
            } else {
                v.evaluateJavascript("(function(){var a=document.getElementById('a');if(a)a.pause();})()", null)
                webPaused = true
                updateState(isPlaying = false, isPaused = true, isBuffering = false, msg = "متوقف مؤقتًا: $title")
                updateNotification(title, false)
            }
            return
        }
        val exo = player ?: return
        if (exo.isPlaying) {
            exo.pause()
        } else if (exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED) {
            reconnectAttempts = 0
            playlist.getOrNull(currentIndex)?.let { playStationInternal(it, usingFallback) }
        } else {
            exo.play()
        }
    }

    fun playNext() {
        if (playlist.isEmpty()) return
        currentIndex = (currentIndex + 1) % playlist.size
        usingFallback = false
        reconnectAttempts = 0
        resetDiag()
        playStationInternal(playlist[currentIndex], useFallback = false)
    }

    fun playPrevious() {
        if (playlist.isEmpty()) return
        currentIndex = if (currentIndex - 1 < 0) playlist.lastIndex else currentIndex - 1
        usingFallback = false
        reconnectAttempts = 0
        resetDiag()
        playStationInternal(playlist[currentIndex], useFallback = false)
    }

    fun stopPlayback() {
        resolveJob?.cancel()
        cancelReconnect()
        cancelBufferWatchdog()
        stopRecording()
        player?.stop()
        stopWeb()
        clearSleep()
        stopForeground(STOP_FOREGROUND_REMOVE)
        updateState(isPlaying = false, isPaused = false, isBuffering = false, isRecording = false, playerType = "", streamType = "", msg = "تم إيقاف الراديو")
        // مفيش حاجة شغالة، فالخدمة تقفل نفسها بدل ما تفضل قاعدة في الخلفية من غير داعي
        stopSelf()
    }

    fun setSleepTimer(minutes: Int) {
        sleepRunnable?.let { mainHandler.removeCallbacks(it) }
        sleepRunnable = null
        stopSleepTicker()
        store.setSleepTimerMinutes(minutes)
        if (minutes <= 0) {
            sleepEndMs = 0L
            updateState(sleepRemainingMin = 0, msg = "تم إلغاء مؤقت النوم")
            return
        }
        sleepEndMs = System.currentTimeMillis() + minutes * 60_000L
        val r = Runnable {
            stopPlayback()
            updateState(msg = "انتهى مؤقت النوم وتوقف البث")
        }
        sleepRunnable = r
        mainHandler.postDelayed(r, minutes * 60_000L)
        startSleepTicker()
        updateState(msg = "سيتوقف البث تلقائيًا بعد $minutes دقيقة")
    }

    /** الوقت المتبقي لمؤقت النوم بالثواني (0 لو مفيش مؤقت) */
    fun getSleepRemainingSec(): Long =
        if (sleepEndMs <= 0L) 0L else maxOf(0L, (sleepEndMs - System.currentTimeMillis()) / 1000L)

    private fun clearSleep() {
        sleepRunnable?.let { mainHandler.removeCallbacks(it) }
        sleepRunnable = null
        stopSleepTicker()
        sleepEndMs = 0L
        updateState(sleepRemainingMin = 0)
    }

    private fun startSleepTicker() {
        stopSleepTicker()
        val r = object : Runnable {
            override fun run() {
                val rem = sleepEndMs - System.currentTimeMillis()
                if (sleepEndMs <= 0L || rem <= 0L) return
                updateState(sleepRemainingMin = ((rem + 59_999L) / 60_000L).toInt())
                mainHandler.postDelayed(this, 30_000L)
            }
        }
        sleepTicker = r
        mainHandler.post(r)
    }

    private fun stopSleepTicker() {
        sleepTicker?.let { mainHandler.removeCallbacks(it) }
        sleepTicker = null
    }

    private fun streamTypeOf(url: String): String {
        val low = url.lowercase()
        return when {
            low.contains(".m3u8") -> "HLS"
            low.contains(".ogg") || low.contains(".opus") -> "OGG"
            low.contains(".aac") -> "AAC"
            low.contains(".mp3") -> "MP3"
            else -> "بث مباشر"
        }
    }

    // ---------------- الجزيرة: تشغيل عن طريق متصفح داخلي (نفس طريقة إضافة الـ Lua) ----------------

    private var webView: WebView? = null
    private var webMode = false
    private var webPaused = false
    private var webStarted = false
    private var webTries = 0
    private var webStall = 0
    private var webLastT = -1.0
    private var webGen = 0
    private var webPoll: Runnable? = null
    private var webWakeLock: PowerManager.WakeLock? = null

    private fun playViaWebView(station: RadioStation, url: String) {
        webMode = true
        webPaused = false
        webStarted = false
        webTries = 0
        webStall = 0
        webLastT = -1.0
        val gen = ++webGen
        updateState(isPlaying = false, isPaused = false, isBuffering = true, playerType = "WebView", streamType = "HLS", msg = "جاري الاتصال بـ ${station.displayName()}...")
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "smartvision:radioweb")
            wl.setReferenceCounted(false)
            wl.acquire(6 * 60 * 60 * 1000L)
            webWakeLock = wl
            val view = WebView(applicationContext)
            webView = view
            val st = view.settings
            st.javaScriptEnabled = true
            st.domStorageEnabled = true
            st.mediaPlaybackRequiresUserGesture = false
            st.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            st.userAgentString = WEB_UA
            st.allowFileAccess = false
            st.allowContentAccess = false
            // بنسمح بس بمكتبة hls.js من cdnjs وبسيرفرات الجزيرة، وأي طلب تاني بيتمنع
            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    val host = request?.url?.host.orEmpty()
                    val ok = host.isEmpty() || host == "cdnjs.cloudflare.com" || host.endsWith("getaj.net") || host.endsWith("aljazeera.net")
                    return if (ok) null else WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
            }
            val safe = url.replace(Regex("[\"'<>\\s\\\\]"), "")
            view.loadDataWithBaseURL("https://www.aljazeera.net/", WEB_HTML.replace("__SRC__", safe), "text/html", "UTF-8", null)
        } catch (e: Exception) {
            stopWeb()
            handleFailure(station)
            return
        }
        val r = Runnable { pollWeb(station, gen) }
        webPoll = r
        mainHandler.postDelayed(r, 1500L)
    }

    private fun pollWeb(station: RadioStation, gen: Int) {
        if (gen != webGen) return
        val view = webView ?: return
        webTries++
        view.evaluateJavascript(WEB_JS) { v ->
            if (gen != webGen) return@evaluateJavascript
            val text = (v ?: "").replace("\"", "")
            val m = Regex("^(.*?)\\|(.)\\|([\\d.]+)\\|(.*)$").find(text)
            if (m != null) {
                val paused = m.groupValues[2] == "P"
                val t = m.groupValues[3].toDoubleOrNull() ?: 0.0
                val h = m.groupValues[4]
                if (h.startsWith("F:")) {
                    webGiveUp(station, h)
                    return@evaluateJavascript
                }
                if (!webStarted) {
                    if (t > 0.5 && !paused) {
                        webStarted = true
                        webStall = 0
                        webLastT = t
                        reconnectAttempts = 0
                        store.clearDeadUrl(station.streamUrl)
                        updateState(isPlaying = true, isPaused = false, isBuffering = false, msg = "شغّال الآن: ${station.displayName()}")
                        updateNotification(station.displayName(), true)
                    }
                } else {
                    if (webPaused) {
                        webStall = 0
                    } else if (t <= webLastT + 0.2) {
                        webStall++
                        if (webStall == 3) {
                            view.evaluateJavascript(WEB_PLAY_JS, null)
                        } else if (webStall >= 6) {
                            webGiveUp(station, "البث وقف")
                            return@evaluateJavascript
                        }
                    } else {
                        webStall = 0
                    }
                    webLastT = t
                }
            }
        }
        if (!webStarted && webTries >= 30) {
            webGiveUp(station, "مفيش صوت بعد 30 ثانية")
            return
        }
        val r = Runnable { pollWeb(station, gen) }
        webPoll = r
        mainHandler.postDelayed(r, if (webStarted) 4000L else 1000L)
    }

    private fun webGiveUp(station: RadioStation, why: String) {
        stopWeb()
        updateState(isPlaying = false, isPaused = false, isBuffering = true, msg = "تعذر تشغيل ${station.displayName()}: $why")
        handleFailure(station)
    }

    private fun stopWeb() {
        webGen++
        webPoll?.let { mainHandler.removeCallbacks(it) }
        webPoll = null
        val v = webView
        webView = null
        webMode = false
        webPaused = false
        webStarted = false
        webTries = 0
        webStall = 0
        webLastT = -1.0
        try {
            webWakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
        }
        webWakeLock = null
        if (v != null) {
            try {
                v.stopLoading()
                v.loadUrl("about:blank")
                v.destroy()
            } catch (e: Exception) {
            }
        }
    }

    // ---------------- التسجيل ----------------

    fun toggleRecording() {
        if (recActive) stopRecording() else startRecording()
    }

    /** إيقاف التسجيل وحفظ الملف */
    private fun stopRecording() {
        if (!recActive) return
        recStopped = true
        recActive = false
        val c = recConn
        if (c != null) {
            // نقفل الاتصال في خيط تاني (مش خيط الشاشة) عشان القراءة توقف فورًا من غير ما نستنى readTimeout
            Thread {
                try {
                    c.disconnect()
                } catch (e: Exception) {
                }
            }.start()
        }
    }

    /** إلغاء التسجيل وحذف الملف المؤقت فورًا */
    fun cancelRecording() {
        if (!recActive) return
        recCancel = true
        stopRecording()
    }

    private fun startRecTicker() {
        stopRecTicker()
        val r = object : Runnable {
            override fun run() {
                if (!recActive) return
                updateState(recSeconds = (System.currentTimeMillis() - recStartMs) / 1000L, recMb = recBytes / 1048576.0)
                mainHandler.postDelayed(this, 1000L)
            }
        }
        recTicker = r
        mainHandler.post(r)
    }

    private fun stopRecTicker() {
        recTicker?.let { mainHandler.removeCallbacks(it) }
        recTicker = null
    }

    private fun startRecording() {
        val station = playlist.getOrNull(currentIndex)
        val url = lastPlayableUrl
        if (webMode) {
            updateState(msg = "التسجيل مش متاح للمحطة دي")
            return
        }
        if (station == null || url.isBlank() || player?.isPlaying != true) {
            updateState(msg = "شغّل محطة الأول وبعدين ابدأ التسجيل")
            return
        }
        val low = url.lowercase()
        if (low.contains(".m3u8")) {
            updateState(msg = "التسجيل غير متاح للقنوات والبث المجزّأ (m3u8). متاح للإذاعات ذات البث المباشر المستمر")
            return
        }
        recActive = true
        recCancel = false
        recStopped = false
        recBytes = 0L
        recStartMs = System.currentTimeMillis()
        updateState(isRecording = true, recSeconds = 0L, recMb = 0.0, msg = "بدأ التسجيل: ${station.displayName()}")
        startRecTicker()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val baseName = station.displayName().replace(Regex("[^\\p{L}\\p{N}]+"), "_").trim('_').take(40).ifBlank { "radio" } + "_" + stamp

        recThread = Thread {
            var error: String? = null
            var savedAs = ""
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                recConn = conn
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", BROWSER_UA)
                conn.setRequestProperty("Icy-MetaData", "0")
                val ctype = (conn.contentType ?: "").lowercase()
                val ext: String
                val mime: String
                when {
                    ctype.contains("ogg") || low.contains(".ogg") -> { ext = "ogg"; mime = "audio/ogg" }
                    ctype.contains("aac") || low.contains(".aac") -> { ext = "aac"; mime = "audio/aac" }
                    else -> { ext = "mp3"; mime = "audio/mpeg" }
                }
                savedAs = "$baseName.$ext"
                val sink = openRecordingSink(savedAs, mime)
                try {
                    conn.inputStream.use { input ->
                        val buf = ByteArray(8192)
                        while (recActive) {
                            val n = input.read(buf)
                            if (n < 0) break
                            sink.out.write(buf, 0, n)
                            recBytes += n
                        }
                    }
                } catch (e: Exception) {
                    if (!recStopped) throw e
                } finally {
                    runCatching { sink.out.flush(); sink.out.close() }
                    if (recCancel) sink.discard() else sink.finish()
                    try {
                        conn.disconnect()
                    } catch (e: Exception) {
                    }
                    recConn = null
                }
            } catch (e: Exception) {
                if (!recStopped) error = e.message ?: "خطأ في الاتصال"
            }
            recActive = false
            val cancelled = recCancel
            val bytes = recBytes
            val mb = String.format(Locale.US, "%.1f", bytes / 1048576.0)
            mainHandler.post {
                stopRecTicker()
                updateState(
                    isRecording = false,
                    recSeconds = 0L,
                    recMb = 0.0,
                    msg = if (cancelled) "اتلغى التسجيل واتحذف الملف"
                    else if (bytes > 0) "تم حفظ التسجيل ($mb ميجابايت) في مجلد Music/RadioRecordings باسم $savedAs"
                    else "فشل التسجيل: ${error ?: "مفيش بيانات وصلت"}"
                )
            }
        }.also { it.start() }
    }

    private class Sink(val out: OutputStream, val finish: () -> Unit, val discard: () -> Unit)

    private fun openRecordingSink(fileName: String, mime: String): Sink {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/RadioRecordings")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("تعذر إنشاء ملف التسجيل")
            val out = contentResolver.openOutputStream(uri) ?: throw IllegalStateException("تعذر فتح ملف التسجيل")
            return Sink(
                out,
                {
                    val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    runCatching { contentResolver.update(uri, done, null, null) }
                },
                { runCatching { contentResolver.delete(uri, null, null) } }
            )
        }
        val dir = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "RadioRecordings").apply { mkdirs() }
        val f = File(dir, fileName)
        return Sink(f.outputStream(), { }, { runCatching { f.delete() } })
    }

    // ---------------- الحالة والإشعار ----------------

    private fun updateState(
        isPlaying: Boolean = _playbackState.value.isPlaying,
        isPaused: Boolean = _playbackState.value.isPaused,
        isBuffering: Boolean = _playbackState.value.isBuffering,
        isRecording: Boolean = _playbackState.value.isRecording,
        nowPlaying: String = _playbackState.value.nowPlaying,
        recSeconds: Long = _playbackState.value.recSeconds,
        recMb: Double = _playbackState.value.recMb,
        sleepRemainingMin: Int = _playbackState.value.sleepRemainingMin,
        playerType: String = _playbackState.value.playerType,
        streamType: String = _playbackState.value.streamType,
        title: String = _playbackState.value.currentTitle,
        url: String = _playbackState.value.currentUrl,
        msg: String = _playbackState.value.statusMessage
    ) {
        _playbackState.value = PlaybackState(
            isPlaying = isPlaying,
            isPaused = isPaused,
            isBuffering = isBuffering,
            isRecording = isRecording,
            nowPlaying = nowPlaying,
            recSeconds = recSeconds,
            recMb = recMb,
            sleepRemainingMin = sleepRemainingMin,
            playerType = playerType,
            streamType = streamType,
            currentTitle = title,
            currentUrl = url,
            statusMessage = msg
        )
    }

    // ---------------- الإشعار ----------------

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "تشغيل الإذاعات والقنوات", NotificationManager.IMPORTANCE_LOW).apply {
                description = "إشعار التحكم في تشغيل الراديو في الخلفية"
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun startForegroundNotification(stationTitle: String, isPlaying: Boolean) {
        runCatching {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(stationTitle, isPlaying),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        }
    }

    private fun updateNotification(stationTitle: String, isPlaying: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(stationTitle, isPlaying))
    }

    private fun buildNotification(stationTitle: String, isPlaying: Boolean) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(stationTitle.ifBlank { "الراديو والقنوات" })
            .setContentText(if (isPlaying) "يعمل في الخلفية (صوت فقط)" else "متوقف مؤقتاً")
            .setContentIntent(openAppIntent())
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_previous, "السابقة", servicePendingIntent(ACTION_PREV, 1))
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "إيقاف مؤقت" else "تشغيل",
                servicePendingIntent(ACTION_TOGGLE, 2)
            )
            .addAction(android.R.drawable.ic_media_next, "التالية", servicePendingIntent(ACTION_NEXT, 3))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "إيقاف", servicePendingIntent(ACTION_STOP, 4))
            .build()

    private fun openAppIntent(): PendingIntent {
        val i = Intent(this, RadioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun servicePendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, RadioService::class.java).apply { this.action = action }
        return PendingIntent.getService(this, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    override fun onDestroy() {
        stopWeb()
        recActive = false
        stopRecTicker()
        stopSleepTicker()
        sleepRunnable?.let { mainHandler.removeCallbacks(it) }
        cancelReconnect()
        serviceScope.cancel()
        mediaSession?.release()
        player?.release()
        mediaSession = null
        player = null
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "smart_vision_radio_channel"
        const val NOTIFICATION_ID = 4076
        const val MAX_RECONNECTS = 15
        private const val APP_TAG = "Smart Vision Assistant"
        private const val WEB_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        private const val WEB_JS =
            "(function(){var a=document.getElementById('a');if(!a)return 'N|P|0|';var e=a.error?('E'+a.error.code):'';return e+'|'+(a.paused?'P':'R')+'|'+(a.currentTime||0)+'|'+(window.__st||'');})()"
        private const val WEB_PLAY_JS =
            "(function(){var a=document.getElementById('a');if(a){var p=a.play();if(p&&p.catch)p.catch(function(){});}})()"
        private const val WEB_HTML = """<html><head><meta charset="utf-8"></head><body>
<audio id="a" autoplay playsinline></audio>
<script src="https://cdnjs.cloudflare.com/ajax/libs/hls.js/1.5.17/hls.min.js"></script>
<script>
var SRC="__SRC__";
var a=document.getElementById('a');
var usedHls=false;
function useHls(){
  usedHls=true;
  try{
    var h=new Hls({lowLatencyMode:false});
    h.on(Hls.Events.ERROR,function(ev,d){ if(d&&d.fatal){ window.__st='F:hls:'+(d.details||d.type||''); } });
    h.on(Hls.Events.MANIFEST_PARSED,function(){ var p=a.play(); if(p&&p.catch)p.catch(function(){}); });
    h.loadSource(SRC);
    h.attachMedia(a);
  }catch(e){ window.__st='F:hlsjs:'+e; }
}
a.addEventListener('error',function(){
  if(!usedHls && window.Hls && Hls.isSupported()){ useHls(); }
  else{ window.__st='F:native:'+(a.error?a.error.code:''); }
});
var cp=a.canPlayType('application/vnd.apple.mpegurl');
if(cp){ a.src=SRC; var p0=a.play(); if(p0&&p0.catch)p0.catch(function(){}); }
else if(window.Hls && Hls.isSupported()){ useHls(); }
else{ a.src=SRC; var p1=a.play(); if(p1&&p1.catch)p1.catch(function(){}); }
</script></body></html>"""
        const val ACTION_LOCAL_BIND = "com.mostafa.smartvision.radio.LOCAL_BIND"
        const val ACTION_TOGGLE = "com.mostafa.smartvision.radio.ACTION_TOGGLE"
        const val ACTION_NEXT = "com.mostafa.smartvision.radio.ACTION_NEXT"
        const val ACTION_PREV = "com.mostafa.smartvision.radio.ACTION_PREV"
        const val ACTION_STOP = "com.mostafa.smartvision.radio.ACTION_STOP"
        private const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
    }
}
