package io.github.tvhtv

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import io.github.tvhtv.data.SettingsStore
import io.github.tvhtv.data.TvhRepository
import io.github.tvhtv.player.HtspManager
import io.github.tvhtv.reminders.Reminders
import io.github.tvhtv.tif.LegacyCleanup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Call

class TvhApp : Application(), SingletonImageLoader.Factory {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var settings: SettingsStore
        private set
    lateinit var repo: TvhRepository
        private set
    lateinit var htsp: HtspManager
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        repo = TvhRepository(settings, appScope, noBackupFilesDir)
        htsp = HtspManager(settings)
        LegacyCleanup.run(this)
        Reminders.rescheduleAll(this)
    }

    // Channel logos come from tvheadend's /imagecache, which needs the same auth as the API.
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = {
                    Call.Factory { request -> repo.currentClient().newCall(request) }
                }))
            }
            .build()
}

val Context.app: TvhApp get() = applicationContext as TvhApp
