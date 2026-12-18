package org.siloserver.silo.common.iptv.record

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvRedactor

/**
 * Wakes the app shortly before a recording that is more than
 * [IptvRecorderState.ARM_WINDOW_MS] away, so the `dataSync` foreground
 * service ([IptvRecordingService]) only runs while a recording runs or is
 * about to start (Android 15 gives that service type about 6 h a day).
 *
 * Starting a foreground service from the background is allowed:
 * - before Android 12 always, so an ordinary `setAndAllowWhileIdle` alarm
 *   (no permission) is enough;
 * - from Android 12 only from an **exact** alarm (`setExactAndAllowWhileIdle`),
 *   which needs the special "Alarms & reminders" access
 *   (`SCHEDULE_EXACT_ALARM`, declared by both apps, no runtime prompt; granted
 *   by default on Android 12–13, off by default from Android 14 for new
 *   installs). An inexact alarm's broadcast is NOT exempt.
 *
 * Without that access ([canWake] false) no alarm is set and the service keeps
 * the old behaviour: started when the app is left with a recording due within
 * [IptvRecorderState.fallbackArmWindowMs].
 */
object IptvRecordingAlarm {
    private const val REQUEST_CODE = 0x1e7b

    /** Whether an alarm can start the recording service from the background on this device. */
    fun canWake(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return false
        return runCatching { alarms.canScheduleExactAlarms() }.getOrDefault(false)
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, IptvRecordingAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Set (or move) the one wake-up alarm to [atMs]. False when it could not be set. */
    fun arm(context: Context, atMs: Long): Boolean {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return false
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pendingIntent(context))
                true
            } else if (alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pendingIntent(context))
                true
            } else {
                false
            }
        } catch (e: Exception) {
            // SecurityException when the access was withdrawn meanwhile.
            IptvLog.w("recording alarm refused (${e.javaClass.simpleName})")
            false
        }
    }

    fun cancel(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching { alarms.cancel(pendingIntent(context)) }
    }
}

/**
 * The wake-up alarm of [IptvRecordingAlarm] fired: start the recording
 * service at once (the exact-alarm exemption lasts only moments), then let
 * the recorder re-read its bookings. The app's start-up ([startIptv]) has
 * already started the recorder when the alarm launched the process.
 */
class IptvRecordingAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        // In the foreground the activity callbacks handle the service.
        if (IptvRecordingForeground.visible) return
        IptvLog.i("recording alarm fired")
        IptvRecordingService.start(app)
        val recorder = GlobalContext.getOrNull()?.getOrNull<IptvRecorder>() ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(8_000) {
                    recorder.awaitRestored()
                    recorder.sync()
                }
            } catch (e: Exception) {
                IptvLog.w("recording alarm sync failed (${IptvRedactor.describe(e)})")
            } finally {
                pending.finish()
            }
        }
    }
}
