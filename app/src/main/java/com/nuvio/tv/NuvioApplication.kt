package com.nuvio.tv

import com.nuvio.tv.ui.theme.TvMotion
import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.StrictMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.NetworkFetcher
import coil3.network.okhttp.asNetworkClient
import com.nuvio.tv.core.image.CollectionCoverNetworkClient
import com.nuvio.tv.core.image.CustomPosterFallbackInterceptor
import com.nuvio.tv.core.image.HardwareBitmapSettingInterceptor
import com.nuvio.tv.core.image.AdaptiveArtworkCache
import coil3.memory.MemoryCache
import com.nuvio.tv.core.image.TvImageBudget
import coil3.gif.GifDecoder
import coil3.gif.AnimatedImageDecoder
import coil3.svg.SvgDecoder
import coil3.request.crossfade
import coil3.request.allowHardware
import coil3.request.allowRgb565
import coil3.bitmapFactoryMaxParallelism

import com.nuvio.tv.core.diagnostics.SentryInitializer
import com.nuvio.tv.core.image.StaleWhileRevalidateCacheStrategy
import com.nuvio.tv.core.runtime.PluginRuntimeHooks
import com.nuvio.tv.core.sync.androidtv.AndroidTvChannelSyncService
import com.nuvio.tv.core.network.IPv4FirstDns
import com.nuvio.tv.core.network.NoDelaySocketFactory
import com.nuvio.tv.core.network.imageConnectivityChecker
import com.nuvio.tv.data.local.ImagePerformancePreferences
import com.nuvio.tv.data.local.SentrySettingsDataStore
import com.nuvio.tv.data.mediaserver.ServerUserStateProjection
import com.nuvio.tv.data.mediaserver.plex.PlexArtworkInterceptor
import com.nuvio.tv.data.mediaserver.plex.PlexArtworkSigner
import com.nuvio.tv.data.mediaserver.silo.SiloArtworkInterceptor
import com.nuvio.tv.data.mediaserver.silo.SiloArtworkRefresher
import com.nuvio.tv.data.repository.LibraryStatusAutomation
import com.nuvio.tv.data.simkl.SimklAnimeIdPreferenceHolder
import com.nuvio.tv.ui.screens.home.HomeCatalogPrefetcher
import com.nuvio.tv.ui.screens.settings.MemoryBudget
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltAndroidApp
@dagger.hilt.android.migration.CustomInject
class NuvioApplication : Application(), SingletonImageLoader.Factory {

    @Inject lateinit var androidTvChannelSyncService: Lazy<AndroidTvChannelSyncService>
    @Inject lateinit var sentrySettingsDataStore: Lazy<SentrySettingsDataStore>
    @Inject lateinit var imagePerformancePreferences: Lazy<ImagePerformancePreferences>
    @Inject lateinit var simklAnimeIdPreferenceHolder: Lazy<SimklAnimeIdPreferenceHolder>
    @Inject lateinit var serverUserStateProjection: Lazy<ServerUserStateProjection>
    @Inject lateinit var libraryStatusAutomation: Lazy<LibraryStatusAutomation>
    @Inject lateinit var plexArtworkSigner: Lazy<PlexArtworkSigner>
    @Inject lateinit var siloArtworkRefresher: Lazy<SiloArtworkRefresher>
    @Inject lateinit var homeCatalogPrefetcher: Lazy<HomeCatalogPrefetcher>

    private val appStartupScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    private val artworkDisk by lazy { AdaptiveArtworkCache(cacheDir) }

