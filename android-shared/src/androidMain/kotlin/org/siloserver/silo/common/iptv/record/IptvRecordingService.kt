package org.siloserver.silo.common.iptv.record

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.R
import org.siloserver.silo.common.iptv.IptvLog

/**
 * Keeps the app process alive while an IPTV recording runs, or one is due
 * soon, and the app is in the background: a `dataSync` foreground service
 * with an ongoing notification (port of Plezilo's `IptvRecordingService`).
 * The recording itself runs in [IptvRecorder]; the service only stops
 * Android from freezing or killing the process.
 *
 * "Soon" is [IptvRecorderState.ARM_WINDOW_MS] (20 min) when
 * [IptvRecordingAlarm] can wake the app for later recordings, else
 * [IptvRecorderState.fallbackArmWindowMs] (12 h; 4 h on Android 15+).
 *
 * Started by [IptvRecordingForeground] when the app's last visible activity
 * **pauses** (it is still visible then, so Android 12+ allows a foreground
 * service start; from `onStop` or later it may refuse with
 * `ForegroundServiceStartNotAllowedException`) or by the wake-up alarm
 * ([IptvRecordingAlarmReceiver]); stopped when an activity resumes and
 * nothing records, and when nothing is armed any more. On Android 15+ a
 * `dataSync` service gets about 6 h a day; [onTimeout] stops it then (a
 * recording still running goes on while the process lives) and no new start
 * is tried until the app was in the foreground again (the system refuses it).
 */
class IptvRecordingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = IptvRecordingNotification.build(this, current)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(IptvRecordingNotification.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(IptvRecordingNotification.ID, notification)
            }
            running = true
        } catch (e: Exception) {
            IptvLog.w("recording service refused (${e.javaClass.simpleName})")
            stopSelf()
        }
        // Nothing to resume when Android restarts us without the app: the recorder owns the recording.
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        IptvLog.w("recording service reached the system's time limit")
        timedOut = true
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        /** What the notification shows (set by [IptvRecordingForeground]). */
        @Volatile internal var current: IptvRecorderState = IptvRecorderState()

        @Volatile var running = false
            private set

        /**
         * The system timed the service out (Android 15+ daily `dataSync`
         * limit): until the app is in the foreground again a new start would
         * be refused, and a refused `startForeground` after
         * `startForegroundService` can crash the app, so none is tried.
         */
        @Volatile internal var timedOut = false

        fun start(context: Context) {
            if (timedOut) {
                IptvLog.w("recording service not started: the system's daily limit was reached")
                return
            }
            try {
                val intent = Intent(context, IptvRecordingService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
                IptvLog.i("recording service started")
            } catch (e: Exception) {
                // ForegroundServiceStartNotAllowedException when the app is no longer visible.
                IptvLog.w("recording service not started (${e.javaClass.simpleName})")
            }
        }

        fun stop(context: Context) {
            if (!running) return
            runCatching { context.stopService(Intent(context, IptvRecordingService::class.java)) }
            running = false
        }

        /**
         * Refresh the ongoing notification of a running service: a plain
         * `startService` (allowed while the app holds a foreground service)
         * makes it call `startForeground` again with the new text.
         */
        fun refresh(context: Context) {
            if (!running) return
            runCatching { context.startService(Intent(context, IptvRecordingService::class.java)) }
                .onFailure { IptvLog.w("recording notification not refreshed (${it.javaClass.simpleName})") }
        }
    }
}

/** The recording service's ongoing notification. */
internal object IptvRecordingNotification {
    const val ID = 0x1e7a
    private const val CHANNEL_ID = "fork_iptv_recording"

    fun build(context: Context, state: IptvRecorderState): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, context.getString(R.string.fork_iptv_rec_channel), NotificationManager.IMPORTANCE_LOW),
                )
            }
        }
        val recording = state.active.isNotEmpty()
        val text = if (recording) {
            state.active.joinToString(", ") { it.title }
        } else {
            val next = state.next
            val at = next?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.startSec * 1000)) }
            listOfNotNull(next?.title, at).joinToString(" · ")
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, ID, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.fork_iptv_ic_record)
            .setContentTitle(context.getString(if (recording) R.string.fork_iptv_rec_notificationRecording else R.string.fork_iptv_rec_notificationDue))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(launch)
            .build()
    }
}

/**
 * Starts and stops [IptvRecordingService] around the app's visibility. Uses
 * [Application.ActivityLifecycleCallbacks] (android-shared has no
 * `lifecycle-process`, and no dependency is added): it counts resumed
 * activities, starts the service when the last one pauses with something
 * armed, and stops it when one resumes and nothing records.
 */
class IptvRecordingForeground(
    private val context: Context,
    private val recorder: IptvRecorder,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : Application.ActivityLifecycleCallbacks {
    private var resumed = 0
    private var installed = false
    private var alarmAtMs: Long? = null

    private fun armWindowMs(): Long = IptvRecorderState.armWindowMs(IptvRecordingAlarm.canWake(context), Build.VERSION.SDK_INT)

    @Synchronized
    fun install(application: Application, scope: CoroutineScope) {
        if (installed) return
        installed = true
        application.registerActivityLifecycleCallbacks(this)
        scope.launch {
            recorder.state.collect { state ->
                IptvRecordingService.current = state
                withContext(Dispatchers.Main) { onState(state) }
            }
        }
    }

    private fun onState(state: IptvRecorderState) {
        // Before the start-up restore the state is empty: it must not stop a service the wake-up alarm started.
        if (!recorder.isRestored) return
        updateAlarm(state)
        if (IptvRecordingService.running) {
            if (state.isArmed(nowMs(), armWindowMs())) IptvRecordingService.refresh(context) else IptvRecordingService.stop(context)
        } else if (resumed == 0 && state.active.isNotEmpty()) {
            // A recording started in the background without the service: try (Android 12+ may refuse).
            IptvRecordingService.start(context)
        }
    }

    /** Keep one wake-up alarm on the next recording that is beyond the arm window (or none). */
    private fun updateAlarm(state: IptvRecorderState) {
        val at = if (IptvRecordingAlarm.canWake(context)) state.wakeAlarmAtMs(nowMs()) else null
        if (at == alarmAtMs) return
        if (at == null) {
            IptvRecordingAlarm.cancel(context)
            alarmAtMs = null
        } else if (IptvRecordingAlarm.arm(context, at)) {
            alarmAtMs = at
            IptvLog.i("recording wake-up alarm set ${(at - nowMs()) / 60_000} min ahead")
        }
    }

    override fun onActivityResumed(activity: Activity) {
        resumed++
        visible = true
        // The app is in the foreground: Android 15's dataSync allowance starts afresh.
        IptvRecordingService.timedOut = false
        if (recorder.state.value.active.isEmpty()) IptvRecordingService.stop(context)
    }

    override fun onActivityPaused(activity: Activity) {
        resumed = (resumed - 1).coerceAtLeast(0)
        if (resumed > 0 || activity.isChangingConfigurations) return
        visible = false
        val state = recorder.state.value
        if (state.isArmed(nowMs(), armWindowMs()) && !IptvRecordingService.running) {
            IptvRecordingService.current = state
            IptvRecordingService.start(context)
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    companion object {
        /** An activity of the app is resumed (the wake-up alarm then leaves the service to the callbacks). */
        @Volatile var visible = false
            private set
    }
}
