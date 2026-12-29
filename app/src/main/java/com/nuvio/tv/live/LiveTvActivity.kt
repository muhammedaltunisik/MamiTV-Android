package com.nuvio.tv.live

import kotlinx.coroutines.isActive

import com.nuvio.tv.launcher.Section
import android.graphics.Color
import com.nuvio.tv.core.plugin.ProviderFeed
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView
import com.nuvio.tv.launcher.showSectionMenu
import com.nuvio.tv.launcher.SectionColors
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.common.MimeTypes

class LiveTvActivity : ComponentActivity(), Player.Listener {
    private val palette by lazy { SectionColors.read(this) }
    private var sourceIndex = 0
    private var attempt = 0L
    private var audioStarted = false
    private var confirmed = false
    private val eventWindow = androidx.media3.common.Timeline.Window()
    private val audioTimeout = Runnable {
        if (!switching && current == target && !awaitingFrame && !audioStarted && player?.isPlaying == true) {
            Log.w("NuvioLive", "Audio timeout: channel ${store.numbers[current]}, source ${sourceIndex + 1}")
            if (channels[current].urls.size > 1 && prefs.getBoolean("auto", true)) failSource() else {
                message = "Ses başlamadı"
                showInfo()
            }
        }
    }
    private var exhausted = false
    private lateinit var sourceHint: TextView
    private lateinit var panelHint: TextView
    private var tryingOtherFormat = false
    private var awaitingFrame = false
    private var switching = false
    private val sourceFactory = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(6500).setReadTimeoutMs(8000)
    private val sources by lazy { DefaultMediaSourceFactory(sourceFactory) }
    private val watchdog = Runnable {
        if (current == target && !switching && player != null) failSource()
    }
    private val store by lazy { LiveStore(this) }
    private val channels get() = store.visible
    private val prefs get() = store.prefs
    private val cooldown = mutableMapOf<String, Long>()
    private var starIndices = emptyList<Int>()
    private var tried = 0
    private var decoder = "—"
    private var firstFrameMs = 0L
    private var starred = false
    private lateinit var heading: TextView
    private val settings by lazy {
        LiveSettings(this) { key ->
            when (key) {
                "epg", "logos" -> { startGuide(); showInfo() }
                "order", "decoder" -> notifyUser("Canlı TV tekrar açıldığında uygulanacak")
                "cool", "coolMinutes", "source" -> cooldown.clear()
                "audioCheck", "audioWait" -> updateAudioTimeout()
                "history", "historyTime", "recent" -> scheduleHistory()
            }
        }
    }

    private fun initialSource(index: Int): Int {
        store.lockedSource(index)?.let { return it }
        val preferred = preferredSource(index)
        if (!prefs.getBoolean("auto", true) || !prefs.getBoolean("cool", true)) return preferred
        val urls = channels[index].urls
        val now = SystemClock.elapsedRealtime()
        for (offset in urls.indices) {
            val candidate = (preferred + offset) % urls.size
            if ((cooldown[urls[candidate]] ?: 0L) <= now) return candidate
        }
        return preferred
    }

    private fun preferredSource(index: Int): Int {
        store.lockedSource(index)?.let { return it }
        val channel = channels[index]
        val key = "source:${channel.id}"
        if (!prefs.getBoolean("remember", true)) return 0
        val saved = prefs.getString(key, null) ?: return 0
        val position = channel.urls.indexOfFirst { sourceId(it) == saved }
        if (position >= 0) return position
        prefs.edit().remove(key).apply()
        return 0
    }

    private fun cycleSource() {
        val channel = channels[cursor]
        val from = if (cursor == target) sourceIndex else preferredSource(cursor)
        val locked = store.lockedSource(cursor) != null
        if (locked) {
            store.lock(cursor, null)
            notifyUser("Kaynak kilidi kaldırıldı")
        }
        if (channel.urls.size < 2) {
            if (locked && cursor == target) select(cursor, 0, keepPanel = panel.isShown)
            else if (locked && panel.isShown) drawPanel()
            else if (!locked) notifyUser("Tek kaynak")
            return
        }
        val next = (from + 1) % channel.urls.size
        select(cursor, 100, manualSource = next)
    }

    private var temporary = false
    // Only during an explicit search after removing a lock.
    private var failedLock: Int? = null
    private var recovering = false
    private var lockDialog: android.app.Dialog? = null
    private fun protectedSource() = !temporary && store.lockedSource(target) == sourceIndex

    internal fun lockHelp(): String {
        val index = if (panel.isShown) cursor else target
        val channel = channels.getOrNull(index) ?: return "Kanal seçilmedi."
        val locked = store.lockedSource(index)
        val state = when {
            locked == null -> "Kilit yok. Normal kaynak ayarları geçerli."
            index == target && temporary -> "Geçici kaynak ${sourceIndex + 1}. Kilitli kaynak ${locked + 1}."
            else -> "Kaynak ${locked + 1}/${channel.urls.size} kilitli."
        }
        return "${channel.name}   ·   $state"
    }

