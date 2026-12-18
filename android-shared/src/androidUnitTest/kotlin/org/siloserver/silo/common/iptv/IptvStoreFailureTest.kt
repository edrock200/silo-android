package org.siloserver.silo.common.iptv

import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.iptv.di.iptvExceptionHandler
import org.siloserver.silo.common.iptv.store.IptvDatabase
import org.siloserver.silo.common.iptv.store.IptvSecretBox
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.sync.IptvHttp
import org.siloserver.silo.common.iptv.sync.IptvRefreshScheduler

/** A broken `iptv.db` (every table gone) must degrade to "no Live TV", never crash the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IptvStoreFailureTest {
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> uncaught += e })
    private lateinit var database: IptvDatabase
    private lateinit var store: IptvStore
    private val active = MutableStateFlow<IptvScope?>(IptvScope("server-1", "account-1", "profile-a"))

    @BeforeTest
    fun setUp() {
        database = IptvDatabase(ApplicationProvider.getApplicationContext(), null)
        store = IptvStore(database, TestSecretBox())
        // Every query of the store now throws SQLiteException.
        for (table in listOf("sources", "channels", "scope_meta", "groups")) database.writableDatabase.execSQL("DROP TABLE IF EXISTS $table")
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        database.close()
    }

    private fun repository(): IptvRepository {
        val scheduler = IptvRefreshScheduler(store, IptvHttp(), scope, startDelayMs = 3_600_000)
        return IptvRepository(
            context = ApplicationProvider.getApplicationContext(),
            store = store,
            scopeSource = object : IptvScopeSource {
                override val scope: StateFlow<IptvScope?> = active
            },
            scheduler = scheduler,
            http = IptvHttp(),
            appScope = scope,
        )
    }

    @Test
    fun brokenDatabaseMeansNoLiveTvAndNoUncaughtFailure(): Unit = runBlocking {
        val repo = repository()
        repo.start()
        withTimeout(5_000) { while (repo.scope.value == null) delay(10) }
        delay(300)
        assertTrue(repo.sources.value.isEmpty())
        assertFalse(repo.hasLiveTv.value)
        repo.guideRowsShown(listOf(IptvChannelRef("a", "b")))
        // A profile switch re-reads the (broken) store again.
        active.value = IptvScope("server-1", "account-1", "profile-b")
        withTimeout(5_000) { while (repo.scope.value?.profileId != "profile-b") delay(10) }
        delay(300)
        assertFalse(repo.hasLiveTv.value)
        assertEquals(emptyList(), uncaught.toList(), "every store failure was handled by the repository")
    }

    @Test
    fun keystoreFailureWhenSavingASourceOrPinIsAnErrorNotACrash(): Unit = runBlocking {
        // A healthy database, but the Keystore refuses to encrypt.
        val db = IptvDatabase(ApplicationProvider.getApplicationContext(), null)
        val box = object : IptvSecretBox {
            override fun encrypt(plain: ByteArray): ByteArray = throw java.security.KeyStoreException("keystore unavailable")
            override fun decrypt(sealed: ByteArray): ByteArray = throw java.security.KeyStoreException("keystore unavailable")
        }
        store = IptvStore(db, box)
        val repo = repository()
        repo.start()
        withTimeout(5_000) { while (repo.scope.value == null) delay(10) }
        val config = IptvSourceConfig(type = IptvSourceType.M3U_URL, name = "Playlist", m3uUrl = "http://iptv.test/playlist.m3u")
        val added = repo.addSource(config, refresh = false)
        assertEquals(IptvResult.Failed(IptvError.Unknown(IptvRepository.STORAGE_ERROR)), added)
        assertTrue(repo.sources.value.isEmpty())
        assertFalse(repo.setParentalPin("1234"), "the PIN could not be stored")
        assertFalse(repo.hasParentalPin())
        assertFalse(repo.unlockParental("1234"))
        assertEquals(emptyList(), uncaught.toList())
        db.close()
    }

    @Test
    fun iptvScopeHandlerKeepsAFailureFromCrashing(): Unit = runBlocking {
        val iptv = CoroutineScope(SupervisorJob() + Dispatchers.IO + iptvExceptionHandler)
        val job = iptv.launch { error("database is broken") }
        job.join()
        assertTrue(job.isCancelled)
        // The scope still runs other work.
        val next = iptv.launch { }
        next.join()
        assertFalse(next.isCancelled)
        iptv.cancel()
    }
}
