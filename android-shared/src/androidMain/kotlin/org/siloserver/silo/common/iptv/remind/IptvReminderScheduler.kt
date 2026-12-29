package org.siloserver.silo.common.iptv.remind

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import org.siloserver.silo.common.R
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvRedactor
import org.siloserver.silo.common.iptv.IptvReminder
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvScope
import org.siloserver.silo.common.iptv.IptvScopeProvider
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.player.TvModeDetector

/** How the scheduler reaches the system (faked in tests). */
interface IptvReminderSystem {
    /** Whether a system notification can be shown (phone, permission granted, notifications on). */
    val notificationsEnabled: Boolean

    /** Arm an inexact alarm at [atMs] that shows [reminder] ([IptvReminderReceiver]). */
    fun arm(reminder: IptvReminder, atMs: Long)

    fun cancel(reminder: IptvReminder)

    /** Show [reminder]'s notification now. */
    fun showNow(reminder: IptvReminder)
}

/**
 * Programme reminders (port of Plezilo's `IptvReminders` + its Android
 * notifier). A reminder fires [LEAD_SEC] before the programme starts.
 *
 * - **Phone** with notifications allowed: an inexact `AlarmManager.setWindow`
 *   alarm (no exact-alarm permission) per reminder of the active profile
 *   shows a system notification ([IptvReminderReceiver]), also while the app
 *   is closed. Alarms are re-armed at every app start (the phone app does not
 *   hold `RECEIVE_BOOT_COMPLETED`, so alarms lost by a reboot come back when
 *   the app next opens) and on every data change; a profile switch arms the
 *   new profile's reminders and cancels the old ones. Tapping the
 *   notification opens the app with [IptvReminderIntents] extras.
 * - **TV**, or a phone with notifications off: while the app runs, a 20 s
 *   tick emits due reminders on [IptvReminderEvents.due] for an in-app
 *   dialog.
 *
 * A fired reminder is removed from the store; one whose programme already
 * ended is only removed.
 */
class IptvReminderScheduler(
    private val context: Context,
    private val repository: IptvRepository,
    private val appScope: CoroutineScope,
    val isTv: Boolean = TvModeDetector.isTv(context),
    private val system: IptvReminderSystem = AndroidReminderSystem(context),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val armed = ConcurrentHashMap<String, IptvReminder>()
    private val lock = Mutex()
    private var started = false

    /** The scope whose alarms the system holds (other profiles' alarms were cancelled for it). */
    private var syncedScopeKey: String? = null

    @Synchronized
    fun start() {
        if (started) return
        started = true
        appScope.launch {
            repository.dataRevision.collectLatest {
                delay(500)
                runCatching { sync() }.onFailure { IptvLog.w("reminders not armed (${IptvRedactor.describe(it)})") }
            }
        }
        appScope.launch {
            while (isActive) {
                delay(TICK_MS)
                runCatching { tick() }.onFailure { IptvLog.w("reminder tick failed (${IptvRedactor.describe(it)})") }
            }
        }
    }

    private val usesSystem: Boolean get() = !isTv && system.notificationsEnabled

    /** Arm the active profile's future reminders with the system; cancel the ones gone. Phone only. */
    suspend fun sync() = lock.withLock {
        val scope = repository.scope.value
        if (isTv || scope == null) return@withLock
        if (scope.key != syncedScopeKey) {
            // Alarms armed for another profile (before a switch, or by an earlier process whose
            // in-memory list is gone) are cancelled from the store's rows.
            val others = repository.remindersOutsideScope()
            for (r in others) {
                system.cancel(r)
                armed.remove(keyOf(r))
            }
            if (others.isNotEmpty()) IptvLog.i("reminders of other profiles cancelled: ${others.size}")
            syncedScopeKey = scope.key
        }
        val list = if (system.notificationsEnabled) repository.reminders() else emptyList()
        val now = nowMs()
        val wanted = list.filter { (it.startSec - LEAD_SEC) * 1000 > now }.associateBy(::keyOf)
        for ((key, r) in armed.entries.toList()) {
            if (key !in wanted) {
                system.cancel(r)
                armed.remove(key)
            }
        }
        var added = 0
        for ((key, r) in wanted) {
            if (armed[key] != r) {
                system.arm(r, (r.startSec - LEAD_SEC) * 1000)
                armed[key] = r
                added++
            }
        }
        if (added > 0) IptvLog.i("reminders armed: $added")
    }

    /**
     * Fire every reminder of the active profile within [LEAD_SEC] of its
     * start that the system does not hold. Returns the ones fired.
     */
    suspend fun tick(): List<IptvReminder> = lock.withLock {
        val now = nowMs() / 1000
        val fired = ArrayList<IptvReminder>()
        for (r in repository.reminders()) {
            val at = r.startSec - LEAD_SEC
            if (at > now) continue
            // The system's alarm shows it (and removes it); a late one (lost alarm) is ours again.
            if (usesSystem && armed.containsKey(keyOf(r)) && now - at < SYSTEM_GRACE_SEC) continue
            armed.remove(keyOf(r))
            repository.removeReminder(r.sourceId, r.channelId, r.startSec)
            if (r.stopSec <= now) continue
            if (usesSystem) system.showNow(r) else IptvReminderEvents.emitDue(r)
            fired += r
        }
        if (fired.isNotEmpty()) IptvLog.i("reminders due: ${fired.size}")
        fired
    }

    companion object {
        /** A reminder fires this long before the start. */
        const val LEAD_SEC = 60L
        private const val TICK_MS = 20_000L

        /** How long after its time the system alarm is waited for before the tick takes over. */
        private const val SYSTEM_GRACE_SEC = 10 * 60L

        fun keyOf(r: IptvReminder) = "${r.sourceId}\u0000${r.channelId}\u0000${r.startSec}"
    }
}