    private fun toggleLock(index: Int) {
        val position = if (index == target) sourceIndex else preferredSource(index)
        val lock = store.lockedSource(index) == null
        if (lock && channels[index].urls.size < 2) return notifyUser("Tek kaynak")
        store.lock(index, if (lock) position else null)
        if (index == target) {
            temporary = false
            failedLock = null
            cancelRecovery()
            tried = 0
            retries = 0
            handler.removeCallbacks(watchdog)
            handler.removeCallbacks(audioTimeout)
            when {
                switching || exhausted -> select(index, 0, manualSource = position, keepPanel = panel.isShown)
                lock -> {
                    if (awaitingFrame || player?.playbackState == Player.STATE_BUFFERING ||
                        (!audioStarted && prefs.getBoolean("audioCheck", true))) beginRecovery()
                }
                else -> {
                    // Unlock in place: keep a playing stream and restore the normal error timers.
                    if (awaitingFrame) handler.postDelayed(watchdog, prefs.getInt("videoWait", 10) * 1000L)
                    else if (player?.playbackState == Player.STATE_BUFFERING) handler.postDelayed(watchdog, 12000L)
                    updateAudioTimeout()
                }
            }
        }
        notifyUser(if (lock) "Kaynak kilitlendi" else "Kilit kaldırıldı · Normal kaynak ayarları geçerli")
        showInfo()
    }

    // One deadline for the entire outage. Repeated errors and prepare() must not extend it.
    private val retryLocked = Runnable {
        if (recovering && protectedSource() && current == target && player != null) {
            switching = true
            player?.stop()
            play()
        }
    }
    private val lockedDeadline = Runnable {
        if (!recovering || !protectedSource() || current != target || player == null) return@Runnable
        cancelRecovery()
        switching = true
        exhausted = true
        cancelHistory()
        player?.stop()
        message = "Kilitli yayın açılamadı   ·   → Tekrar dene"
        showInfo()
        val canSearch = channels[target].urls.size > 1
        lockDialog = settings.menu(
            if (canSearch) "🔒 Yayın açılmadı. Alternatif aransın mı?" else "Kilitli yayın açılamadı",
            if (canSearch) 3 else 1,
            openedAt = SystemClock.uptimeMillis(),
            label = {
                when (it) {
                    0 -> "Tekrar dene"
                    1 -> "Geçici olarak alternatif ara"
                    else -> "Kilidi kaldır ve alternatif ara"
                }
            }
        ) { choice ->
            if (choice == 0) select(target, 0)
            else {
                val failed = sourceIndex
                temporary = choice == 1
                if (!temporary) store.lock(target, null)
                select(target, 0, manualSource = (failed + 1) % channels[target].urls.size,
                    skipFailedLock = if (temporary) null else failed)
            }
        }
    }

    private fun cancelRecovery() {
        recovering = false
        handler.removeCallbacks(retryLocked)
        handler.removeCallbacks(lockedDeadline)
        lockDialog?.dismiss()
        lockDialog = null
    }

    private fun beginRecovery() {
        if (recovering || exhausted || current != target || !protectedSource()) return
        recovering = true
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(audioTimeout)
        handler.postDelayed(retryLocked, 5000L)
        handler.postDelayed(retryLocked, 12000L)
        handler.postDelayed(lockedDeadline, prefs.getInt("lockWait", 25).coerceIn(15, 60) * 1000L)
    }

