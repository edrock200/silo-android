package org.siloserver.silo.common.iptv

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.siloserver.silo.common.iptv.store.IptvDatabase
import org.siloserver.silo.common.iptv.store.IptvSecretBox
import org.siloserver.silo.common.iptv.store.IptvStore
import androidx.test.core.app.ApplicationProvider

/**
 * A fake IPTV provider on MockWebServer (port of Plezilo's `fake_iptv_server.dart`):
 * Xtream `player_api.php` (every action used), `xmltv.php`, `/playlist.m3u`,
 * `/epg.xml`, `/epg.xml.gz` and dummy TS streams. Every name and address is made up.
 */
class FakeIptvProvider(
    val username: String = "demo",
    val password: String = "secret",
    var channelCount: Int = 6,
) {
    private val server = MockWebServer()
    val requests = CopyOnWriteArrayList<HttpUrl>()

    var refuseLogin = false
    var failEverything = false
    var syntheticMovies: Int? = null
    var xmltvStatus = 200
    var xmltvEmpty = false
    var xmltvGzipNoHeader = false
    var simpleTableEmpty = false
    var truncateLists = false
    var extraM3u = ""
    var extraGuide = ""

    /** `player_api.php` actions answered with this raw body instead (e.g. `[]`, `null`, empty). */
    val rawAnswers = HashMap<String, String>()

    /** The guide's day: programmes run on the hour from 6 hours before [nowMs]. */
    var nowMs: Long = 1_795_000_000_000L // 2026-11-17T…Z, fixed

    val base: String get() = server.url("/").toString().trimEnd('/')

    fun start(): FakeIptvProvider {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = respond(request.requestUrl!!)
        }
        server.start()
        return this
    }

    fun close() = server.shutdown()

    fun actions(action: String) = requests.count { it.encodedPath == "/player_api.php" && it.queryParameter("action") == action }

    private fun hourStartSec(): Long = (nowMs / 1000) / 3600 * 3600

    fun m3u(): String {
        val b = StringBuilder("#EXTM3U url-tvg=\"$base/epg.xml.gz\" catchup=\"shift\" catchup-days=\"3\"\n")
        for (i in 1..channelCount) {
            b.append("#EXTINF:-1 tvg-id=\"ch$i.fake\" tvg-name=\"Channel $i\" tvg-logo=\"$base/logo/$i.png\" ")
                .append("tvg-chno=\"${100 + i}\" group-title=\"${if (i % 2 == 1) "News" else "Sport"}\",Channel $i HD\n")
                .append("#EXTVLCOPT:http-user-agent=FakePlayer/1.0\n")
                .append("$base/stream/$i.ts\n")
        }
        b.append(extraM3u)
        return b.toString()
    }

    fun xmltv(): String {
        val b = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tv generator-info-name=\"fake\">\n")
        for (i in 1..channelCount) {
            b.append("<channel id=\"ch$i.fake\"><display-name>Channel $i</display-name><icon src=\"$base/logo/$i.png\"/></channel>\n")
        }
        val start = hourStartSec() - 6 * 3600
        for (i in 1..channelCount) {
            for (h in 0 until 24) {
                val s = start + h * 3600L
                b.append("<programme start=\"${xmltvTime(s)}\" stop=\"${xmltvTime(s + 3600)}\" channel=\"ch$i.fake\">")
                    .append("<title lang=\"en\">Show $h on $i</title><desc>About show $h &amp; more.</desc>")
                    .append("<category>Talk</category><episode-num system=\"xmltv_ns\">0.$h.</episode-num></programme>\n")
            }
        }
        b.append(extraGuide).append("</tv>\n")
        return b.toString()
    }

    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())

    private fun account(): JsonObject = buildJsonObject {
        put("user_info", buildJsonObject {
            put("username", username)
            put("auth", if (refuseLogin) 0 else 1)
            put("status", if (refuseLogin) "Disabled" else "Active")
            put("exp_date", "${nowMs / 1000 + 30 * 86400}")
            put("is_trial", "0")
            put("active_cons", "0")
            put("created_at", "1700000000")
            put("max_connections", "2")
            put("allowed_output_formats", buildJsonArray { add(JsonPrimitive("m3u8")); add(JsonPrimitive("ts")) })
        })
        put("server_info", buildJsonObject {
            put("timezone", "Europe/London")
            put("timestamp_now", nowMs / 1000)
            put("time_now", localTime(nowMs / 1000))
        })
    }

    private fun api(action: String?, q: HttpUrl): JsonElement = when (action) {
        null -> account()
        "get_live_categories" -> buildJsonArray {
            add(buildJsonObject { put("category_id", "1"); put("category_name", "News"); put("parent_id", 0) })
            add(buildJsonObject { put("category_id", "2"); put("category_name", "Sport"); put("parent_id", 0) })
        }
        "get_live_streams" -> buildJsonArray {
            for (i in 1..channelCount) {
                add(buildJsonObject {
                    put("num", i)
                    put("name", "Channel $i")
                    put("stream_type", "live")
                    put("stream_id", 1000 + i)
                    put("stream_icon", "$base/logo/$i.png")
                    put("epg_channel_id", "ch$i.fake")
                    put("category_id", if (i % 2 == 1) "1" else "2")
                    put("tv_archive", if (i == 1) 1 else 0)
                    put("tv_archive_duration", if (i == 1) "5" else "0")
                })
            }
        }
        "get_vod_categories" -> buildJsonArray {
            add(buildJsonObject { put("category_id", "10"); put("category_name", "Action") })
            add(buildJsonObject { put("category_id", "11"); put("category_name", "Drama") })
        }
        "get_vod_streams" -> buildJsonArray {
            val synthetic = syntheticMovies
            if (synthetic != null) {
                for (i in 1..synthetic) add(buildJsonObject {
                    put("name", "Synthetic movie $i"); put("stream_id", 100000 + i); put("rating", "7")
                    put("added", "${1700000000 + i}"); put("category_id", if (i % 2 == 0) "10" else "11")
                    put("container_extension", "mp4")
                })
            } else {
                for (i in 1..4) add(buildJsonObject {
                    put("num", i)
                    put("name", "Movie $i (20${10 + i})")
                    put("stream_type", "movie")
                    put("stream_id", 2000 + i)
                    put("stream_icon", "$base/poster/m$i.jpg")
                    put("rating", "${5 + i}.5")
                    put("added", "${1700000000 + i * 1000}")
                    put("category_id", if (i <= 2) "10" else "11")
                    put("container_extension", "mkv")
                })
            }
        }
        "get_vod_info" -> buildJsonObject {
            val id = q.queryParameter("vod_id")!!.toInt()
            put("info", buildJsonObject {
                put("name", "Movie ${id - 2000}")
                put("movie_image", "$base/poster/m.jpg")
                put("backdrop_path", buildJsonArray { add(JsonPrimitive("$base/backdrop/m.jpg")) })
                put("plot", "A made-up plot.")
                put("cast", "Actor One, Actor Two")
                put("director", "Director One")
                put("genre", "Action / Drama")
                put("releasedate", "2012-05-01")
                put("duration_secs", 5400)
                put("rating", "7.1")
                put("youtube_trailer", "abcdefghijk")
                put("tmdb_id", "1234")
            })
            put("movie_data", buildJsonObject {
                put("stream_id", id); put("name", "Movie"); put("container_extension", "mkv"); put("category_id", "10")
            })
        }
        "get_series_categories" -> buildJsonArray {
            add(buildJsonObject { put("category_id", "20"); put("category_name", "Comedy") })
        }
        "get_series" -> buildJsonArray {
            add(buildJsonObject {
                put("name", "Series One"); put("series_id", 3001); put("cover", "$base/poster/s1.jpg"); put("plot", "Made up.")
                put("genre", "Comedy"); put("releaseDate", "2020-01-01"); put("rating", "8"); put("last_modified", "1700000500")
                put("category_id", "20")
            })
        }
        "get_series_info" -> buildJsonObject {
            put("info", buildJsonObject {
                put("name", "Series One"); put("cover", "$base/poster/s1.jpg"); put("plot", "Made up."); put("genre", "Comedy")
                put("releaseDate", "2020-01-01"); put("category_id", "20")
                put("backdrop_path", buildJsonArray { add(JsonPrimitive("$base/backdrop/s1.jpg")) })
            })
            put("seasons", buildJsonArray {
                add(buildJsonObject { put("season_number", 1); put("name", "Season 1") })
                add(buildJsonObject { put("season_number", 2); put("name", "Season 2") })
            })
            put("episodes", buildJsonObject {
                put("1", buildJsonArray {
                    add(buildJsonObject {
                        put("id", "4002"); put("episode_num", 2); put("title", "Second"); put("container_extension", "mp4"); put("season", 1)
                        put("info", buildJsonObject { put("duration_secs", 1500) })
                    })
                    add(buildJsonObject {
                        put("id", "4001"); put("episode_num", 1); put("title", "Pilot"); put("container_extension", "mp4"); put("season", 1)
                        put("info", buildJsonObject { put("duration_secs", 1500); put("plot", "First.") })
                    })
                })
                put("2", buildJsonArray {
                    add(buildJsonObject {
                        put("id", "4003"); put("episode_num", 1); put("title", "Return"); put("container_extension", "mkv"); put("season", 2)
                        put("info", buildJsonObject {})
                    })
                })
            })
        }
        "get_short_epg" -> {
            val start = nowMs / 1000 - 600
            buildJsonObject {
                put("epg_listings", buildJsonArray {
                    add(buildJsonObject {
                        put("title", b64("Short Now")); put("description", b64("Now desc"))
                        put("start_timestamp", "$start"); put("stop_timestamp", "${start + 1800}")
                    })
                    add(buildJsonObject {
                        put("title", b64("Short Next")); put("description", "")
                        put("start_timestamp", "${start + 1800}"); put("stop_timestamp", "${start + 3600}")
                    })
                })
            }
        }
        "get_simple_data_table" -> {
            val id = q.queryParameter("stream_id").orEmpty()
            val hour = hourStartSec()
            buildJsonObject {
                put("epg_listings", buildJsonArray {
                    if (!simpleTableEmpty) {
                        for (h in -3 until 6) add(buildJsonObject {
                            put("title", b64("Table $id at $h"))
                            put("description", b64("From the table"))
                            put("start", localTime(hour + h * 3600L))
                            put("end", localTime(hour + (h + 1) * 3600L))
                        })
                    }
                })
            }
        }
        else -> JsonArray(emptyList())
    }

    private fun json(body: String) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)

    fun respond(url: HttpUrl): MockResponse {
        requests += url
        if (failEverything) return MockResponse().setResponseCode(500)
        val path = url.encodedPath
        val authorised = url.queryParameter("username") == username && url.queryParameter("password") == password
        return when {
            path == "/player_api.php" -> {
                val action = url.queryParameter("action")
                val raw = rawAnswers[action]
                if (raw != null && authorised) {
                    json(raw)
                } else if (truncateLists && action in setOf("get_live_streams", "get_vod_streams", "get_series")) {
                    val full = api(action, url).toString()
                    json(full.substring(0, full.length / 2))
                } else if (!authorised) {
                    json("""{"user_info":{"auth":0}}""")
                } else {
                    json(api(action, url).toString())
                }
            }
            path == "/xmltv.php" -> when {
                !authorised -> MockResponse().setResponseCode(401)
                xmltvStatus != 200 -> MockResponse().setResponseCode(xmltvStatus).setBody("<html>Not found</html>")
                xmltvEmpty -> MockResponse().setResponseCode(200).setHeader("Content-Type", "application/xml")
                xmltvGzipNoHeader -> MockResponse().setResponseCode(200).setHeader("Content-Type", "application/xml").setBody(Buffer().write(gzip(xmltv())))
                else -> MockResponse().setResponseCode(200).setHeader("Content-Type", "application/xml").setBody(xmltv())
            }
            path == "/playlist.m3u" -> MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/x-mpegurl").setBody(m3u())
            path == "/epg.xml" -> MockResponse().setResponseCode(200).setBody(xmltv())
            path == "/epg.xml.gz" -> MockResponse().setResponseCode(200).setHeader("Content-Type", "application/gzip").setBody(Buffer().write(gzip(xmltv())))
            path.startsWith("/stream/") || path.startsWith("/live/") || path.startsWith("/timeshift/") ->
                MockResponse().setResponseCode(200).setHeader("Content-Type", "video/mp2t")
                    .setBody(Buffer().write(ByteArray(188 * 4) { if (it % 188 == 0) 0x47 else 0 }))
            else -> MockResponse().setResponseCode(404)
        }
    }

    companion object {
        fun xmltvTime(sec: Long): String {
            val f = IptvTime.fields(sec)
            return "${f[0]}${IptvTime.two(f[1])}${IptvTime.two(f[2])}${IptvTime.two(f[3])}${IptvTime.two(f[4])}${IptvTime.two(f[5])} +0000"
        }

        fun localTime(sec: Long): String {
            val f = IptvTime.fields(sec)
            return "${f[0]}-${IptvTime.two(f[1])}-${IptvTime.two(f[2])} ${IptvTime.two(f[3])}:${IptvTime.two(f[4])}:${IptvTime.two(f[5])}"
        }

        fun gzip(text: String): ByteArray {
            val out = ByteArrayOutputStream()
            GZIPOutputStream(out).use { it.write(text.toByteArray()) }
            return out.toByteArray()
        }
    }
}

