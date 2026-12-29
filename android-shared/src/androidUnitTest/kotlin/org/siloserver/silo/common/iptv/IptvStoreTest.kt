package org.siloserver.silo.common.iptv

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.iptv.store.IptvChannelOverride
import org.siloserver.silo.common.iptv.store.IptvDatabase
import org.siloserver.silo.common.iptv.store.IptvEpgChannelRow
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.sync.IptvMetaKeys

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IptvStoreTest {
    private val database = IptvDatabase(ApplicationProvider.getApplicationContext(), null)
    private val store = IptvStore(database, TestSecretBox())

    @AfterTest
    fun tearDown() = store.close()

    private fun ch(id: String, sort: Int, group: String? = "G", tvgId: String? = null, xtreamId: String? = null) =
        IptvChannel(sourceId = "s1", id = id, name = "Name $id", sortIndex = sort, group = group, url = "http://x.example/$id", tvgId = tvgId, xtreamId = xtreamId)

    @Test
    fun sourcesAreEncryptedAndScoped() {
        val a = m3uSource("http://h.example", id = "a", scope = "scope-a")
        val b = xtreamSource("http://h.example", id = "b", scope = "scope-b")
        store.putSource(a)
        store.putSource(b)
        assertEquals(listOf("a"), store.sources("scope-a").map { it.id })
        assertEquals(listOf("b"), store.sources("scope-b").map { it.id })
        assertEquals("secret", store.source("b")!!.config.xtreamPassword)
        assertEquals(2, store.allSources().size)
        store.setSourceEnabled("a", false)
        assertEquals(false, store.source("a")!!.enabled)
    }

    @Test
    fun stagingSwapsAndFailedImportKeepsOldRows() {
        store.replaceChannels("s1", listOf(ch("a", 0), ch("b", 1)), listOf(IptvGroup("s1", IptvGroupKind.LIVE, "G", "G", 0)))
        assertEquals(2, store.channelCount("s1"))
        // A started but never committed import leaves the old channels.
        store.beginChannelImport("s1")
        store.stageChannels("s1", listOf(ch("c", 0)))
        assertEquals(2, store.channelCount("s1"))
        assertEquals(1, store.stagedChannelCount("s1"))
        store.commitChannelImport("s1", emptyList())
        assertEquals(listOf("c"), store.channels("s1").map { it.id })
        assertEquals(0, store.stagedChannelCount("s1"))
    }

    @Test
    fun overridesGroupsAndGuideKeys() {
        store.replaceChannels(
            "s1",
            listOf(ch("a", 0, "News", tvgId = "a.tv"), ch("b", 1, "Sport", xtreamId = "77"), ch("c", 2, "Sport")),
            listOf(IptvGroup("s1", IptvGroupKind.LIVE, "News", "News", 0), IptvGroup("s1", IptvGroupKind.LIVE, "Sport", "Sport", 1)),
        )
        store.setChannelOverride("s1", "a", IptvChannelOverride(name = "Renamed", number = "7", epgId = "manual.tv", shiftMinutes = 30))
        val a = store.channel("s1", "a")!!
        assertEquals("Renamed", a.name)
        assertEquals("Name a", a.originalName)
        assertEquals("7", a.number)
        assertEquals("manual.tv", a.guideKey)
        assertEquals(30, a.shiftMinutes)
        assertEquals("xs:77", store.channel("s1", "b")!!.guideKey)
        store.setChannelOverride("s1", "a", IptvChannelOverride())
        assertNull(store.channelOverride("s1", "a"))

        store.setGroupHidden("s1", IptvGroupKind.LIVE, "News", true)
        store.setGroupHidden("s1", IptvGroupKind.LIVE, "News", false)
        store.setGroupOrder("s1", IptvGroupKind.LIVE, listOf("Sport", "News"))
        val groups = store.groups("s1", IptvGroupKind.LIVE)
        assertEquals(listOf("Sport", "News"), groups.map { it.id })
        assertEquals(listOf(2, 1), groups.map { it.count })
        assertEquals(false, groups.last().hidden)

        store.setChannelEpgIds("s1", mapOf("a" to "a.tv"))
        assertEquals(listOf("a", "b"), store.channelIdsByEpg("s1", setOf("a.tv", "xs:77")))
        assertEquals(listOf("c"), store.searchChannels("s1", "name c").map { it.id })
        val keys = ArrayList<String>()
        store.forEachChannelGuideKey("s1", pageSize = 2) { keys += it.id }
        assertEquals(listOf("a", "b", "c"), keys)
    }

    @Test
    fun programmesWindowsSearchAndPerChannelGuide() {
        val p1 = IptvProgramme("k1", 1000, 2000, "Morning News")
        val p2 = IptvProgramme("k1", 2000, 3000, "Quiz")
        val p3 = IptvProgramme("k2", 1500, 2500, "News Hour")
        store.beginProgrammeImport("s1")
        store.stageProgrammes("s1", listOf(p1, p2, p3, p1))
        assertEquals(3, store.commitProgrammeImport("s1"), "duplicates are dropped")
        assertEquals(listOf("Morning News", "News Hour"), store.programmes("s1", 1200, 1600).map { it.title })
        assertEquals(listOf("Quiz"), store.programmes("s1", 2100, 2200, setOf("k1")).map { it.title })
        assertEquals(listOf("Morning News", "News Hour"), store.searchProgrammes("s1", "news", 0).map { it.title })
        assertTrue(store.hasProgrammes("s1", "k2", 2000, 2100))
        store.putChannelProgrammes("s1", "x9", "xs:9", listOf(IptvProgramme("xs:9", 1000, 4600, "Table")), fetchedAtSec = 1234)
        assertEquals(1234L, store.guideFetchedAt("s1", "x9"))
        assertEquals(4, store.programmeCount("s1"))
        // A guide refresh clears the per-channel marks.
        store.beginProgrammeImport("s1")
        store.commitProgrammeImport("s1")
        assertNull(store.guideFetchedAt("s1", "x9"))

        store.replaceEpgChannels("s1", listOf(IptvEpgChannelRow("k1", "One", "one", null), IptvEpgChannelRow("k1", "One HD", "one", null)))
        assertEquals(mapOf("k1" to "One"), store.epgChannels("s1").names)
    }

    @Test
    fun favouritesRecentsProgressRemindersRecordingsRulesMeta() {
        store.setFavoriteChannelIds("s1", listOf("b", "a"))
        assertEquals(listOf("b", "a"), store.favoriteChannelIds("s1"))
        for (i in 0 until 35) store.addRecent("s1", "c$i", 1000L + i)
        val recents = store.recents("s1")
        assertEquals(30, recents.size)
        assertEquals("c34", recents.first().first)

        store.saveProgress(IptvProgress("s1", "m1", 5000, 10000, false, 99, mapOf("title" to "Movie")))
        assertEquals("Movie", store.progress("s1", "m1")!!.meta["title"])
        assertEquals(listOf("m1"), store.inProgress("s1").map { it.itemId })

        store.addReminder(IptvReminder("s1", "a", 100, 200, "Show"))
        assertEquals(1, store.reminders("s1", 50).size)
        store.removeReminder("s1", "a", 100)
        assertTrue(store.reminders("s1").isEmpty())

        val rec = IptvRecording("r1", "s1", "a", "A", "Show", 100, 200, IptvRecordingState.SCHEDULED, ruleId = "rule1")
        store.putRecording(rec)
        store.putRecording(rec.copy(state = IptvRecordingState.COMPLETED, path = "/tmp/x.ts", bytes = 42))
        assertEquals(IptvRecordingState.COMPLETED, store.recording("r1")!!.state)
        store.putRule(IptvRecordingRule("rule1", "s1", "Show", "a", "A", keepLast = 3, createdAtSec = 1))
        assertEquals(3, store.rules("s1").single().keepLast)

        store.recordSync("s1", "playlist", ok = false, error = "HTTP 500", nowMs = 10)
        assertEquals("HTTP 500", store.syncRecord("s1", "playlist").error)
        store.recordSync("s1", "playlist", ok = true, count = 5, nowMs = 20)
        assertEquals(20L, store.syncRecord("s1", "playlist").lastSuccessMs)
        store.putMeta("s1", "k", "v")
        assertEquals("v", store.meta("s1", "k"))

        store.putSource(m3uSource("http://h.example", id = "s1"))
        store.deleteSource("s1")
        assertNull(store.source("s1"))
        assertTrue(store.favoriteChannelIds("s1").isEmpty())
        assertNull(store.recording("r1"))
        assertNull(store.meta("s1", "k"))
        assertNotNull(store.syncRecord("s1", "playlist"))
    }

    private fun rawText(table: String): String = database.writableDatabase.rawQuery("SELECT * FROM $table", null).use { c ->
        buildString { while (c.moveToNext()) for (i in 0 until c.columnCount) if (c.getType(i) == android.database.Cursor.FIELD_TYPE_STRING) appendLine(c.getString(i)) }
    }

    private val secretChannel = ch("a", 0).copy(
        url = "http://x.example/live/user/pass123/1.ts",
        headers = mapOf("Cookie" to "pass123"),
        catchupSource = "http://x.example/pass123/{utc}",
    )

    @Test
    fun addressesAreSealedAndOnlyOpenedForPlayback() {
        store.replaceChannels("s1", listOf(secretChannel), emptyList())
        store.replaceVod("s1", IptvGroupKind.MOVIE, listOf(IptvVodRow("s1", IptvGroupKind.MOVIE, "m", "Film", 0, url = "http://x.example/pass123.mkv")), emptyList())
        store.putSecretMeta("s1", IptvMetaKeys.HEADER_EPG, "http://x.example/epg?p=pass123")
        for (table in listOf("channels", "vod", "source_meta")) assertTrue("pass123" !in rawText(table), "$table holds an address in the clear")

        val played = store.channel("s1", "a")!!
        assertEquals(secretChannel.url, played.url)
        assertEquals(secretChannel.headers, played.headers)
        assertEquals(secretChannel.catchupSource, played.catchupSource)
        assertEquals("", store.channels("s1").single().url, "lists carry no address")
        assertEquals("http://x.example/pass123.mkv", store.vodRow("s1", IptvGroupKind.MOVIE, "m")!!.url)
        assertEquals("http://x.example/epg?p=pass123", store.secretMeta("s1", IptvMetaKeys.HEADER_EPG))
        // After a restart the stored row key opens them again.
        assertEquals(secretChannel.url, IptvStore(database, TestSecretBox()).channel("s1", "a")!!.url)
    }

    @Test
    fun addressesOfAnEarlierBuildAreSealedOnce() {
        store.putSource(m3uSource("http://h.example", id = "s1"))
        store.replaceChannels("s1", (0 until 1200).map { ch("c$it", it) }, emptyList())
        val db = database.writableDatabase
        db.execSQL("UPDATE channels SET url = 'http://x.example/pass123/' || id, headers = '{\"Cookie\":\"pass123\"}'")
        store.putMeta("s1", IptvMetaKeys.HEADER_EPG, "http://x.example/epg?p=pass123")
        assertEquals("http://x.example/pass123/c7", store.channel("s1", "c7")!!.url, "readable before it is sealed")
        store.sealPlainRows()
        assertTrue("pass123" !in rawText("channels") + rawText("source_meta"))
        assertEquals("http://x.example/pass123/c1199", store.channel("s1", "c1199")!!.url)
        assertEquals(mapOf("Cookie" to "pass123"), store.channel("s1", "c0")!!.headers)
        assertEquals("http://x.example/epg?p=pass123", store.secretMeta("s1", IptvMetaKeys.HEADER_EPG))
    }

    @Test
    fun aKeystoreThatFailsForAMomentDoesNotCostTheRowKey() {
        store.replaceChannels("s1", listOf(secretChannel), emptyList())
        val plain = TestSecretBox()
        fun box(failure: Exception) = object : org.siloserver.silo.common.iptv.store.IptvSecretBox {
            var fail = true
            override fun encrypt(plain0: ByteArray) = plain.encrypt(plain0)
            override fun decrypt(sealed: ByteArray) = if (fail) throw failure else plain.decrypt(sealed)
        }
        val busy = box(java.security.InvalidKeyException("busy"))
        val again = IptvStore(database, busy)
        assertEquals("", again.channel("s1", "a")!!.url)
        busy.fail = false
        assertEquals(secretChannel.url, again.channel("s1", "a")!!.url)
        // A tag that doesn't fit means the key is gone for good: rows are written with a new one.
        val lost = IptvStore(database, box(javax.crypto.AEADBadTagException()))
        lost.replaceChannels("s1", listOf(secretChannel), emptyList())
        assertEquals(secretChannel.url, lost.channel("s1", "a")!!.url)
    }
}
