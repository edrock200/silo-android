package org.siloserver.silo.common.iptv.xtream

import android.util.Base64 as AndroidBase64
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvTime
import org.siloserver.silo.common.iptv.live.IptvCatchup
import org.siloserver.silo.common.iptv.parse.IptvFormatException
import org.siloserver.silo.common.iptv.parse.JsonArraySplitter

/** The provider refused the login (`user_info.auth` 0, or HTTP 401/403). */
class XtreamAuthException(val status: String? = null) : IOException("login refused")

/** An Xtream request failed (transport, HTTP status or unreadable answer). [message] holds no address. */
class XtreamRequestException(override val message: String, val statusCode: Int? = null) : IOException(message)

/** Server address and login of an Xtream Codes compatible service. */
class XtreamCredentials(baseUrl: String, val username: String, val password: String) {
    val baseUrl: String = normaliseBaseUrl(baseUrl)

    companion object {
        /**
         * `host`, `host:port/`, `http://host/player_api.php?…` or `…/get.php?…`
         * → `http(s)://host[:port][/prefix]` without a trailing slash.
         */
        fun normaliseBaseUrl(raw: String): String {
            var text = raw.trim()
            if (text.isEmpty()) return text
            if (!text.contains("://")) text = "http://$text"
            val url = text.toHttpUrlOrNull() ?: return text
            var segments = url.pathSegments.filter { it.isNotEmpty() }
            if (segments.isNotEmpty() && segments.last().endsWith(".php")) segments = segments.dropLast(1)
            val path = if (segments.isEmpty()) "" else "/" + segments.joinToString("/")
            val port = if (url.port != HttpUrl.defaultPort(url.scheme) || text.substringAfter("://").substringBefore('/').contains(':')) ":${url.port}" else ""
            return "${url.scheme}://${url.host}$port$path"
        }

        /** The login of a `get.php?username=&password=` M3U address, or null. */
        fun fromM3uUrl(url: String): XtreamCredentials? {
            val parsed = url.trim().toHttpUrlOrNull() ?: return null
            if (!parsed.encodedPath.endsWith("get.php")) return null
            val user = parsed.queryParameter("username")
            val pass = parsed.queryParameter("password")
            if (user.isNullOrEmpty() || pass.isNullOrEmpty()) return null
            return XtreamCredentials(url, user, pass)
        }
    }
}

/** `player_api.php` without an action: `user_info` and `server_info`. Also the stored form (meta `xtream_account`). */
@Serializable
data class XtreamAccount(
    val auth: Boolean = true,
    /** `Active`, `Expired`, `Banned`, `Disabled`… */
    val status: String? = null,
    val expiresAtMs: Long? = null,
    val isTrial: Boolean = false,
    val maxConnections: Int? = null,
    val activeConnections: Int? = null,
    val createdAtMs: Long? = null,
    val allowedOutputFormats: List<String> = emptyList(),
    val message: String? = null,
    val serverTimezone: String? = null,
    /** The server clock's offset from UTC (archive addresses use its local time). */
    val serverOffsetMinutes: Int? = null,
) {
    val isActive: Boolean get() = auth && (status == null || status.equals("active", ignoreCase = true))

    companion object {
        fun fromJson(json: JsonObject): XtreamAccount {
            val user = json["user_info"] as? JsonObject ?: JsonObject(emptyMap())
            val server = json["server_info"] as? JsonObject ?: JsonObject(emptyMap())
            val authRaw = user["auth"]
            val auth = !(authRaw is JsonPrimitive && (authRaw.content == "0" || authRaw.content == "false"))
            var offset: Int? = null
            val nowTs = xtreamLong(server["timestamp_now"])
            val local = IptvTime.parseLocalDateTime(xtreamString(server["time_now"]))
            if (nowTs != null && local != null) {
                val minutes = Math.round((local - nowTs) / 60.0).toInt()
                // Quarter hours: the two values are read a moment apart.
                offset = Math.round(minutes / 15.0).toInt() * 15
            }
            return XtreamAccount(
                auth = auth,
                status = xtreamString(user["status"]),
                expiresAtMs = xtreamLong(user["exp_date"])?.takeIf { it > 0 }?.times(1000),
                isTrial = xtreamBool(user["is_trial"]),
                maxConnections = xtreamLong(user["max_connections"])?.toInt(),
                activeConnections = xtreamLong(user["active_cons"])?.toInt(),
                createdAtMs = xtreamLong(user["created_at"])?.takeIf { it > 0 }?.times(1000),
                allowedOutputFormats = (user["allowed_output_formats"] as? JsonArray)
                    ?.mapNotNull { xtreamString(it) } ?: emptyList(),
                message = xtreamString(user["message"]),
                serverTimezone = xtreamString(server["timezone"]),
                serverOffsetMinutes = offset,
            )
        }
    }
}

