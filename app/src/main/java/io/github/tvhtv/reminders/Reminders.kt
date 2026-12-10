package io.github.tvhtv.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import io.github.tvhtv.data.EpgEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class Reminder(
    val eventId: Long,
    val channelUuid: String,
    val channelName: String,
    val title: String,
    val start: Long, // epoch seconds
    val stop: Long,
)

/**
 * "Remind me" for future programmes. Stored on the device and scheduled with AlarmManager,
 * so they fire even when the app is closed; rescheduled after a reboot.
 */
object Reminders {
    private const val TAG = "Reminders"
    private const val PREFS = "reminders"
    private const val KEY = "list"
    /** Fire this long before the programme starts. */
    private const val LEAD_MS = 60_000L
    const val EXTRA_EVENT_ID = "eventId"

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Reminder.serializer())
    private val _all = MutableStateFlow<List<Reminder>>(emptyList())
    private var loaded = false

    fun all(context: Context): StateFlow<List<Reminder>> {
        load(context)
        return _all.asStateFlow()
    }

    fun has(context: Context, eventId: Long): Boolean = all(context).value.any { it.eventId == eventId }

    fun add(context: Context, e: EpgEvent, channelName: String) {
        val r = Reminder(e.eventId, e.channelUuid, channelName, e.title, e.start, e.stop)
        save(context, all(context).value.filter { it.eventId != e.eventId } + r)
        schedule(context, r)
    }

    fun remove(context: Context, eventId: Long) {
        save(context, all(context).value.filter { it.eventId != eventId })
        alarmManager(context).cancel(pendingIntent(context, eventId))
    }

    fun get(context: Context, eventId: Long): Reminder? = all(context).value.firstOrNull { it.eventId == eventId }

    /** Drop finished ones and (re)schedule the rest: on app start and after boot. */
    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis() / 1000
        val keep = all(context).value.filter { it.stop > now }
        if (keep.size != _all.value.size) save(context, keep)
        keep.forEach { schedule(context, it) }
    }

    private fun schedule(context: Context, r: Reminder) {
        val am = alarmManager(context)
        val at = (r.start * 1000 - LEAD_MS).coerceAtLeast(System.currentTimeMillis() + 2_000)
        val pi = pendingIntent(context, r.eventId)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                // Without the exact-alarm permission Android may deliver up to ~10 min late.
                am.setWindow(AlarmManager.RTC_WAKEUP, at, 60_000, pi)
                Log.w(TAG, "exact alarms not permitted; reminder for ${r.title} may be late")
            }
        } catch (e: SecurityException) {
            am.setWindow(AlarmManager.RTC_WAKEUP, at, 60_000, pi)
        }
    }

    private fun pendingIntent(context: Context, eventId: Long): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            (eventId xor (eventId ushr 32)).toInt(),
            Intent(context, ReminderReceiver::class.java).putExtra(EXTRA_EVENT_ID, eventId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun alarmManager(context: Context) = context.getSystemService(AlarmManager::class.java)

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        _all.value = raw?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
        loaded = true
    }

    private fun save(context: Context, list: List<Reminder>) {
        _all.value = list.sortedBy { it.start }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, json.encodeToString(serializer, _all.value)).apply()
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val eventId = intent.getLongExtra(Reminders.EXTRA_EVENT_ID, -1)
        val r = Reminders.get(context, eventId) ?: return
        Reminders.remove(context, eventId)
        if (r.stop <= System.currentTimeMillis() / 1000) return
        Log.i("Reminders", "firing reminder for ${r.title} on ${r.channelName}")
        context.startActivity(
            Intent(context, ReminderActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                .putExtra("channelUuid", r.channelUuid)
                .putExtra("channelName", r.channelName)
                .putExtra("title", r.title)
                .putExtra("start", r.start)
        )
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Reminders.rescheduleAll(context)
        }
    }
}
