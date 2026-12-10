package io.github.tvhtv.tif

import android.content.Context
import android.media.tv.TvContract
import android.util.Log
import androidx.work.WorkManager
import kotlin.concurrent.thread

/**
 * Earlier versions published channels and guide data to the system TV provider (Google TV
 * Live tab) and synced them every 4 hours. That integration was removed: cancel the job and
 * delete what was published, once.
 */
object LegacyCleanup {
    private const val PREFS = "legacy_cleanup"
    private const val KEY = "tif_removed_v1"

    fun run(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY, false)) return
        thread(name = "legacy-cleanup") {
            try {
                WorkManager.getInstance(context).cancelUniqueWork("tif-sync")
                WorkManager.getInstance(context).cancelUniqueWork("tif-sync-now")
                val cr = context.contentResolver
                // TvProvider limits these deletes to rows owned by this app.
                val programs = cr.delete(TvContract.Programs.CONTENT_URI, null, null)
                val channels = cr.delete(TvContract.Channels.CONTENT_URI, null, null)
                Log.i("LegacyCleanup", "removed $channels channels, $programs programmes from the system TV provider")
                prefs.edit().putBoolean(KEY, true).apply()
            } catch (e: Exception) {
                Log.w("LegacyCleanup", "cleanup failed: ${e.message}")
            }
        }
    }
}