    internal suspend fun maintainArtwork() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        try {
            for (attempt in 0..3) {
                if (attempt > 0) kotlinx.coroutines.delay(1000L)
                if (artworkDisk.maintain()) break
            }
        } catch (error: java.io.IOException) {
            android.util.Log.w("ArtworkCache", "Maintenance deferred", error)
        }
    }
    @Volatile private var artworkCache: MemoryCache? = null
    private var eagerHomeJob: kotlinx.coroutines.Job? = null
    private var trimJob: kotlinx.coroutines.Job? = null
    private var visibleActivities = 0

    private fun trimArtwork(limitMiB: Long) {
        val cache = artworkCache ?: return
        val limit = limitMiB * TvImageBudget.MIB
        if (cache.size > limit) cache.trimToSize(limit)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when (level) {
            // UI_HIDDEN is a visibility event, not a low-memory signal.
            10 -> trimArtwork(12)
            15 -> trimArtwork(4)
            in 40..59 -> trimArtwork(6)
            in 60..Int.MAX_VALUE -> trimArtwork(0)
        }
    }
    private val deferredServicesStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    fun startDeferredServices() {
        if (!deferredServicesStarted.compareAndSet(false, true)) return
        appStartupScope.launch {
            androidTvChannelSyncService.get().start()
        }
        appStartupScope.launch {
            libraryStatusAutomation.get().start()
        }
    }

    companion object {
        /**
         * Shared cookie jar for CloudStream extension HTTP requests.
         * Accessible so the player's OkHttpClient can share cookies
         * obtained during scraping (e.g., session tokens needed for playback).
         */
        val extensionCookieJar: CookieJar = object : CookieJar {
            private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                val hostCookies = store[url.host] ?: return emptyList()
                synchronized(hostCookies) {
                    return hostCookies.filter { cookie ->
                        cookie.expiresAt > System.currentTimeMillis()
                    }
                }
            }

            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                val hostCookies = store.getOrPut(url.host) { mutableListOf() }
                synchronized(hostCookies) {
                    cookies.forEach { newCookie ->
                        hostCookies.removeAll { it.name == newCookie.name }
                        hostCookies.add(newCookie)
                    }
                }
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate() {
        // Only the primary process needs the Hilt graph.
        val process = if (android.os.Build.VERSION.SDK_INT >= 28) Application.getProcessName()
            else runCatching { java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000') }.getOrNull()
        if (process == "$packageName:quick_switch") {
            super.onCreate()
            return
        }
        // Configure the TV budgets before injecting the primary process.
        com.nuvio.tv.core.plugin.TvBudget.configure(this)
        TvMotion.load(this)
        MemoryBudget.init(this)
        super.onCreate()
        dagger.hilt.android.migration.CustomInjection.inject(this)
        simklAnimeIdPreferenceHolder.get()
        if (BuildConfig.USENET_ENGINE) {
            registerActivityLifecycleCallbacks(com.nuvio.tv.core.usenet.UsenetAppLifecycle())
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity is MainActivity && activity.intent?.launchTarget(savedInstanceState != null) != LaunchTarget.STARTUP) {
                    appStartupScope.launch { serverUserStateProjection.get().start() }
                }
            }
            override fun onActivityStarted(activity: Activity) {
                if (activity is MainActivity && eagerHomeJob?.isActive != true) {
                    eagerHomeJob = appStartupScope.launch { homeCatalogPrefetcher.get().startIfNeeded() }
                }
                visibleActivities++
                trimJob?.cancel()
                if (activity is com.nuvio.tv.live.LiveTvActivity) {
                    trimJob = appStartupScope.launch {
                        kotlinx.coroutines.delay(1500)
                        trimArtwork(if (com.nuvio.tv.core.plugin.TvBudget.compact) 8 else 16)
                    }
                }
            }
            override fun onActivityResumed(activity: Activity) {
                com.nuvio.tv.quick.QuickBridge.sync(activity)
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                if (activity is MainActivity) {
                    eagerHomeJob?.cancel()
                    eagerHomeJob = null
                }
                visibleActivities--
                if (visibleActivities == 0) {
                    trimJob?.cancel()
                    trimJob = appStartupScope.launch {
                        kotlinx.coroutines.delay(5000)
                        trimArtwork(if (com.nuvio.tv.core.plugin.TvBudget.compact) 6 else 12)
                    }
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        SentryInitializer.start(this, sentrySettingsDataStore.get())
        PluginRuntimeHooks.onApplicationCreate(this)
        // Load locale synchronously so it's available before Activity.attachBaseContext.
        // SharedPreferences reads are fast (cached in memory after first access).
        val tag = getSharedPreferences("app_locale", Context.MODE_PRIVATE)
            .getString("locale_tag", null)
        LocaleCache.localeTag = tag?.takeIf { it.isEmpty() || it == "tr" || it == "en" } ?: "tr"
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun newImageLoader(context: android.content.Context): ImageLoader {
        val imageOkHttpClient by lazy {
            val imageDispatcher = okhttp3.Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 16
            }
            OkHttpClient.Builder()
                .dispatcher(imageDispatcher)
                .dns(IPv4FirstDns())
                .socketFactory(NoDelaySocketFactory)
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .callTimeout(8, TimeUnit.SECONDS)
                .addInterceptor(PlexArtworkInterceptor { if (::plexArtworkSigner.isInitialized) plexArtworkSigner.get() else null })
                .addNetworkInterceptor(PlexArtworkInterceptor.Token { if (::plexArtworkSigner.isInitialized) plexArtworkSigner.get() else null })
                .addInterceptor(SiloArtworkInterceptor({ if (::siloArtworkRefresher.isInitialized) siloArtworkRefresher.get() else null }))
                .addInterceptor { chain ->
                    try {
                        chain.proceed(chain.request())
                    } catch (e: java.net.SocketTimeoutException) {
                        chain.withConnectTimeout(3, TimeUnit.SECONDS)
                            .withReadTimeout(4, TimeUnit.SECONDS)
                            .proceed(chain.request())
                    }
                }
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        val imageLoaderRef: () -> ImageLoader = { SingletonImageLoader.get(this) }

        return ImageLoader.Builder(this)
            .components {
                add(HardwareBitmapSettingInterceptor { imagePerformancePreferences.get().hardwareBitmapsEnabled })
                add(CustomPosterFallbackInterceptor())
                if (Build.VERSION.SDK_INT >= 28) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
                add(SvgDecoder.Factory())
                add(
                    NetworkFetcher.Factory(
                        networkClient = { CollectionCoverNetworkClient(imageOkHttpClient.asNetworkClient()) },
                        cacheStrategy = {
                            StaleWhileRevalidateCacheStrategy(
                                revalidationClient = { imageOkHttpClient },
                                imageLoaderProvider = imageLoaderRef,
                            )
                        },
                        connectivityChecker = ::imageConnectivityChecker,
                    )
                )
            }
            .memoryCache {
                val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val memoryInfo = ActivityManager.MemoryInfo()
                activityManager.getMemoryInfo(memoryInfo)
                val totalRamMb = memoryInfo.totalMem / (1024 * 1024)
                // Low-RAM devices (≤2GB): use 0.15 — larger cache reduces GC pressure
                // from rapid bitmap eviction during scrolling.
                // Mid-range devices (≤3GB): use 0.20 for decent image caching.
                // Normal devices (>3GB): use 0.25 for snappy image loading.
                val cachePercent = when {
                    totalRamMb <= 2048 -> 0.15
                    totalRamMb <= 3072 -> 0.20
                    else -> 0.25
                }
                // maxSizePercent takes the share of largeMemoryClass under largeHeap (512 MB on
                // 1 GB TVs, ~77 MB of bitmaps), so when MemoryBudget sizes from a smaller heap on
                // such a TV the cache takes its share from that heap too.
                val budgetHeapBytes = MemoryBudget.heapMb * 1024L * 1024L
                val builder = MemoryCache.Builder()
                if (com.nuvio.tv.core.plugin.TvBudget.compact) {
                    builder.maxSizeBytes(TvImageBudget.compactMemoryBytes(
                        com.nuvio.tv.core.plugin.TvBudget.low, memoryInfo.availMem, budgetHeapBytes
                    ))
                } else if (budgetHeapBytes < Runtime.getRuntime().maxMemory()) {
                    builder.maxSizeBytes((budgetHeapBytes * cachePercent).toLong())
                } else {
                    builder.maxSizePercent(context, cachePercent)
                }
                builder.build().also { artworkCache = it }
            }
            .diskCache { artworkDisk }
            .crossfade(false)
            .precision(coil3.size.Precision.INEXACT)
            .allowHardware(false)
            .allowRgb565(imagePerformancePreferences.get().rgb565Enabled)
            .bitmapFactoryMaxParallelism(com.nuvio.tv.core.plugin.TvBudget.bitmapWorkers)
            .build()
    }
}
