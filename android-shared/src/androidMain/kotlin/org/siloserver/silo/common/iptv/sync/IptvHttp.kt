package org.siloserver.silo.common.iptv.sync

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.siloserver.silo.common.iptv.IptvSourceConfig
import org.siloserver.silo.common.iptv.xtream.XtreamApi
import org.siloserver.silo.common.iptv.xtream.XtreamCredentials

/**
 * The playlist or guide could not be read. [message] is safe to show and to
 * store (no address, no login).
 */
class IptvSyncException(override val message: String, val authFailed: Boolean = false) : IOException(message)

/**
 * HTTP for IPTV: a plain [OkHttpClient] of its own, without any Silo
 * interceptor, so no Silo credential ever reaches an IPTV host. Requests send
 * the source's User-Agent (default "Silo") and Referer.
 */
class IptvHttp(
    base: OkHttpClient = defaultClient(),
    /** Time for a guide or playlist answer to start (big panels are slow to start a 300 MB guide). */
    firstByteTimeoutMs: Long = 120_000,
    /** Time without a byte after the answer started (no total cap). */
    val stallTimeoutMs: Long = 60_000,
) {
    /** API calls (Xtream `player_api.php`, probes). */
    val client: OkHttpClient = base

    /** Long downloads: playlists and guides. */
    val downloadClient: OkHttpClient = base.newBuilder()
        .readTimeout(firstByteTimeoutMs, TimeUnit.MILLISECONDS)
        .build()

    fun xtream(config: IptvSourceConfig): XtreamApi = XtreamApi(
        XtreamCredentials(config.xtreamServer, config.xtreamUsername, config.xtreamPassword),
        client,
        userAgent = config.userAgent,
    )

    /**
     * The bytes of [address]: http(s), `file://` or a plain path. Throws
     * [IptvSyncException]. The caller closes the stream. Blocking.
     */
    fun open(address: String, config: IptvSourceConfig): InputStream {
        val trimmed = address.trim()
        val scheme = trimmed.substringBefore("://", "").lowercase()
        if (scheme.isEmpty() || scheme == "file") {
            val path = if (scheme == "file") trimmed.removePrefix("file://") else trimmed
            val file = File(path)
            if (!file.isFile) throw IptvSyncException("file not found")
            return FileInputStream(file)
        }
        if (scheme != "http" && scheme != "https") throw IptvSyncException("unsupported address")
        val request = try {
            Request.Builder().url(trimmed).apply {
                config.requestHeaders().forEach { (k, v) -> header(k, v) }
            }.build()
        } catch (_: IllegalArgumentException) {
            throw IptvSyncException("unsupported address")
        }
        val response: Response = try {
            downloadClient.newCall(request).execute()
        } catch (_: InterruptedIOException) {
            throw IptvSyncException("timeout")
        } catch (e: IOException) {
            throw IptvSyncException("connection failed (${e.javaClass.simpleName})")
        }
        val code = response.code
        if (code == 401 || code == 403) {
            response.close()
            throw IptvSyncException("HTTP $code", authFailed = true)
        }
        if (code >= 400) {
            response.close()
            throw IptvSyncException("HTTP $code")
        }
        val body = response.body ?: run {
            response.close()
            throw IptvSyncException("empty answer")
        }
        // From here a stall (no byte for stallTimeoutMs) fails the read.
        body.source().timeout().timeout(stallTimeoutMs, TimeUnit.MILLISECONDS)
        return StallMappingStream(body.byteStream(), response)
    }

    /** Maps a read timeout to the user-facing "stalled" and closes the response with the stream. */
    private class StallMappingStream(private val inner: InputStream, private val response: Response) : InputStream() {
        override fun read(): Int = guard { inner.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int = guard { inner.read(b, off, len) }
        override fun available(): Int = inner.available()
        override fun close() {
            runCatching { inner.close() }
            response.close()
        }

        private inline fun guard(block: () -> Int): Int = try {
            block()
        } catch (_: InterruptedIOException) {
            throw IptvSyncException("stalled")
        } catch (e: IptvSyncException) {
            throw e
        } catch (e: IOException) {
            throw IptvSyncException("connection failed (${e.javaClass.simpleName})")
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
