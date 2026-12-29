package org.siloserver.silo.common.iptv.record

import android.content.Context
import android.os.PowerManager
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.siloserver.silo.common.R
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvRecording
import org.siloserver.silo.common.iptv.IptvRecordingRule
import org.siloserver.silo.common.iptv.IptvRecordingState
import org.siloserver.silo.common.iptv.IptvRedactor
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvSourceConfig
import org.siloserver.silo.common.iptv.IptvStreamRequest
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.sync.IptvHttp

/** A recording running now. [bytes] is refreshed every couple of seconds. */
data class IptvActiveRecording(
    val id: String,
    val sourceId: String,
    val channelId: String,
    val title: String,
    val startSec: Long,
    val stopSec: Long,
    val bytes: Long = 0,
)

/** What the recorder is doing, for every profile on the device. */
data class IptvRecorderState(
    val active: List<IptvActiveRecording> = emptyList(),
    /** The next scheduled recording (start in the future), any profile. */
    val next: IptvRecording? = null,
) {
    fun isRecording(recordingId: String): Boolean = active.any { it.id == recordingId }

    fun isRecordingChannel(sourceId: String, channelId: String): Boolean =
        active.any { it.sourceId == sourceId && it.channelId == channelId }

    /** Something records now, or the next recording starts within [windowMs]. */
    fun isArmed(nowMs: Long, windowMs: Long = ARM_WINDOW_MS): Boolean {
        val next = next ?: return active.isNotEmpty()
        return active.isNotEmpty() || next.startSec * 1000 - nowMs in 0..windowMs
    }

    /**
     * When the wake-up alarm for the next recording should fire
     * ([ALARM_LEAD_MS] before its start), or null when nothing is scheduled
     * or it is already inside the [ARM_WINDOW_MS] (the service covers it).
     */
    fun wakeAlarmAtMs(nowMs: Long): Long? {
        val start = (next ?: return null).startSec * 1000
        if (start - nowMs <= ARM_WINDOW_MS) return null
        return start - ALARM_LEAD_MS
    }

    companion object {
        /**
         * How far ahead a scheduled recording keeps the background service up
         * when an alarm can wake the app for it ([IptvRecordingAlarm]). Short,
         * because Android 15 gives a `dataSync` service about 6 h a day.
         */
        const val ARM_WINDOW_MS = 20L * 60 * 1000

        /** The wake-up alarm fires this long before a recording starts (inside [ARM_WINDOW_MS]; Doze may delay an alarm a few minutes). */
        const val ALARM_LEAD_MS = 10L * 60 * 1000

        /** Without a usable alarm: the old 12 h window, cut to 4 h on Android 15+ so the service isn't timed out before the recording. */
        fun fallbackArmWindowMs(sdk: Int): Long = if (sdk >= 35) 4L * 60 * 60 * 1000 else 12L * 60 * 60 * 1000

        /** The window to use: [ARM_WINDOW_MS] when [alarmCanWake], else [fallbackArmWindowMs]. */
        fun armWindowMs(alarmCanWake: Boolean, sdk: Int): Long = if (alarmCanWake) ARM_WINDOW_MS else fallbackArmWindowMs(sdk)
    }
}

/**
 * Records IPTV channels to files on the device (port of Plezilo's
 * `IptvRecorder`). An MPEG-TS stream is copied byte for byte, reconnecting
 * when the provider drops it; an HLS stream is followed by polling its best
 * variant and appending new segments. Nothing is converted.
 *
 * The recorder works **below the profile scope**: it reads every recording in
 * `iptv.db` ([IptvStore.allRecordings]), so a recording booked by another
 * Silo profile on this device still runs when its time comes. Rows are
 * written through [IptvRepository.putRecording] for state changes (screens
 * reload) and [IptvStore.setRecordingBytes] for progress (no reload).
 *
 * Recordings run while the app process runs (in the background with
 * [IptvRecordingService]); a recording due while the app is closed is marked
 * `failed`/`missed` at the next start ([restore]), one cut off by the process
 * dying `failed`/`interrupted`. Errors stored: `interrupted`, `missed`,
 * `channel unavailable`, `stream failed`, `nothing recorded`.
 *
 * Never logs an address: Xtream puts the login in it.
 */
