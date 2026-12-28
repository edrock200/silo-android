package org.siloserver.silo.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.siloserver.silo.model.playback.PlayerSubtitleInfo

class StoredSubtitleRowTest {
    @Test
    fun aPlansRowIsFoundByTheStoredSubtitlesId() {
        val rows = listOf(
            PlayerSubtitleInfo(index = 0, url = "/stream/s/subtitles/0.vtt?file_id=9", serverTrackId = "file:9:subtitle:0"),
            PlayerSubtitleInfo(index = 1, url = "/stream/s/subtitles/1.vtt?file_id=9&downloaded_subtitle_id=12"),
            PlayerSubtitleInfo(index = 2, url = "", syncKey = "stored-31"),
            PlayerSubtitleInfo(index = 3, url = "", downloadId = 40),
        )
        assertEquals(1, storedSubtitleRow(rows, 12)?.index)
        assertEquals(2, storedSubtitleRow(rows, 31)?.index)
        assertEquals(3, storedSubtitleRow(rows, 40)?.index)
        assertNull(storedSubtitleRow(rows, 9))
        assertNull(storedSubtitleRow(rows, 1))
    }
}