/** Alarms and notifications through the framework. */
internal class AndroidReminderSystem(private val context: Context) : IptvReminderSystem {
    override val notificationsEnabled: Boolean
        get() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
            return context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() ?: false
        }

    private fun pendingIntent(r: IptvReminder, idle: Boolean = false): PendingIntent {
        val intent = Intent(context, IptvReminderReceiver::class.java)
            .setData(
                Uri.Builder().scheme("silo-iptv-reminder").authority("reminder")
                    .appendPath(r.sourceId).appendPath(r.channelId).appendPath(r.startSec.toString()).build(),
            )
            .putExtra(IptvReminderIntents.EXTRA_IPTV_SOURCE, r.sourceId)
            .putExtra(IptvReminderIntents.EXTRA_IPTV_CHANNEL, r.channelId)
            .putExtra(IptvReminderIntents.EXTRA_IPTV_START, r.startSec)
        return PendingIntent.getBroadcast(
            context,
            IptvReminderScheduler.keyOf(r).hashCode() + (if (idle) 1 else 0),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    override fun arm(reminder: IptvReminder, atMs: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pendingIntent(reminder))
            } else {
                // Without the exact-alarm access: a window alarm is the most punctual one, but waits
                // out Doze; one allowed there may come late. Whichever is first shows the reminder
                // and removes it, so the other finds nothing.
                alarms.setWindow(AlarmManager.RTC_WAKEUP, atMs, WINDOW_MS, pendingIntent(reminder))
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pendingIntent(reminder, idle = true))
            }
        }
            .onFailure { IptvLog.w("reminder alarm refused (${it.javaClass.simpleName})") }
    }

    override fun cancel(reminder: IptvReminder) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching {
            alarms.cancel(pendingIntent(reminder))
            alarms.cancel(pendingIntent(reminder, idle = true))
        }
    }

    override fun showNow(reminder: IptvReminder) = IptvReminderNotifications.show(context, reminder)

    private companion object {
        /** The alarm may fire up to this long after its time (inexact, no exact-alarm permission). */
        const val WINDOW_MS = 60_000L
    }
}

