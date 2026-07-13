package com.sihiver.mqltv

import android.app.Activity
import android.app.Application
import android.os.Bundle
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.sihiver.mqltv.tv.TvHomeRecommendations
import kotlinx.coroutines.Dispatchers

/**
 * Sinkronkan saluran beranda TV saat seluruh app masuk background (mis. tekan Home).
 * Google TV Launcher sering baru refresh baris preview setelah lifecycle ini.
 *
 * Juga mengkonfigurasi Coil ImageLoader global untuk mengurangi DiskLruCache lock contention:
 * - Fetcher parallelism dibatasi ke 3 (default 64) agar tidak ada 20+ thread menunggu disk lock.
 * - Decoder parallelism dibatasi ke 2 — hemat CPU pada perangkat 4-core low-end.
 * - Memory cache 35% (default 25%) supaya logo channel lebih jarang hit disk ulang.
 */
class MqltvApplication : Application(), ImageLoaderFactory {

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.35)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(50L * 1024 * 1024) // 50 MB
                    .build()
            }
            .fetcherDispatcher(Dispatchers.IO.limitedParallelism(3))
            .decoderDispatcher(Dispatchers.IO.limitedParallelism(2))
            .respectCacheHeaders(false)
            .crossfade(true)
            .build()
    }

    private var startedActivityCount = 0

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivityCount++
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivityCount--
                if (startedActivityCount <= 0) {
                    startedActivityCount = 0
                    TvHomeRecommendations.syncForLauncherRefresh(applicationContext)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