data class XtreamCategory(val id: String, val name: String, val parentId: String? = null)

/** One `get_short_epg` / `get_simple_data_table` listing (epoch seconds). */
data class XtreamEpgEntry(
    val title: String,
    val start: Long,
    val stop: Long,
    val description: String? = null,
    val hasArchive: Boolean = false,
    val epgId: String? = null,
)

fun xtreamString(v: JsonElement?): String? {
    if (v == null || v is JsonNull || v !is JsonPrimitive) return null
    val s = v.content.trim()
    return if (s.isEmpty() || s == "null") null else s
}

fun xtreamLong(v: JsonElement?): Long? {
    val p = v as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    p.longOrNull?.let { return it }
    val text = p.content.trim()
    return text.toLongOrNull() ?: text.toDoubleOrNull()?.let { Math.round(it) }
}

fun xtreamDouble(v: JsonElement?): Double? {
    val p = v as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    return p.doubleOrNull ?: p.content.trim().toDoubleOrNull()
}

fun xtreamBool(v: JsonElement?): Boolean {
    val p = v as? JsonPrimitive ?: return false
    if (p is JsonNull) return false
    p.booleanOrNull?.let { return it }
    return p.content == "1" || p.content == "true"
}

/** Base64 text (Xtream encodes guide titles and descriptions); plain text passes through. */
fun xtreamMaybeBase64(raw: String?): String {
    if (raw.isNullOrEmpty()) return ""
    val t = raw.trim()
    if (!BASE64.matches(t)) return raw
    return try {
        val bytes = AndroidBase64.decode(t, AndroidBase64.DEFAULT) ?: return raw
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: IllegalArgumentException) {
        raw
    } catch (_: CharacterCodingException) {
        raw
    }
}

private val BASE64 = Regex("""[A-Za-z0-9+/]*={0,2}""")

/**
 * Client of an Xtream Codes compatible `player_api.php` (port of
 * `xtream_api.dart`). Every request carries the login in its query string:
 * never log a URL. Blocking calls: run on [kotlinx.coroutines.Dispatchers.IO].
 */
