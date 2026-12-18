package org.siloserver.silo.common.iptv

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.iptv.remind.IptvReminderEvents
import org.siloserver.silo.common.iptv.remind.IptvReminderIntents
import org.siloserver.silo.common.iptv.remind.IptvReminderScheduler
import org.siloserver.silo.common.iptv.remind.IptvReminderSystem
import org.siloserver.silo.common.iptv.remind.reminderBelongsToActiveProfile
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.sync.IptvHttp
import org.siloserver.silo.common.iptv.sync.IptvRefreshScheduler

/** Reminders (port of Plezilo's `iptv_reminders_and_catchup_actions_test.dart`, reminder part). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IptvRemindersTest {
    private lateinit var store: IptvStore
    private lateinit var repo: IptvRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val profile = IptvScope("server-1", "account-1", "profile-a")
    private val active = MutableStateFlow<IptvScope?>(profile)
    private var nowMs = 1_795_000_000_000L
    private val start = nowMs / 1000 + 1800
    private lateinit var source: IptvSource

    private class FakeSystem(var enabled: Boolean) : IptvReminderSystem {
        val armed = mutableMapOf<String, Long>()
        val shown = mutableListOf<IptvReminder>()
        override val notificationsEnabled get() = enabled
        override fun arm(reminder: IptvReminder, atMs: Long) {
            armed[IptvReminderScheduler.keyOf(reminder)] = atMs
        }
        override fun cancel(reminder: IptvReminder) {
            armed.remove(IptvReminderScheduler.keyOf(reminder))
        }
        override fun showNow(reminder: IptvReminder) {
            shown += reminder
        }
    }

    @BeforeTest
    fun setUp() {
        store = memoryIptvStore()
        val http = IptvHttp()
        val scheduler = IptvRefreshScheduler(store, http, scope, nowMs = { nowMs }, startDelayMs = 3_600_000)
        repo = IptvRepository(
            context = ApplicationProvider.getApplicationContext(),
            store = store,
            scopeSource = object : IptvScopeSource {
                override val scope: StateFlow<IptvScope?> = active
            },
            scheduler = scheduler,
            http = http,
            appScope = scope,
            nowMs = { nowMs },
        )
        repo.start()
        runBlocking {
            withTimeout(5_000) { while (repo.scope.value != profile) delay(10) }
            val config = IptvSourceConfig(type = IptvSourceType.M3U_URL, name = "Playlist", m3uUrl = "http://iptv.test/playlist.m3u")
            source = (repo.addSource(config, refresh = false) as IptvResult.Ok).value
        }
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        store.close()
    }

    private fun scheduler(isTv: Boolean, system: FakeSystem) =
        IptvReminderScheduler(ApplicationProvider.getApplicationContext(), repo, scope, isTv = isTv, system = system, nowMs = { nowMs })

    private suspend fun remind(startSec: Long, title: String = "Film") =
        repo.toggleReminder(source.id, "c", IptvProgramme("g", startSec, startSec + 3600, title), channelName = "One")

    @Test
    fun tvFiresAMinuteBeforeTheStartOnceAndDropsAMissedOne(): Unit = runBlocking {
        val system = FakeSystem(enabled = true)
        val reminders = scheduler(isTv = true, system)
        assertTrue(remind(start))
        reminders.sync()
        assertTrue(system.armed.isEmpty(), "TV never arms system alarms")
        assertTrue(reminders.tick().isEmpty())

        nowMs = (start - 50) * 1000
        val due = async { withTimeout(5_000) { IptvReminderEvents.due.first() } }
        yield()
        delay(100)
        val fired = reminders.tick()
        assertEquals("Film", fired.single().title)
        assertEquals("One", due.await().channelName)
        assertTrue(repo.reminders().isEmpty())
        assertTrue(reminders.tick().isEmpty(), "fires once")

        // Ended while the app was closed: only dropped.
        nowMs = (start + 3 * 3600) * 1000
        remind(start + 2 * 3600, title = "Old")
        assertTrue(reminders.tick().isEmpty())
        assertTrue(repo.reminders().isEmpty())
        assertTrue(system.shown.isEmpty())
    }

    @Test
    fun phoneArmsTheSystemNoDialogAndCancelsOnRemoval(): Unit = runBlocking {
        val system = FakeSystem(enabled = true)
        val reminders = scheduler(isTv = false, system)
        remind(start)
        reminders.sync()
        assertEquals((start - IptvReminderScheduler.LEAD_SEC) * 1000, system.armed.values.single())

        // At the time the alarm shows it: the tick leaves it alone.
        nowMs = (start - 50) * 1000
        assertTrue(reminders.tick().isEmpty())
        assertEquals(1, repo.reminders().size)

        // Removed: the alarm goes too.
        nowMs = 1_795_000_000_000L
        assertFalse(remind(start))
        reminders.sync()
        assertTrue(system.armed.isEmpty())

        // A profile switch cancels the old profile's alarms.
        remind(start)
        reminders.sync()
        assertEquals(1, system.armed.size)
        active.value = IptvScope("server-1", "account-1", "profile-b")
        withTimeout(5_000) { while (repo.sources.value.isNotEmpty()) delay(10) }
        reminders.sync()
        assertTrue(system.armed.isEmpty())
    }

    @Test
    fun anotherProfilesAlarmsAreCancelledFromTheStoreAfterARestart(): Unit = runBlocking {
        remind(start)
        // A new process: the scheduler's memory is empty, but the system still holds profile A's alarm.
        val system = FakeSystem(enabled = true)
        val key = IptvReminderScheduler.keyOf(repo.reminders().single())
        system.armed[key] = (start - IptvReminderScheduler.LEAD_SEC) * 1000
        active.value = IptvScope("server-1", "account-1", "profile-b")
        withTimeout(5_000) { while (repo.sources.value.isNotEmpty()) delay(10) }
        scheduler(isTv = false, system).sync()
        assertTrue(system.armed.isEmpty(), "profile A's alarm is cancelled while B is active")
    }

    @Test
    fun aReminderAlarmShowsOnlyForTheActiveProfile(): Unit = runBlocking {
        val mine = profile.key
        var current: IptvScope? = profile
        assertTrue(reminderBelongsToActiveProfile(mine, { current }, {}))
        current = IptvScope("server-1", "account-1", "profile-b")
        assertFalse(reminderBelongsToActiveProfile(mine, { current }, {}), "another profile is active")
        // Process just started: the scope is read again; unknown means no notification.
        current = null
        assertFalse(reminderBelongsToActiveProfile(mine, { current }, {}))
        assertTrue(reminderBelongsToActiveProfile(mine, { current }, { current = profile }))
        assertFalse(reminderBelongsToActiveProfile(null, { profile }, {}), "the source is gone")
    }

    @Test
    fun phoneWithoutNotificationsFallsBackToTheDialog(): Unit = runBlocking {
        val system = FakeSystem(enabled = false)
        val reminders = scheduler(isTv = false, system)
        remind(start)
        reminders.sync()
        assertTrue(system.armed.isEmpty())
        nowMs = (start - 30) * 1000
        assertEquals(1, reminders.tick().size)
        assertTrue(system.shown.isEmpty())
    }

    @Test
    fun aReminderAddedTooLateForAnAlarmIsShownByTheTick(): Unit = runBlocking {
        val system = FakeSystem(enabled = true)
        val reminders = scheduler(isTv = false, system)
        nowMs = (start - 30) * 1000
        remind(start)
        reminders.sync()
        assertTrue(system.armed.isEmpty())
        assertEquals(1, reminders.tick().size)
        assertEquals("Film", system.shown.single().title)
    }

    @Test
    fun aNotificationTapAsksTheUiToOpenTheChannel() {
        IptvReminderEvents.consumeOpenRequest()
        val intent = Intent()
            .putExtra(IptvReminderIntents.EXTRA_IPTV_SOURCE, "s")
            .putExtra(IptvReminderIntents.EXTRA_IPTV_CHANNEL, "c")
            .putExtra(IptvReminderIntents.EXTRA_IPTV_START, 100L)
        assertTrue(IptvReminderIntents.handle(intent))
        assertEquals(IptvChannelRef("s", "c"), IptvReminderEvents.openRequests.replayCache.single())
        assertFalse(intent.hasExtra(IptvReminderIntents.EXTRA_IPTV_SOURCE))
        assertFalse(IptvReminderIntents.handle(intent), "handled once")
        IptvReminderEvents.consumeOpenRequest()
        assertTrue(IptvReminderEvents.openRequests.replayCache.isEmpty())
        assertFalse(IptvReminderIntents.handle(Intent()))
    }
}