    private fun checkRecovery() {
        if (recovering && !switching && !awaitingFrame && player?.isPlaying == true &&
            (audioStarted || !prefs.getBoolean("audioCheck", true))) {
            cancelRecovery()
            message = ""
            showInfo()
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private lateinit var video: PlayerView
    private lateinit var panel: LinearLayout
    private lateinit var info: LinearLayout
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var rows: List<TextView>
    private var current = 0
    private var previous = 0
    private var target = 0
    private var cursor = 0
    private var digits = ""
    private var retries = 0
    private var started = 0L
    private var message = ""
    private val hide = Runnable { info.visibility = View.GONE }
    private val tune = Runnable { play() }
    private val commitNumber = Runnable {
        val index = store.numbers.binarySearch(digits.toIntOrNull() ?: 0)
        digits = ""
        if (index in channels.indices) select(index, 0) else {
            notifyUser("Kanal gizli veya bulunamadı")
            showInfo()
        }
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
        setSingleLine()
    }
    private fun card(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(12).toFloat()
    }
    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = card(palette.panel)
        setPadding(dp(18), dp(14), dp(18), dp(14))
    }
    private fun name(i: Int) = store.numbers[i].toString().padStart(store.ordered.size.toString().length, '0') + "    " + channels[i].name

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (channels.isEmpty()) {
            showSetup()
            return
        }
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            ProviderFeed.refresh(applicationContext, live = true)
        }
        val lastChannel = prefs.getString("channel", null)
        current = channels.indexOfFirst { it.id == lastChannel }.coerceAtLeast(0)
        previous = current
        target = current
        sourceIndex = initialSource(current)
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        video = PlayerView(this).apply {
            useController = false
            setKeepContentOnPlayerReset(false)
            setShutterBackgroundColor(Color.BLACK)
        }
        root.addView(video, -1, -1)
        info = column()
        title = label(24f).apply { setTypeface(typeface, 1) }
        status = label(14f, palette.muted)
        info.addView(title)
        program = label(17f).apply { ellipsize = android.text.TextUtils.TruncateAt.END }
        following = label(14f, palette.muted).apply { ellipsize = android.text.TextUtils.TruncateAt.END }
        progress = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(palette.ring)
        }
        info.addView(program)
        info.addView(progress, -1, dp(9))
        info.addView(following)
        info.addView(status)
        root.addView(info, FrameLayout.LayoutParams(dp(490), -2, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(32), 0, 0, dp(26))
        })
        panel = column()
        heading = label(16f, palette.ring)
        panel.addView(heading, -1, dp(40))
        rows = List(minOf(7, channels.size)) {
            label(15f).apply {
                setSingleLine(false)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(12), 0, 0, 0)
                panel.addView(this, -1, dp(48))
            }
        }
        sourceHint = label(14f, palette.ring)
        panel.addView(sourceHint, -1, dp(30))
        panelHint = label(13f, palette.muted)
        panel.addView(panelHint, -1, dp(36))
        panel.visibility = View.GONE
        root.addView(panel, FrameLayout.LayoutParams(dp(365), -2, Gravity.CENTER_VERTICAL or Gravity.START).apply {
            marginStart = dp(26)
        })
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) {
            if (panel.isShown) closePanel() else finish()
        }
    }

    private fun showSetup() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val box = column()
        box.gravity = Gravity.CENTER
        box.addView(label(24f, palette.ring).apply { text = "MamiTV   /   Canlı TV" })
        val note = label(16f).apply { text = "Kanal listesi yükleniyor…" }
        box.addView(note)
        val retry = android.widget.Button(this).apply { text = "Tekrar dene" }
        fun refresh() {
            if (!retry.isEnabled) return
            retry.isEnabled = false
            note.text = "Kanal listesi yükleniyor…"
            lifecycleScope.launch {
                val ready = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ProviderFeed.refresh(applicationContext, live = true)
                    !ProviderFeed.channels(applicationContext).isNullOrEmpty()
                }
                if (ready) recreate() else {
                    note.text = "Kanal bulunamadı. Depo adresini ve erişim anahtarını kontrol et."
                    retry.isEnabled = true
                }
            }
        }
        box.addView(android.widget.Button(this).apply {
            text = "GitHub kaynaklarını ayarla"
            setOnClickListener { ProviderFeed.settings(this@LiveTvActivity) { refresh() } }
        })
        retry.setOnClickListener { refresh() }
        box.addView(retry)
        box.addView(android.widget.Button(this).apply {
            text = "Bölüm seçimine dön"
            setOnClickListener { finish() }
        })
        setContentView(box)
        refresh()
    }

    override fun onStart() {
        super.onStart()
        if (channels.isEmpty()) return
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(4000, 15000, 600, 1800)
            .setTargetBufferBytes(com.nuvio.tv.core.plugin.TvBudget.liveBufferMb * 1024 * 1024).build()
        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(when (prefs.getInt("decoder", 0)) {
                1 -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                2 -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                else -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            })
            .setEnableDecoderFallback(true)
        val exo = ExoPlayer.Builder(this, renderers).setLoadControl(load).build()
        player = exo
        video.player = exo
        exo.addListener(this)
        exo.addAnalyticsListener(object : AnalyticsListener {
            // A late renderer event from the previous zap must not validate this stream.
            private fun matches(event: AnalyticsListener.EventTime): Boolean {
                if (player !== exo || switching || current != target) return false
                if (event.windowIndex !in 0 until event.timeline.windowCount) return false
                return event.timeline.getWindow(event.windowIndex, eventWindow)
                    .mediaItem.mediaId == attempt.toString()
            }

            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long
            ) {
                if (awaitingFrame && matches(eventTime)) firstFrame()
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                if (!matches(eventTime)) return
                decoder = decoderName
                if (com.nuvio.tv.BuildConfig.DEBUG) {
                    Log.d("NuvioLive", "Audio decoder: $decoderName")
                }
            }

            override fun onAudioPositionAdvancing(
                eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long
            ) {
                if (audioStarted || !matches(eventTime)) return
                audioStarted = true
                if (com.nuvio.tv.BuildConfig.DEBUG) {
                    Log.d("NuvioLive", "Audio playing: channel ${store.numbers[current]}, source ${sourceIndex + 1}")
                }
                confirmPlayback()
            }
        })
        temporary = false
        failedLock = null
        store.lockedSource(target)?.let { sourceIndex = it }
        tried = 0
        retries = 0
        exhausted = false
        play()
        scheduleSleep()
        startGuide()
    }

    override fun onStop() {
        releasePlayback()
        super.onStop()
    }

    // Do not decode video while the film catalogue is doing its first composition.
    internal fun releasePlayback() {
        zapKeys.reset()
        cancelRecovery()
        guideJob?.cancel()
        updateJob?.cancel()
        cancelHistory()
        switching = true
        pressing = false
        handler.removeCallbacksAndMessages(null)
        val exo = player ?: return
        digits = ""
        video.player = null
        exo.removeListener(this)
        exo.release()
        player = null
    }

    private fun play() {
        val exo = player ?: return
        if (current != target) previous = current
        current = target
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(audioTimeout)
        cancelHistory()
        decoder = "—"
        firstFrameMs = 0L
        attempt++
        audioStarted = false
        confirmed = false
        switching = false
        awaitingFrame = true
        started = SystemClock.elapsedRealtime()
        message = "Yayın açılıyor…"
        showInfo()
        val channel = channels[current]
        val url = channel.urls[sourceIndex]
        sourceFactory.setDefaultRequestProperties(channel.headers.getOrNull(sourceIndex).orEmpty())
        val item = MediaItem.Builder().setMediaId(attempt.toString()).setUri(url)
        if (tryingOtherFormat) {
            item.setMimeType(if (url.substringBefore('?').endsWith(".m3u8", true))
                MimeTypes.VIDEO_MP2T else MimeTypes.APPLICATION_M3U8)
        }
        if (protectedSource()) beginRecovery()
        else handler.postDelayed(watchdog, prefs.getInt("videoWait", 10) * 1000L)
        exo.setMediaSource(sources.createMediaSource(item.build()))
        exo.prepare()
        exo.play()
    }

    private fun firstFrame() {
        video.foreground = null
        firstFrameMs = SystemClock.elapsedRealtime() - started
        awaitingFrame = false
        handler.removeCallbacks(watchdog)
        Log.i("NuvioLive", "First frame: ${channels[current].name} ${SystemClock.elapsedRealtime() - started} ms")
        message = ""
        showInfo()
        if (audioStarted) confirmPlayback() else updateAudioTimeout()
        checkRecovery()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) checkRecovery()
        updateAudioTimeout()
        scheduleHistory()
    }

    private fun updateAudioTimeout() {
        handler.removeCallbacks(audioTimeout)
        if (protectedSource()) return
        // Do not charge buffering or paused time against the audio startup grace period.
        if (!switching && !awaitingFrame && !audioStarted && player?.isPlaying == true) {
            if (prefs.getBoolean("audioCheck", true)) {
                handler.postDelayed(audioTimeout, prefs.getInt("audioWait", 10) * 1000L)
            }
        }
    }

    private fun confirmPlayback() {
        checkRecovery()
        if (confirmed || awaitingFrame || !audioStarted) return
        confirmed = true
        failedLock = null
        handler.removeCallbacks(audioTimeout)
        val channel = channels[current]
        val key = "source:${channel.id}"
        val edit = prefs.edit().putString("channel", channel.id)
        cooldown.remove(channel.urls[sourceIndex])
        scheduleHistory()
        if (!temporary && channel.urls.size > 1 && prefs.getBoolean("remember", true)) {
            val id = sourceId(channel.urls[sourceIndex])
            if (prefs.getString(key, null) != id) edit.putString(key, id)
        }
        edit.apply()
        tried = 0
        retries = 0
        if (message.isNotEmpty()) {
            message = ""
            showInfo()
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (current != target || switching || player == null) return
        when (playbackState) {
            Player.STATE_ENDED -> failSource()
            Player.STATE_BUFFERING -> if (!awaitingFrame) {
                if (protectedSource()) {
                    beginRecovery()
                    return
                }
                handler.removeCallbacks(watchdog)
                handler.postDelayed(watchdog, 12000)
            }
            Player.STATE_READY -> if (!awaitingFrame) handler.removeCallbacks(watchdog)
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        if (current != target || switching) return
        Log.w("NuvioLive", "Channel ${store.numbers[current]}, source ${sourceIndex + 1}: ${error.errorCodeName}")
        if (!tryingOtherFormat && error.errorCode in 3001..3004) {
            tryingOtherFormat = true
            switching = true
            handler.removeCallbacks(audioTimeout)
            handler.removeCallbacks(watchdog)
            handler.post(tune)
        } else failSource()
    }

    private fun failSource() {
        if (current != target || switching) return
        if (protectedSource()) {
            beginRecovery()
            switching = true
            cancelHistory()
            player?.stop()
            message = "Kilitli yayına yeniden bağlanılıyor…"
            showInfo()
            return
        }
        switching = true
        handler.removeCallbacks(audioTimeout)
        handler.removeCallbacks(tune)
        handler.removeCallbacks(watchdog)
        tryingOtherFormat = false
        player?.stop()
        cancelHistory()
        val urls = channels[current].urls
        val now = SystemClock.elapsedRealtime()
        val searching = temporary || failedLock != null
        val excluded = if (temporary) store.lockedSource(target) else failedLock
        val auto = searching || prefs.getBoolean("auto", true)
        val cool = prefs.getBoolean("cool", true)
        if (cool) {
            cooldown.entries.removeAll { it.value <= now }
            cooldown[urls[sourceIndex]] = now + prefs.getInt("coolMinutes", 15) * 60000L
        }
        tried = tried or (1 shl sourceIndex)
        val next = if (auto) (1 until urls.size).map { (sourceIndex + it) % urls.size }.firstOrNull {
            it != excluded && (tried and (1 shl it)) == 0 &&
                (searching || !cool || retries > 0 || (cooldown[urls[it]] ?: 0L) <= now)
        } else null
        if (next != null) {
            sourceIndex = next
            message = "Alternatif yayın açılıyor…"
            handler.postDelayed(tune, 150)
        } else if (retries == 0) {
            retries = 1
            tried = 0
            if (auto && !searching) sourceIndex = (sourceIndex + 1) % urls.size
            message = "Yeniden bağlanılıyor…"
            handler.postDelayed(tune, 1200)
        } else {
            exhausted = true
            message = "Yayın açılamadı   ·   → Tekrar dene   ·   OK Kanallar"
        }
        showInfo()
    }

    private fun notifyUser(text: String) {
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()
    }

    private val recordHistory = Runnable {
        if (confirmed && !switching && current == target && player?.isPlaying == true) {
            store.record(channels[current].id)
        }
    }

    private fun cancelHistory() {
        handler.removeCallbacks(recordHistory)
    }

    private fun scheduleHistory() {
        cancelHistory()
        if (!confirmed || switching || player?.isPlaying != true || !prefs.getBoolean("history", true)) return
        handler.postDelayed(recordHistory, prefs.getInt("historyTime", 15) * 1000L)
    }

    private fun recent() {
        if (!prefs.getBoolean("history", true)) return notifyUser("İzleme geçmişi kapalı")
        val indices = prefs.ids("recent").mapNotNull { id ->
            channels.indexOfFirst { it.id == id }.takeIf { it >= 0 && it != target }
        }.take(prefs.getInt("limit", 10))
        if (indices.isEmpty()) return notifyUser("Henüz başka kanal izlenmedi")
        settings.menu("Son izlenenler", indices.size, horizontal = true, label = {
            val index = indices[it]
            "${store.numbers[index]}\n${channels[index].name}"
        }) { select(indices[it], 0) }
    }

    private var sleepUntil = 0L
    private val warnSleep = Runnable { notifyUser("Canlı TV 1 dakika sonra kapanacak") }
    private val endSleep = Runnable {
        if (sleepUntil > 0) {
            releasePlayback()
            finishAffinity()
        }
    }

    private fun scheduleSleep() {
        handler.removeCallbacks(warnSleep)
        handler.removeCallbacks(endSleep)
        if (sleepUntil == 0L) return
        val left = sleepUntil - SystemClock.elapsedRealtime()
        if (left > 60000) handler.postDelayed(warnSleep, left - 60000)
        handler.postDelayed(endSleep, left.coerceAtLeast(0L))
    }

    private fun sleepMenu() {
        val options = listOf(0, 15, 30, 45, 60, 90, 120)
        val left = (sleepUntil - SystemClock.elapsedRealtime() + 59999) / 60000
        val title = "Canlı TV uyku süresi" + if (left > 0) "   ·   $left dk kaldı" else ""
        settings.menu(title, options.size, label = { if (it == 0) "Kapalı" else "${options[it]} dakika" }) {
            sleepUntil = if (it == 0) 0 else SystemClock.elapsedRealtime() + options[it] * 60000L
            scheduleSleep()
            notifyUser(if (it == 0) "Zamanlayıcı kapalı" else "${options[it]} dakika sonra kapanacak")
        }
    }

    private fun technical() {
        val exo = player ?: return
        val v = exo.videoFormat
        val a = exo.audioFormat
        val data = listOf(
            "Görüntü    ${v?.width ?: "—"} × ${v?.height ?: "—"}    ${v?.frameRate?.takeIf { it > 0 } ?: "—"} FPS",
            "Video    ${v?.sampleMimeType ?: "—"}",
            "Ses    ${a?.sampleMimeType ?: "—"}",
            "Ses çözücü    $decoder",
            sourceLabel(target, sourceIndex),
            "İlk görüntü    " + if (firstFrameMs > 0) "$firstFrameMs ms" else "Bekleniyor",
            if (confirmed) "Ses ve görüntü başladı" else "Yayın henüz doğrulanmadı"
        )
        settings.menu(name(target), data.size, label = { data[it] }) {}
    }

    private fun action(code: Int) {
        if (code == 13) {
            toggleLock(if (panel.isShown) cursor else target)
            return
        }
        if (code == 11) {
            toggleStar()
            return
        }
        closePanel()
        when (code) {
            0 -> recent()
            1 -> technical()
            2 -> openPanel(true)
            3 -> openPanel(false)
            4 -> {
                cursor = target
                cycleSource()
            }
            5 -> sleepMenu()
            6 -> select(previous, 0)
            7 -> showSectionMenu(Section.LIVE)
            8 -> settings.show()
            10 -> toolsMenu()
            12 -> settings.help()
        }
    }

    private fun toolsMenu(openedAt: Long = -1000L) {
        val codes = listOf(2, 11, 3, 13, 4, 0, 1, 5, 7, 8, 12)
        settings.menu("Canlı TV", codes.size, openedAt = openedAt, label = {
            when (val code = codes[it]) {
                11 -> if (favorite(if (panel.isShown) cursor else target)) "Favorilerden çıkar" else "Favorilere ekle"
                13 -> if (store.lockedSource(if (panel.isShown) cursor else target) != null)
                    "Kaynak kilidini kaldır" else "Kaynağı kilitle"
                else -> LiveSettings.actions[code]
            }
        }) { action(codes[it]) }
    }

    private fun favorite(i: Int) = channels[i].id in store.favorites

    private fun toggleStar() {
        val id = channels[if (panel.isShown) cursor else target].id
        val added = store.favorites.add(id)
        if (!added) store.favorites.remove(id)
        prefs.edit().putStringSet("stars", store.favorites.toSet()).apply()
        notifyUser(if (added) "Favorilere eklendi" else "Favorilerden çıkarıldı")
        if (!panel.isShown) return
        if (starred) starIndices = channels.indices.filter { favorite(it) }
        if (starred && !added) {
            cursor = step(cursor, 1, true)
            if (!favorite(cursor)) starred = false
        }
        drawPanel()
    }

    private fun step(index: Int, delta: Int, onlyStars: Boolean): Int {
        var next = Math.floorMod(index + delta, channels.size)
        if (!onlyStars || store.favorites.isEmpty()) return next
        repeat(channels.size) {
            if (favorite(next)) return next
            next = Math.floorMod(next + delta, channels.size)
        }
        return next
    }

    private fun openPanel(stars: Boolean) {
        starred = stars
        if (stars) starIndices = channels.indices.filter { favorite(it) }
        cursor = target
        if (stars && !favorite(cursor)) {
            cursor = step(cursor, 1, true)
            if (!favorite(cursor)) {
                starred = false
                notifyUser("Favori eklemek için yayın ekranında OK tuşunu basılı tut")
            }
        }
        drawPanel()
    }

    private var held = false
    private var pressing = false
    private var lastOkUp = -1000L
    private var okDown = 0L

    private val guide by lazy { TvGuide(applicationContext) }
    private var guideJob: kotlinx.coroutines.Job? = null
    private var updateJob: kotlinx.coroutines.Job? = null
    private lateinit var program: TextView
    private lateinit var following: TextView
    private lateinit var progress: android.widget.ProgressBar

    private fun applyLogo(view: TextView, image: android.graphics.Bitmap?) {
        val old = view.compoundDrawables[0] as? android.graphics.drawable.BitmapDrawable
        if (old?.bitmap === image) return
        val icon = image?.let {
            android.graphics.drawable.BitmapDrawable(resources, it).apply {
                val h = dp(24)
                setBounds(0, 0, minOf(dp(48), h * it.width / it.height), h)
            }
        }
        view.compoundDrawablePadding = dp(8)
        view.setCompoundDrawables(icon, null, null, null)
    }

    private fun bindProgram(view: TextView, label: String, live: TvGuide.Show?) {
        val value = if (live == null) label else "$label\n${live.title}"
        if (value.contentEquals(view.text)) return
        view.text = if (live == null) label else android.text.SpannableString(value).apply {
            setSpan(android.text.style.RelativeSizeSpan(.78f), label.length + 1, length, 33)
            setSpan(android.text.style.ForegroundColorSpan(palette.muted), label.length + 1, length, 33)
        }
    }

    private val guideClock by lazy { java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()) }

    private fun bindBanner(schedule: TvGuide.Schedule?, epg: Boolean, logos: Boolean) {
        applyLogo(title, if (logos) schedule?.logo else null)
        val now = System.currentTimeMillis() / 1000
        val live = if (epg) schedule?.current(now) else null
        val next = if (epg) schedule?.programs?.firstOrNull { it.start >= (live?.end ?: now) } else null
        val empty = if (epg) View.INVISIBLE else View.GONE
        program.visibility = if (live != null) View.VISIBLE else empty
        progress.visibility = program.visibility
        following.visibility = if (next != null) View.VISIBLE else empty
        if (live == null && next == null) return
        guideClock.timeZone = java.util.TimeZone.getDefault()
        fun time(t: Long) = guideClock.format(java.util.Date(t * 1000))
        if (live != null) {
            val minutes = (live.end - now + 59) / 60
            val currentText = "${time(live.start)} – ${time(live.end)}   ·   $minutes dk kaldı   ·   ${live.title}"
            if (!currentText.contentEquals(program.text)) program.text = currentText
            progress.progress = ((now - live.start) * 100 / (live.end - live.start)).toInt()
        }
        if (next != null) {
            val nextText = "Sırada   ${time(next.start)}    ${next.title}"
            if (!nextText.contentEquals(following.text)) following.text = nextText
        }
    }

    private fun neighbors(index: Int): List<String> {
        val onlyStars = prefs.getBoolean("favoritesOnly", false)
        var before = index
        var after = index
        return buildList {
            repeat(3) {
                before = step(before, -1, onlyStars)
                after = step(after, 1, onlyStars)
                add(channels[before].name)
                add(channels[after].name)
            }
        }.distinct()
    }

    private suspend fun loadGuide(names: List<String>) {
        if (names.none { guide.cached(it) == null }) return
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { guide.read(names) { isActive } }
        }
    }

    private fun renderGuide() {
        guideJob?.cancel()
        val epg = prefs.getBoolean("epg", true)
        val logos = prefs.getBoolean("logos", true)
        if (panel.isShown) {
            if (!epg && !logos) return
            val views = rows.filter { it.visibility == View.VISIBLE }
            val names = views.map { it.tag as? String ?: return }
            val needsRefresh = names.any { guide.cached(it) == null }
            guideJob = lifecycleScope.launch {
                if (needsRefresh) {
                    loadGuide(names)
                    val now = System.currentTimeMillis() / 1000
                    views.forEachIndexed { i, view ->
                        val schedule = guide.cached(names[i])
                        if (logos) applyLogo(view, schedule?.logo)
                        if (epg) bindProgram(view, view.text.toString().substringBefore('\n'), schedule?.current(now))
                    }
                }
                kotlinx.coroutines.delay(60000)
                if (panel.isShown) drawPanel()
            }
            return
        }
        if (info.visibility != View.VISIBLE) return
        if (digits.isNotEmpty() || (!epg && !logos)) {
            bindBanner(null, epg, logos)
            return
        }
        val index = target
        val name = channels[index].name
        val cached = guide.cached(name)
        bindBanner(cached, epg, logos)
        guideJob = lifecycleScope.launch {
            if (cached == null) {
                loadGuide(listOf(name))
                if (target != index || info.visibility != View.VISIBLE || digits.isNotEmpty()) return@launch
                bindBanner(guide.cached(name), epg, logos)
            }
            // Give the selected channel priority and coalesce rapid zaps.
            kotlinx.coroutines.delay(45)
            if (target != index) return@launch
            loadGuide(neighbors(index))
            while (epg && info.isShown && target == index && digits.isEmpty()) {
                kotlinx.coroutines.delay(60000L - System.currentTimeMillis() % 60000L)
                if (info.isShown && target == index && digits.isEmpty()) {
                    bindBanner(guide.cached(name), epg, logos)
                }
            }
        }
    }

    private fun startGuide() {
        updateJob?.cancel()
        updateJob = lifecycleScope.launch {
            while (true) {
                if (prefs.getBoolean("epg", true) || prefs.getBoolean("logos", true)) {
                    val changed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { ProviderFeed.refreshGuide(applicationContext) }.getOrDefault(false)
                    }
                    if (changed) {
                        guide.invalidate()
                        if (panel.isShown || info.visibility == View.VISIBLE) {
                            renderGuide()
                        } else {
                            guideJob?.cancel()
                            val names = listOf(channels[target].name) + neighbors(target)
                            guideJob = lifecycleScope.launch { loadGuide(names) }
                        }
                    }
                }
                kotlinx.coroutines.delay(3600000L)
            }
        }
    }

    private fun showInfo() {
        handler.removeCallbacks(hide)
        if (panel.isShown) return drawPanel()
        info.visibility = View.VISIBLE
        renderGuide()
        title.text = digits.ifEmpty {
            name(target) + if (store.lockedSource(target) != null) "    " + sourceLabel(target, sourceIndex) else ""
        }
        status.text = when {
            digits.isNotEmpty() -> "Kanal numarası    01 – ${store.ordered.size}"
            current != target -> "Kanal değiştiriliyor…"
            message.isNotEmpty() -> message
            else -> "●  CANLI      ↑ ↓  Kanal değiştir      OK  Kanallar      Uzun OK  Menü"
        }
        if (digits.isEmpty() && current == target && (message.isEmpty() ||
                (!awaitingFrame && !switching))) {
            handler.postDelayed(hide, prefs.getInt("infoTime", 3) * 1000L)
        }
    }

    private fun sourceLabel(index: Int, position: Int): String {
        val lock = store.lockedSource(index)
        val marker = when {
            lock == null -> ""
            position == lock -> "  🔒"
            else -> "  Geçici · 🔒 ${lock + 1}"
        }
        return "Kaynak ${position + 1}/${channels[index].urls.size}$marker"
    }

    private fun drawPanel() {
        info.visibility = View.GONE
        panel.visibility = View.VISIBLE
        val count = channels[cursor].urls.size
        val active = cursor == target
        val position = if (active) sourceIndex else preferredSource(cursor)
        val source = sourceLabel(cursor, position)
        val lockAction = if (store.lockedSource(cursor) == null) "Kilitle" else "Kilidi aç"
        val starAction = if (favorite(cursor)) "★ Çıkar" else "☆ Ekle"
        val favoriteHint = if (prefs.getInt("key${KeyEvent.KEYCODE_PROG_YELLOW}", 11) == 11)
            "Sarı  $starAction" else "Menü  ★"
        panelHint.text = "OK  Seç    Uzun OK  $lockAction    $favoriteHint"
        sourceHint.text = when {
            store.lockedSource(cursor) != null -> "$source   → Kilidi kaldır"
            active && exhausted -> "Açılamadı   ·   OK Tekrar dene"
            prefs.getBoolean("rightPreview", false) -> if (count == 1) "Tek kaynak   ·   → İzle"
                else "${position + 1}/$count   ·   → İzle   ·   Uzun → Kaynak değiştir"
            count == 1 -> "Tek kaynak"
            else -> "Kaynak ${position + 1}/$count    →  Değiştir"
        }
        heading.text = if (starred) "MamiTV    /    FAVORİLER" else "MamiTV    /    CANLI TV"
        val subset = if (starred) starIndices else null
        val size = subset?.size ?: channels.size
        val first = ((subset?.indexOf(cursor) ?: cursor) - 3).coerceIn(0, (size - rows.size).coerceAtLeast(0))
        val now = System.currentTimeMillis() / 1000
        val logos = prefs.getBoolean("logos", true)
        val epg = prefs.getBoolean("epg", true)
        rows.forEachIndexed { offset, row ->
            row.visibility = if (first + offset < size) View.VISIBLE else View.GONE
            if (row.visibility == View.GONE) return@forEachIndexed
            val i = subset?.get(first + offset) ?: (first + offset)
            row.tag = channels[i].name
            val schedule = guide.cached(channels[i].name)
            applyLogo(row, if (logos) schedule?.logo else null)
            val label = (if (favorite(i)) "★  " else "") + name(i) +
                (if (store.lockedSource(i) != null) "  🔒" else "") + if (i == current) "   ●" else ""
            bindProgram(row, label, if (epg) schedule?.current(now) else null)
            if (i != cursor) {
                if (row.background != null) row.background = null
            } else if (row.background == null) {
                row.background = card(palette.focus).apply { setStroke(dp(2), palette.ring) }
            }
        }
        renderGuide()
    }

    private fun closePanel() {
        rightDown = null
        panel.visibility = View.GONE
        showInfo()
    }

    private fun select(
        index: Int, delay: Long, manualSource: Int? = null, keepPanel: Boolean = false,
        skipFailedLock: Int? = null
    ) {
        cancelRecovery()
        failedLock = skipFailedLock
        val destination = Math.floorMod(index, channels.size)
        // Cover the old SurfaceView even during the zap delay, until the matching first frame.
        if (destination != target && video.foreground == null) {
            video.foreground = android.graphics.drawable.ColorDrawable(Color.BLACK)
        }
        if (destination != target || store.lockedSource(destination) == null) temporary = false
        handler.removeCallbacks(commitNumber)
        handler.removeCallbacks(tune)
        handler.removeCallbacks(watchdog)
        switching = true
        handler.removeCallbacks(audioTimeout)
        tryingOtherFormat = false
        digits = ""
        retries = 0
        exhausted = false
        tried = 0
        cancelHistory()
        target = destination
        sourceIndex = manualSource ?: if (temporary) sourceIndex else initialSource(target)
        if (panel.isShown && (keepPanel || manualSource != null)) drawPanel() else closePanel()
        // Collapse repeated presses into one source change without delaying the overlay.
        handler.postDelayed(tune, delay)
    }

    private val zapKeys = ZapKeyGate()
    private var rightDown: Long? = null
    private var rightHeld = false
    private var lastRightUp = -1000L

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            zapKeys.reset()
            rightDown = null
            pressing = false
        }
    }

    // Decide once on release, never preview while a long press is still possible.
    private fun panelRight(event: KeyEvent): Boolean {
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (rightDown != null) {
                    if (event.isLongPress) rightHeld = true
                } else if (event.repeatCount == 0 && event.eventTime - lastRightUp > 175L) {
                    rightDown = event.eventTime
                    rightHeld = false
                }
            }
            KeyEvent.ACTION_UP -> {
                lastRightUp = event.eventTime
                val start = rightDown ?: return true
                rightDown = null
                if (event.isCanceled) return true
                if (rightHeld || event.eventTime - start >= android.view.ViewConfiguration.getLongPressTimeout()) {
                    cycleSource()
                } else if (cursor != target || exhausted) {
                    select(cursor, 0, keepPanel = true)
                }
            }
        }
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (channels.isEmpty()) return super.dispatchKeyEvent(event)
        val key = event.keyCode
        val up = key == KeyEvent.KEYCODE_DPAD_UP
        val down = key == KeyEvent.KEYCODE_DPAD_DOWN
        val zapDelta = when {
            key == KeyEvent.KEYCODE_CHANNEL_UP || (up && !panel.isShown) -> 1
            key == KeyEvent.KEYCODE_CHANNEL_DOWN || (down && !panel.isShown) -> -1
            else -> 0
        }
        if (zapDelta != 0 && event.action == KeyEvent.ACTION_UP) {
            zapKeys.release(zapDelta, event.eventTime)
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && zapDelta == 0) zapKeys.reset()
        if (key == KeyEvent.KEYCODE_DPAD_RIGHT && panel.isShown && store.lockedSource(cursor) == null &&
            prefs.getBoolean("rightPreview", false)) {
            pressing = false
            return panelRight(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            rightDown = null
            lastRightUp = -1000L
        }
        val ok = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER ||
            key == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (ok && event.action == KeyEvent.ACTION_UP) {
            lastOkUp = event.eventTime
            if (!pressing) return true
            pressing = false
            if (event.isCanceled) return true
            // Release before opening a dialog so repeats cannot activate its first item.
            if (held || event.eventTime - okDown >= android.view.ViewConfiguration.getLongPressTimeout()) {
                if (panel.isShown) toggleLock(cursor) else toolsMenu(event.eventTime)
            } else {
                when {
                    !panel.isShown -> openPanel(false)
                    cursor == target && !exhausted -> closePanel()
                    else -> select(cursor, 0)
                }
            }
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        if (ok && (pressing || event.repeatCount > 0)) {
            if (pressing && (event.isLongPress || event.eventTime - okDown >= android.view.ViewConfiguration.getLongPressTimeout())) held = true
            return true
        }
        // Some keyboards deliver auto-repeat as rapid complete down/up pairs.
        if (ok && event.eventTime - lastOkUp in 0L..175L) return true
        if (!ok) lastOkUp = -1000L
        if (event.repeatCount > 0 && !up && !down && key != KeyEvent.KEYCODE_CHANNEL_UP &&
            key != KeyEvent.KEYCODE_CHANNEL_DOWN) return true
        if (!ok && pressing) {
            pressing = false
        }
        val digit = when (key) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> key - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> key - KeyEvent.KEYCODE_NUMPAD_0
            else -> null
        }
        if (digit != null) {
            if (event.repeatCount == 0) {
                handler.removeCallbacks(commitNumber)
                if (digits.length >= 3) digits = ""
                digits += digit.toString()
                closePanel()
                handler.postDelayed(commitNumber, prefs.getInt("digits", 1200).toLong())
            }
            return true
        }
        if (digits.isNotEmpty() && ok) {
            handler.removeCallbacks(commitNumber)
            commitNumber.run()
            return true
        }
        if (digits.isNotEmpty()) {
            handler.removeCallbacks(commitNumber)
            digits = ""
            showInfo()
            if (key == KeyEvent.KEYCODE_BACK) return true
        }
        if (panel.isShown && (up || down)) {
            cursor = step(cursor, if (up) -1 else 1, starred)
            drawPanel()
            return true
        }
        when {
            zapDelta != 0 -> {
                if (!zapKeys.accept(zapDelta, event.eventTime, event.repeatCount > 0)) return true
                val next = step(target, zapDelta, prefs.getBoolean("favoritesOnly", false))
                if (next != target) select(next, 140) else showInfo()
            }
            ok -> {
                pressing = true
                held = false
                okDown = event.eventTime
            }
            key == KeyEvent.KEYCODE_MENU -> toolsMenu()
            panel.isShown && key == KeyEvent.KEYCODE_DPAD_LEFT -> closePanel()
            panel.isShown && key == KeyEvent.KEYCODE_DPAD_RIGHT -> cycleSource()
            exhausted && key == KeyEvent.KEYCODE_DPAD_RIGHT -> select(target, 0)
            else -> {
                val default = LiveSettings.shortcuts[key] ?: return super.dispatchKeyEvent(event)
                action(prefs.getInt("key$key", default))
            }
        }
        return true
    }
}