class XtreamApi(
    val credentials: XtreamCredentials,
    private val client: OkHttpClient,
    private val userAgent: String? = null,
    private val maxListRows: Int = DEFAULT_MAX_LIST_ROWS,
) {
    private fun request(url: HttpUrl): Request = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .header("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: "Silo")
        .build()

    fun apiUrl(params: Map<String, String> = emptyMap()): HttpUrl {
        val builder = ("${credentials.baseUrl}/player_api.php").toHttpUrlOrNull()?.newBuilder()
            ?: throw XtreamRequestException("bad address")
        builder.addQueryParameter("username", credentials.username)
        builder.addQueryParameter("password", credentials.password)
        params.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build()
    }

    fun xmltvUrl(): String {
        val builder = ("${credentials.baseUrl}/xmltv.php").toHttpUrlOrNull()?.newBuilder()
            ?: return "${credentials.baseUrl}/xmltv.php"
        builder.addQueryParameter("username", credentials.username)
        builder.addQueryParameter("password", credentials.password)
        return builder.build().toString()
    }

    private fun execute(action: String, url: HttpUrl): Response {
        try {
            return client.newCall(request(url)).execute()
        } catch (e: InterruptedIOException) {
            IptvLog.w("xtream $action timed out")
            throw XtreamRequestException("timeout")
        } catch (e: IOException) {
            IptvLog.w("xtream $action failed (${e.javaClass.simpleName})")
            throw XtreamRequestException("connection failed (${e.javaClass.simpleName})")
        }
    }

    private fun checkStatus(action: String, response: Response) {
        val code = response.code
        if (code == 401 || code == 403) {
            response.close()
            IptvLog.w("xtream $action refused HTTP $code")
            throw XtreamAuthException("HTTP $code")
        }
        if (code >= 400) {
            response.close()
            IptvLog.w("xtream $action answered HTTP $code")
            throw XtreamRequestException("HTTP $code", statusCode = code)
        }
    }

    /** A small answer, decoded whole. Blocking. */
    fun get(params: Map<String, String>): JsonElement? {
        val action = params["action"] ?: "account"
        val response = execute(action, apiUrl(params))
        checkStatus(action, response)
        val body = try {
            response.body?.bytes()?.let { String(it, Charsets.UTF_8).trim() }.orEmpty()
        } catch (e: InterruptedIOException) {
            throw XtreamRequestException("timeout")
        } catch (e: IOException) {
            throw XtreamRequestException("connection failed (${e.javaClass.simpleName})")
        } finally {
            response.close()
        }
        if (body.isEmpty()) return null
        return try {
            Json.parseToJsonElement(body)
        } catch (e: Exception) {
            IptvLog.w("xtream $action answered something other than JSON")
            throw XtreamRequestException("not json")
        }
    }

    /** Account and server details. Throws [XtreamAuthException] when the login is refused. */
    fun account(): XtreamAccount {
        val data = get(emptyMap()) as? JsonObject ?: throw XtreamAuthException("no user_info")
        val account = XtreamAccount.fromJson(data)
        if (!account.auth) throw XtreamAuthException(account.status)
        return account
    }

    private fun categories(action: String): List<XtreamCategory> {
        val data = get(mapOf("action" to action)) as? JsonArray ?: return emptyList()
        return data.mapNotNull { row ->
            val obj = row as? JsonObject ?: return@mapNotNull null
            val id = xtreamString(obj["category_id"]) ?: return@mapNotNull null
            XtreamCategory(id, xtreamString(obj["category_name"]) ?: id, xtreamString(obj["parent_id"]))
        }
    }

    fun liveCategories() = categories("get_live_categories")
    fun vodCategories() = categories("get_vod_categories")
    fun seriesCategories() = categories("get_series_categories")

    /**
     * Rows of a large list (`get_live_streams`, `get_vod_streams`,
     * `get_series`), handed to [onBatch] about [batchSize] at a time while the
     * answer downloads: never held whole. Returns the row count. An answer
     * that ends early throws, so the caller keeps its old data. Call on IO.
     */
    suspend fun forEachRow(
        action: String,
        categoryId: String? = null,
        batchSize: Int = 2000,
        totalTimeoutMs: Long = 15 * 60_000L,
        onBatch: suspend (List<JsonObject>) -> Unit,
    ): Int {
        val params = buildMap {
            put("action", action)
            categoryId?.let { put("category_id", it) }
        }
        val response = execute(action, apiUrl(params))
        checkStatus(action, response)
        val splitter = JsonArraySplitter()
        var batch = ArrayList<JsonObject>(batchSize)
        var rows = 0
        val deadline = System.currentTimeMillis() + totalTimeoutMs
        try {
            response.use { res ->
                val input = res.body?.byteStream() ?: throw XtreamRequestException("not json")
                val buffer = ByteArray(SLICE_BYTES)
                while (!splitter.done) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    for (element in splitter.add(buffer, 0, read)) {
                        val obj = element as? JsonObject ?: continue
                        batch += obj
                        rows++
                    }
                    if (rows > maxListRows) throw XtreamRequestException("too many rows")
                    if (batch.size >= batchSize) {
                        val full = batch
                        batch = ArrayList(batchSize)
                        onBatch(full)
                    }
                    if (System.currentTimeMillis() > deadline) throw XtreamRequestException("timeout")
                }
            }
            splitter.close()
            if (batch.isNotEmpty()) onBatch(batch)
            return rows
        } catch (e: XtreamRequestException) {
            IptvLog.w("xtream $action stopped: ${e.message} after $rows rows")
            throw e
        } catch (e: IptvFormatException) {
            IptvLog.w("xtream $action answered something other than a JSON list (after $rows rows)")
            throw XtreamRequestException("not json")
        } catch (e: InterruptedIOException) {
            IptvLog.w("xtream $action timed out after $rows rows")
            throw XtreamRequestException("timeout")
        } catch (e: IOException) {
            if (e is XtreamAuthException) throw e
            IptvLog.w("xtream $action cut off after $rows rows (${e.javaClass.simpleName})")
            throw XtreamRequestException("connection failed (${e.javaClass.simpleName})")
        }
    }

    /** The whole list (small lists and tests only; imports use [forEachRow]). */
    suspend fun rows(action: String, categoryId: String? = null): List<JsonObject> {
        val all = ArrayList<JsonObject>()
        forEachRow(action, categoryId) { all += it }
        return all
    }

    fun vodInfo(vodId: String): JsonObject? = get(mapOf("action" to "get_vod_info", "vod_id" to vodId)) as? JsonObject

    fun seriesInfo(seriesId: String): JsonObject? =
        get(mapOf("action" to "get_series_info", "series_id" to seriesId)) as? JsonObject

    fun shortEpg(streamId: String, limit: Int = 4, serverOffsetSec: Long = 0): List<XtreamEpgEntry> = parseListings(
        get(mapOf("action" to "get_short_epg", "stream_id" to streamId, "limit" to "$limit")),
        serverOffsetSec,
    )

    /** A channel's full listing (the provider's per-channel guide). */
    fun simpleDataTable(streamId: String, serverOffsetSec: Long = 0): List<XtreamEpgEntry> =
        parseListings(get(mapOf("action" to "get_simple_data_table", "stream_id" to streamId)), serverOffsetSec)

    private fun u() = IptvCatchup.encodeComponent(credentials.username)
    private fun p() = IptvCatchup.encodeComponent(credentials.password)

    fun liveUrl(streamId: String, extension: String = "ts") = "${credentials.baseUrl}/live/${u()}/${p()}/$streamId.$extension"

    fun movieUrl(streamId: String, extension: String?) =
        "${credentials.baseUrl}/movie/${u()}/${p()}/$streamId.${extension?.ifEmpty { null } ?: "mp4"}"

    fun seriesUrl(episodeId: String, extension: String?) =
        "${credentials.baseUrl}/series/${u()}/${p()}/$episodeId.${extension?.ifEmpty { null } ?: "mp4"}"

    fun timeshiftUrl(streamId: String, startSec: Long, durationSec: Long, serverOffsetSec: Long = 0, phpRoute: Boolean = false) =
        IptvCatchup.xtreamTimeshiftUrl(
            base = credentials.baseUrl,
            username = credentials.username,
            password = credentials.password,
            streamId = streamId,
            startSec = startSec,
            durationSec = durationSec,
            serverOffsetSec = serverOffsetSec,
            phpRoute = phpRoute,
        )

    companion object {
        /** Far above any real catalogue; only stops an endless answer. */
        const val DEFAULT_MAX_LIST_ROWS = 5_000_000
        private const val SLICE_BYTES = 32 * 1024

        /**
         * `epg_listings` rows. Times are `start_timestamp`/`stop_timestamp`
         * (UTC epoch), else `start`/`end` (`YYYY-MM-DD hh:mm:ss` in the
         * server's local time, [serverOffsetSec] from UTC).
         */
        fun parseListings(data: JsonElement?, serverOffsetSec: Long = 0): List<XtreamEpgEntry> {
            val rows = ((data as? JsonObject)?.get("epg_listings") as? JsonArray) ?: return emptyList()
            fun local(v: JsonElement?): Long? = IptvTime.parseLocalDateTime(xtreamString(v))?.minus(serverOffsetSec)
            val out = ArrayList<XtreamEpgEntry>()
            for (row in rows) {
                val obj = row as? JsonObject ?: continue
                val start = xtreamLong(obj["start_timestamp"]) ?: local(obj["start"]) ?: continue
                val stop = xtreamLong(obj["stop_timestamp"]) ?: xtreamLong(obj["end_timestamp"])
                    ?: local(obj["end"]) ?: local(obj["stop"]) ?: continue
                val description = xtreamString(obj["description"])
                out += XtreamEpgEntry(
                    title = xtreamMaybeBase64(xtreamString(obj["title"])),
                    description = description?.let(::xtreamMaybeBase64),
                    start = start,
                    stop = stop,
                    hasArchive = xtreamBool(obj["has_archive"]),
                    epgId = xtreamString(obj["epg_id"]) ?: xtreamString(obj["channel_id"]),
                )
            }
            out.sortBy { it.start }
            return out
        }
    }
}