class IptvRecorder(
    private val context: Context,
    private val store: IptvStore,
    private val repository: IptvRepository,
    private val http: IptvHttp,
    private val appScope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Back-off unit between reconnects (tests shorten it). */
    private val retryUnitMs: Long = 1_000,
) {
    private val _state = MutableStateFlow(IptvRecorderState())

    /** Running recordings and the next one, across every profile on the device. Filter by the profile's sources. */
    val state: StateFlow<IptvRecorderState> = _state.asStateFlow()

    private val active = ConcurrentHashMap<String, Active>()
    private val deleted = ConcurrentHashMap.newKeySet<String>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val syncLock = Mutex()
    private val restored = CompletableDeferred<Unit>()

    /** True once the start-up [restore] ran ([state] is meaningful from then on). */
    val isRestored: Boolean get() = restored.isCompleted
    @Volatile private var next: IptvRecording? = null
    private var started = false

    private class Active(val row: IptvRecording) {
        @Volatile var stopped = false
        @Volatile var call: Call? = null
        @Volatile var bytes = 0L
        var lastPublishMs = 0L
        var lastStoredMs = 0L
        val stopSignal = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()

        fun stop() {
            stopped = true
            stopSignal.complete(Unit)
            call?.cancel()
        }
    }

    /**
     * Restore, then follow the store: arm scheduled recordings, start due
     * ones, stop running ones the user cancelled or deleted. Idempotent.
     */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        repository.beforeRemoveSource = { stopSource(it) }
        appScope.launch {
            runCatching { restore() }.onFailure { IptvLog.w("recorder restore failed (${IptvRedactor.describe(it)})") }
            restored.complete(Unit)
            armLoop()
        }
        appScope.launch {
            repository.dataRevision.collectLatest {
                delay(300)
                restored.await()
                runCatching { sync() }.onFailure { IptvLog.w("recorder sync failed (${IptvRedactor.describe(it)})") }
                wake.trySend(Unit)
            }
        }
    }

    /** Waits until [restore] ran at start-up (series rules expand after it). */
    suspend fun awaitRestored() = restored.await()

    /**
     * Start-up: recordings cut off by the last exit → failed/interrupted,
     * missed ones → failed/missed, scheduled ones armed, due ones started.
     */
    suspend fun restore() = sync()

    /** Re-read every recording and act on it (see [start]). */
    suspend fun sync() = syncLock.withLock {
        val now = nowMs() / 1000
        val rows = withContext(io) { store.allRecordings() }
        val byId = rows.associateBy { it.id }
        for ((id, a) in active) {
            val row = byId[id]
            if (row == null) {
                deleted += id
                a.stop()
            } else if (row.state == IptvRecordingState.CANCELLED) {
                a.stop()
            }
        }
        var interrupted = 0
        var missed = 0
        for (r in rows) {
            // A recording stopped for deletion (its source is being removed)
            // must not be written back after the rows are gone.
            if (r.id in deleted) continue
            when (r.state) {
                IptvRecordingState.RECORDING -> if (!active.containsKey(r.id) && isStill(r)) {
                    put(r.copy(state = IptvRecordingState.FAILED, error = ERROR_INTERRUPTED))
                    interrupted++
                }
                IptvRecordingState.SCHEDULED -> when {
                    active.containsKey(r.id) -> Unit
                    r.stopSec <= now -> if (isStill(r)) {
                        put(r.copy(state = IptvRecordingState.FAILED, error = ERROR_MISSED))
                        missed++
                    }
                    r.startSec <= now -> launchRecord(r)
                }
                else -> Unit
            }
        }
        if (interrupted + missed > 0) IptvLog.i("recordings restored: interrupted=$interrupted missed=$missed")
        next = rows.filter { it.state == IptvRecordingState.SCHEDULED && it.startSec > now && !active.containsKey(it.id) }
            .minByOrNull { it.startSec }
        publish()
    }

    private suspend fun armLoop() {
        while (appScope.isActive) {
            val due = next?.startSec?.times(1000)
            val wait = if (due == null) 60_000L else (due - nowMs()).coerceIn(0, 30_000)
            val woken = wait == 0L || withTimeoutOrNull(wait) { wake.receive() } != null
            val nowDue = next?.let { it.startSec * 1000 <= nowMs() } ?: false
            if (woken || nowDue) runCatching { sync() }.onFailure { IptvLog.w("recorder sync failed (${IptvRedactor.describe(it)})") }
            if (wait == 0L && !nowDue) delay(1_000)
        }
    }

    private fun publish() {
        _state.value = IptvRecorderState(
            active = active.values.map {
                IptvActiveRecording(it.row.id, it.row.sourceId, it.row.channelId, it.row.title, it.row.startSec, it.row.stopSec, it.bytes)
            }.sortedBy { it.startSec },
            next = next,
        )
    }

    private suspend fun put(row: IptvRecording) = repository.putRecording(row)

    /** The row is as [sync] read it: not deleted with its source, nor finished by its recording meanwhile. */
    private suspend fun isStill(r: IptvRecording): Boolean = withContext(io) { store.recording(r.id) }?.state == r.state

    fun isRecording(recordingId: String): Boolean = active.containsKey(recordingId)

    /**
     * Stop a running recording (what it recorded is kept: completed) or
     * cancel a scheduled one.
     */
    suspend fun stop(recordingId: String) {
        val a = active[recordingId]
        if (a != null) {
            a.stop()
            return
        }
        repository.cancelRecording(recordingId)
    }

    /** Delete a recording and its file, stopping it first when it runs. */
    suspend fun delete(recordingId: String) {
        deleted += recordingId
        active[recordingId]?.let { a ->
            a.stop()
            withTimeoutOrNull(10_000) { a.finished.await() }
        }
        repository.deleteRecording(recordingId)
    }

    /** Stop (and forget) every running recording of a source being removed. */
    suspend fun stopSource(sourceId: String) {
        val running = active.values.filter { it.row.sourceId == sourceId }
        for (a in running) {
            deleted += a.row.id
            a.stop()
        }
        for (a in running) withTimeoutOrNull(10_000) { a.finished.await() }
        if (running.isNotEmpty()) IptvLog.i("stopped ${running.size} recording(s) of a removed source")
    }

    /**
     * Keep only the latest [IptvRecordingRule.keepLast] completed recordings
     * of a series rule (0 keeps every one); older ones and their files go.
     */
    suspend fun enforceKeepLast(rule: IptvRecordingRule): Int {
        if (rule.keepLast <= 0) return 0
        val done = withContext(io) { store.recordings(rule.sourceId) }
            .filter { it.ruleId == rule.id && it.state == IptvRecordingState.COMPLETED }
            .sortedByDescending { it.startSec }
        if (done.size <= rule.keepLast) return 0
        val old = done.drop(rule.keepLast)
        for (r in old) delete(r.id)
        IptvLog.i("series rule kept ${rule.keepLast}; ${old.size} older recording(s) deleted")
        return old.size
    }

    // ---- recording ---------------------------------------------------------

    private fun launchRecord(row: IptvRecording) {
        if (active.containsKey(row.id)) return
        val a = Active(row)
        active[row.id] = a
        publish()
        appScope.launch(io) {
            try {
                record(a)
            } catch (e: Exception) {
                IptvLog.w("recording ended with ${e.javaClass.simpleName}")
            } finally {
                active.remove(row.id)
                a.finished.complete(Unit)
                publish()
                wake.trySend(Unit)
            }
        }
    }

    private suspend fun record(a: Active) {
        val row = a.row
        val target = runCatching { repository.recordingTarget(row.sourceId, row.channelId) }.getOrNull()
        if (target == null || a.stopped) {
            IptvLog.w("recording could not start: ${if (a.stopped) "cancelled" else "channel unavailable"}")
            if (row.id !in deleted && withContext(io) { store.recording(row.id) } != null) {
                put(
                    row.copy(
                        state = if (a.stopped) IptvRecordingState.CANCELLED else IptvRecordingState.FAILED,
                        error = if (a.stopped) null else ERROR_UNAVAILABLE,
                    ),
                )
            }
            return
        }
        val file = repository.recordingFile(row.id)
        withContext(io) { file.parentFile?.mkdirs() }
        put(row.copy(state = IptvRecordingState.RECORDING, path = file.path, error = null))
        val untilMs = row.stopSec * 1000
        val stopper = appScope.launch {
            delay((untilMs - nowMs()).coerceAtLeast(0))
            a.stop()
        }
        val wakeLock = acquireWakeLock(untilMs - nowMs() + 120_000)
        val hls = isHls(target.url)
        IptvLog.i("recording started (${if (hls) "hls" else "stream"}) for ${(row.stopSec - row.startSec) / 60} min")
        var error: String? = null
        try {
            withContext(io) {
                FileOutputStream(file, true).buffered(256 * 1024).use { out ->
                    if (hls) recordHls(target, out, a, untilMs) else recordStream(target, out, a, untilMs)
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            error = ERROR_STREAM
            IptvLog.w("recording stream failed (${e.javaClass.simpleName})")
        } finally {
            stopper.cancel()
            runCatching { wakeLock?.release() }
        }
        val bytes = a.bytes
        val current = withContext(io) { store.recording(row.id) }
        if (row.id in deleted || current == null) {
            withContext(io) { file.delete() }
            return
        }
        val ok = bytes > 0
        put(
            current.copy(
                state = when {
                    ok -> IptvRecordingState.COMPLETED
                    current.state == IptvRecordingState.CANCELLED -> IptvRecordingState.CANCELLED
                    else -> IptvRecordingState.FAILED
                },
                path = file.path,
                bytes = bytes,
                error = if (ok || current.state == IptvRecordingState.CANCELLED) null else error ?: ERROR_NOTHING,
            ),
        )
        IptvLog.i("recording ${if (ok) "finished" else "failed"} bytes=$bytes")
        val ruleId = row.ruleId
        if (ok && ruleId != null) {
            withContext(io) { store.rules(row.sourceId) }.firstOrNull { it.id == ruleId }?.let { enforceKeepLast(it) }
        }
    }

    private fun isHls(url: String): Boolean =
        url.toHttpUrlOrNull()?.encodedPath?.lowercase()?.endsWith(".m3u8") ?: url.substringBefore('?').lowercase().endsWith(".m3u8")

    private fun request(url: String, headers: Map<String, String>): Request = Request.Builder().url(url).apply {
        headers.forEach { (k, v) -> header(k, v) }
        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) header("User-Agent", IptvSourceConfig.DEFAULT_USER_AGENT)
    }.build()

    private fun progress(a: Active) {
        val now = nowMs()
        if (now - a.lastPublishMs >= 2_000) {
            a.lastPublishMs = now
            publish()
        }
        if (now - a.lastStoredMs >= 30_000) {
            a.lastStoredMs = now
            runCatching { store.setRecordingBytes(a.row.id, a.bytes) }
        }
    }

    /** Wait [ms], or less when the recording is stopped. */
    private suspend fun pause(a: Active, ms: Long) {
        withTimeoutOrNull(ms) { a.stopSignal.await() }
    }

    /** A continuous stream (MPEG-TS): reconnects with back-off until [untilMs]. Blocking reads; [Active.stop] cancels the call. */
    private suspend fun recordStream(target: IptvStreamRequest, out: OutputStream, a: Active, untilMs: Long) {
        var failures = 0
        val buffer = ByteArray(64 * 1024)
        while (!a.stopped && nowMs() < untilMs) {
            try {
                val call = http.downloadClient.newCall(request(target.url, target.headers))
                a.call = call
                if (a.stopped) break
                call.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val input = response.body?.byteStream() ?: throw IOException("empty answer")
                    while (!a.stopped) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        a.bytes += n
                        failures = 0
                        progress(a)
                    }
                }
            } catch (e: IOException) {
                if (a.stopped) break
                failures++
                if (failures > MAX_FAILURES) throw e
                IptvLog.d("recording reconnects (${e.javaClass.simpleName}, try $failures)")
            }
            if (a.stopped || nowMs() >= untilMs) break
            pause(a, minOf(30_000L, retryUnitMs shl failures))
        }
    }

    /** An HLS stream: poll the media playlist and append new segments. */
    private suspend fun recordHls(target: IptvStreamRequest, out: OutputStream, a: Active, untilMs: Long) {
        var playlistUrl = target.url
        val seen = LinkedHashSet<String>()
        var failures = 0
        var hops = 0
        while (!a.stopped && nowMs() < untilMs) {
            try {
                val body = fetch(playlistUrl, target.headers, a)?.toString(Charsets.UTF_8) ?: throw IOException("empty playlist")
                val parsed = IptvHlsPlaylist.parse(body, playlistUrl)
                val variant = parsed.variant
                if (variant != null) {
                    if (++hops > 3) throw IOException("variant loop")
                    playlistUrl = variant
                    continue
                }
                for (segment in parsed.segments) {
                    if (a.stopped) break
                    if (!seen.add(segment)) continue
                    if (seen.size > 4_000) seen.remove(seen.first())
                    val data = runCatching { fetch(segment, target.headers, a) }.getOrNull() ?: continue
                    out.write(data)
                    a.bytes += data.size
                    progress(a)
                }
                failures = 0
                if (parsed.ended) break
                pause(a, parsed.targetDurationSec.coerceIn(2, 10) * 1000L)
            } catch (e: IOException) {
                if (a.stopped) break
                failures++
                if (failures > MAX_FAILURES) throw e
                IptvLog.d("recording playlist retry (${e.javaClass.simpleName}, try $failures)")
                pause(a, minOf(30_000L, retryUnitMs shl failures))
            }
        }
    }

    /** The body of [url], or null for an HTTP error (blocking). */
    private fun fetch(url: String, headers: Map<String, String>, a: Active): ByteArray? {
        val call = http.downloadClient.newCall(request(url, headers))
        a.call = call
        call.execute().use { response ->
            if (!response.isSuccessful) return null
            return response.body?.bytes()
        }
    }

    private fun acquireWakeLock(timeoutMs: Long): PowerManager.WakeLock? = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
        pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "silo:iptvRecording").apply {
            setReferenceCounted(false)
            acquire(timeoutMs.coerceIn(60_000, 12 * 3_600_000L))
        }
    }.getOrNull()

    companion object {
        const val ERROR_INTERRUPTED = "interrupted"
        const val ERROR_MISSED = "missed"
        const val ERROR_UNAVAILABLE = "channel unavailable"
        const val ERROR_STREAM = "stream failed"
        const val ERROR_NOTHING = "nothing recorded"
        private const val MAX_FAILURES = 6

        /** The `fork_iptv_rec_state*` string of [state]. */
        fun stateText(state: IptvRecordingState): Int = when (state) {
            IptvRecordingState.SCHEDULED -> R.string.fork_iptv_rec_stateScheduled
            IptvRecordingState.RECORDING -> R.string.fork_iptv_rec_stateRecording
            IptvRecordingState.COMPLETED -> R.string.fork_iptv_rec_stateCompleted
            IptvRecordingState.FAILED -> R.string.fork_iptv_rec_stateFailed
            IptvRecordingState.CANCELLED -> R.string.fork_iptv_rec_stateCancelled
        }

        /** The `fork_iptv_rec_error*` string of a recording's stored error, or null. */
        fun errorText(error: String?): Int? = when (error) {
            null -> null
            ERROR_INTERRUPTED -> R.string.fork_iptv_rec_errorInterrupted
            ERROR_MISSED -> R.string.fork_iptv_rec_errorMissed
            ERROR_UNAVAILABLE -> R.string.fork_iptv_rec_errorUnavailable
            ERROR_NOTHING -> R.string.fork_iptv_rec_errorNothing
            else -> R.string.fork_iptv_rec_errorStream
        }
    }
}