/** The reminder notification (phone). */
object IptvReminderNotifications {
    private const val CHANNEL_ID = "fork_iptv_reminders"

    /**
     * Phone only: the phone manifest holds POST_NOTIFICATIONS and the runtime
     * permission is checked below; TV never shows reminder notifications
     * ([IptvReminderScheduler.isTv]) and its manifest has no receiver.
     */
    @SuppressLint("NotificationPermission")
    fun show(context: Context, r: IptvReminder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.fork_iptv_remind_channel), NotificationManager.IMPORTANCE_HIGH),
            )
        }
        val id = IptvReminderScheduler.keyOf(r).hashCode()
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(IptvReminderIntents.EXTRA_IPTV_SOURCE, r.sourceId)
            putExtra(IptvReminderIntents.EXTRA_IPTV_CHANNEL, r.channelId)
            putExtra(IptvReminderIntents.EXTRA_IPTV_START, r.startSec)
        }
        val content = launch?.let {
            PendingIntent.getActivity(context, id, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val text = r.channelName?.takeIf { it.isNotBlank() }
            ?.let { context.getString(R.string.fork_iptv_remind_startingOn, it) }
            ?: context.getString(R.string.fork_iptv_remind_starting)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.fork_iptv_ic_record)
            .setContentTitle(r.title)
            .setContentText(text)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(content)
            .build()
        runCatching { manager.notify(id, notification) }.onFailure { IptvLog.w("reminder not shown (${it.javaClass.simpleName})") }
    }
}

/**
 * Whether a reminder of a source in [sourceScopeKey] may be shown now: only
 * for the active profile. [active] is the in-process scope; when it is not
 * known yet (the alarm started the process) [reread] reads the persisted
 * active server, account and profile the way [IptvScopeProvider] does. An
 * unknown scope never shows (the reminder stays stored; that profile's tick
 * shows it once it is active).
 */
internal suspend fun reminderBelongsToActiveProfile(
    sourceScopeKey: String?,
    active: () -> IptvScope?,
    reread: suspend () -> Unit,
): Boolean {
    if (sourceScopeKey == null) return false
    val known = active() ?: run {
        runCatching { reread() }.onFailure { if (it is CancellationException) throw it }
        active()
    } ?: return false
    return known.key == sourceScopeKey
}

/**
 * Shows a reminder when its alarm fires (phone; declared in the phone
 * manifest). The reminder must still be stored (removed ones are skipped)
 * and belong to the active profile ([reminderBelongsToActiveProfile]); it is
 * removed once shown.
 */
class IptvReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sourceId = intent.getStringExtra(IptvReminderIntents.EXTRA_IPTV_SOURCE) ?: return
        val channelId = intent.getStringExtra(IptvReminderIntents.EXTRA_IPTV_CHANNEL) ?: return
        val startSec = intent.getLongExtra(IptvReminderIntents.EXTRA_IPTV_START, -1L).takeIf { it >= 0 } ?: return
        val koin = GlobalContext.getOrNull() ?: return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val store = koin.get<IptvStore>()
                val stored = store.reminders(sourceId).firstOrNull { it.channelId == channelId && it.startSec == startSec }
                    ?: return@launch
                val provider = koin.getOrNull<IptvScopeProvider>()
                val mine = reminderBelongsToActiveProfile(
                    sourceScopeKey = store.source(sourceId)?.scopeKey,
                    active = { koin.get<IptvRepository>().scope.value ?: provider?.scope?.value },
                    reread = { provider?.refresh() },
                )
                if (!mine) {
                    IptvLog.i("reminder of another profile not shown")
                    return@launch
                }
                koin.get<IptvRepository>().removeReminder(sourceId, channelId, startSec)
                if (stored.stopSec > System.currentTimeMillis() / 1000) {
                    withContext(Dispatchers.Main) { IptvReminderNotifications.show(app, stored) }
                }
            } catch (e: Exception) {
                IptvLog.w("reminder alarm failed (${e.javaClass.simpleName})")
            } finally {
                pending.finish()
            }
        }
    }
}