/** A secret box for tests (Robolectric has no AndroidKeyStore): a reversible byte flip, not encryption. */
class TestSecretBox : IptvSecretBox {
    override fun encrypt(plain: ByteArray) = ByteArray(plain.size + 1) { if (it == 0) 7 else (plain[it - 1].toInt() xor 0x5a).toByte() }
    override fun decrypt(sealed: ByteArray): ByteArray {
        require(sealed.isNotEmpty() && sealed[0].toInt() == 7)
        return ByteArray(sealed.size - 1) { (sealed[it + 1].toInt() xor 0x5a).toByte() }
    }
}

/** A fresh in-memory IPTV store. */
fun memoryIptvStore(): IptvStore = IptvStore(IptvDatabase(ApplicationProvider.getApplicationContext(), null), TestSecretBox())

fun m3uSource(base: String, id: String = "iptv-test-m3u", scope: String = "scope-a", shift: Int = 0, epgUrls: List<String> = emptyList()) =
    IptvSource(
        id = id,
        scopeKey = scope,
        sortIndex = 0,
        enabled = true,
        createdAtMs = 0,
        config = IptvSourceConfig(type = IptvSourceType.M3U_URL, name = "Test playlist", m3uUrl = "$base/playlist.m3u", epgShiftMinutes = shift, epgUrls = epgUrls),
    )

fun xtreamSource(base: String, id: String = "iptv-test-xc", scope: String = "scope-a", password: String = "secret", includeVod: Boolean = true) =
    IptvSource(
        id = id,
        scopeKey = scope,
        sortIndex = 0,
        enabled = true,
        createdAtMs = 0,
        config = IptvSourceConfig(
            type = IptvSourceType.XTREAM,
            name = "Test Xtream",
            xtreamServer = base,
            xtreamUsername = "demo",
            xtreamPassword = password,
            includeVod = includeVod,
        ),
    )
