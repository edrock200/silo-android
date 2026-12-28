package org.siloserver.silo.common.iptv.store

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.siloserver.silo.common.iptv.IptvChannel
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvGroupKind
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvProgress
import org.siloserver.silo.common.iptv.IptvRecording
import org.siloserver.silo.common.iptv.IptvRecordingRule
import org.siloserver.silo.common.iptv.IptvRecordingState
import org.siloserver.silo.common.iptv.IptvRedactor
import org.siloserver.silo.common.iptv.IptvReminder
import org.siloserver.silo.common.iptv.IptvSource
import org.siloserver.silo.common.iptv.IptvSourceConfig
import org.siloserver.silo.common.iptv.IptvSyncRecord
import org.siloserver.silo.common.iptv.IptvVodRow
import org.siloserver.silo.common.iptv.IptvVodSort
import org.siloserver.silo.common.iptv.live.IptvCatchupMode
import org.siloserver.silo.common.iptv.sync.IptvMetaKeys

/** What guide matching needs of a channel (a few columns, read a page at a time). */
data class IptvChannelGuideKey(
    val id: String,
    val name: String,
    val originalName: String,
    val tvgId: String?,
    val tvgName: String?,
    val manualEpgId: String?,
)

/** A guide channel row of a source's XMLTV guides. */
data class IptvEpgChannelRow(val id: String, val displayName: String, val norm: String, val icon: String?)

/** The source's guide channels: id → first display name, normalised name → id, id → icon. */
data class IptvEpgChannels(val names: Map<String, String>, val byNorm: Map<String, String>, val icons: Map<String, String?>)

/** The user's changes to one channel. Empty fields clear that change. */
data class IptvChannelOverride(
    val hidden: Boolean = false,
    val name: String? = null,
    val number: String? = null,
    val epgId: String? = null,
    val shiftMinutes: Int = 0,
)

/**
 * Reads and writes of the IPTV database (port of `iptv_store.dart`'s
 * `IptvStore`, plus the encrypted `sources` table). Every query is scoped to a
 * source id (or, for sources, a scope key), so profiles never see each other's
 * rows.
 *
 * All methods are BLOCKING: call them off the main thread
 * (`Dispatchers.IO`). Framework transactions are thread-bound, which is why no
 * method suspends inside one.
 */
open class IptvStore(private val database: IptvDatabase, private val secretBox: IptvSecretBox) {
    private val db: SQLiteDatabase get() = database.writableDatabase
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    /** Seals what a playlist row keeps secret; its own key is a sealed `scope_meta` row of no scope. */
    private val rowSeal = IptvRowSeal(secretBox, loadKey = { rawScopeMeta("", ROW_KEY) }, saveKey = { putRawScopeMeta("", ROW_KEY, it) })

    fun close() = database.close()

    private inline fun <T> transaction(block: SQLiteDatabase.() -> T): T {
        val d = db
        d.beginTransaction()
        try {
            val result = d.block()
            d.setTransactionSuccessful()
            return result
        } finally {
            d.endTransaction()
        }
    }

    private fun exec(sql: String, vararg args: Any?) {
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args.map { normalise(it) }.toTypedArray())
    }

    private fun normalise(value: Any?): Any? = when (value) {
        is Boolean -> if (value) 1L else 0L
        is Int -> value.toLong()
        else -> value
    }

    private fun SQLiteStatement.bindAll(values: List<Any?>) {
        clearBindings()
        values.forEachIndexed { index, value ->
            val i = index + 1
            when (value) {
                null -> bindNull(i)
                is String -> bindString(i, value)
                is Long -> bindLong(i, value)
                is Int -> bindLong(i, value.toLong())
                is Boolean -> bindLong(i, if (value) 1 else 0)
                is Double -> bindDouble(i, value)
                is Float -> bindDouble(i, value.toDouble())
                is ByteArray -> bindBlob(i, value)
                else -> bindString(i, value.toString())
            }
        }
    }

    /** Inserts [rows] with [sql] in transactions of [BATCH] rows. */
    private fun <T> insertMany(sql: String, rows: List<T>, values: (T) -> List<Any?>) {
        if (rows.isEmpty()) return
        var i = 0
        while (i < rows.size) {
            val end = minOf(i + BATCH, rows.size)
            transaction {
                val statement = compileStatement(sql)
                try {
                    for (j in i until end) {
                        statement.bindAll(values(rows[j]))
                        statement.executeInsert()
                    }
                } finally {
                    statement.close()
                }
            }
            i = end
        }
    }

    private inline fun <T> query(sql: String, args: Array<String>? = null, read: (Cursor) -> T): T =
        db.rawQuery(sql, args).use(read)

    private fun count(sql: String, vararg args: String): Int =
        query(sql, arrayOf(*args)) { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    private fun Cursor.str(name: String): String = getString(getColumnIndexOrThrow(name))
    private fun Cursor.strOrNull(name: String): String? {
        val i = getColumnIndex(name)
        return if (i < 0 || isNull(i)) null else getString(i)
    }
    private fun Cursor.long(name: String): Long = getLong(getColumnIndexOrThrow(name))
    private fun Cursor.longOrNull(name: String): Long? {
        val i = getColumnIndex(name)
        return if (i < 0 || isNull(i)) null else getLong(i)
    }
    private fun Cursor.int(name: String): Int = getInt(getColumnIndexOrThrow(name))
    private fun Cursor.intOrNull(name: String): Int? {
        val i = getColumnIndex(name)
        return if (i < 0 || isNull(i)) null else getInt(i)
    }
    private fun Cursor.doubleOrNull(name: String): Double? {
        val i = getColumnIndex(name)
        return if (i < 0 || isNull(i)) null else getDouble(i)
    }

    private fun marks(n: Int) = List(n) { "?" }.joinToString(", ")

    private fun encodeHeaders(headers: Map<String, String>): String? =
        if (headers.isEmpty()) null else JsonObject(headers.mapValues { JsonPrimitive(it.value) }).toString()

    private fun decodeHeaders(raw: String?): Map<String, String> {
        if (raw.isNullOrEmpty()) return emptyMap()
        return try {
            (json.parseToJsonElement(raw) as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.contentOrNull.orEmpty() }
                ?: emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    // ---- sources -------------------------------------------------------------

    /** Insert or replace a source (its config encrypted). */
    fun putSource(source: IptvSource) {
        val sealed = secretBox.encrypt(json.encodeToString(IptvSourceConfig.serializer(), source.config).toByteArray())
        val statement = db.compileStatement(
            "INSERT OR REPLACE INTO sources (id, scope, sort_index, enabled, created_at, config) VALUES (?, ?, ?, ?, ?, ?)",
        )
        statement.use {
            it.bindAll(listOf(source.id, source.scopeKey, source.sortIndex, source.enabled, source.createdAtMs, sealed))
            it.executeInsert()
        }
    }

    private fun readSources(sql: String, args: Array<String>?): List<IptvSource> = query(sql, args) { c ->
        val out = ArrayList<IptvSource>()
        while (c.moveToNext()) {
            val id = c.str("id")
            val config = try {
                val plain = secretBox.decrypt(c.getBlob(c.getColumnIndexOrThrow("config")))
                json.decodeFromString(IptvSourceConfig.serializer(), String(plain, Charsets.UTF_8))
            } catch (e: Exception) {
                IptvLog.w("a source's settings could not be read (${e.javaClass.simpleName}); it is skipped")
                null
            } ?: continue
            IptvRedactor.registerAll(config)
            out += IptvSource(id, c.str("scope"), c.int("sort_index"), c.int("enabled") == 1, c.long("created_at"), config)
        }
        out
    }

    /** The sources of [scopeKey], in the user's order. */
    fun sources(scopeKey: String): List<IptvSource> =
        readSources("SELECT * FROM sources WHERE scope = ? ORDER BY sort_index, created_at", arrayOf(scopeKey))

    /** Every source of every scope (background refresh). */
    fun allSources(): List<IptvSource> = readSources("SELECT * FROM sources ORDER BY scope, sort_index", null)

    /** How many sources the device has, every profile counted (the background refresh runs while there are any). */
    fun sourceCount(): Int = count("SELECT COUNT(*) FROM sources")

    fun source(id: String): IptvSource? = readSources("SELECT * FROM sources WHERE id = ?", arrayOf(id)).firstOrNull()

    fun setSourceEnabled(id: String, enabled: Boolean) = exec("UPDATE sources SET enabled = ? WHERE id = ?", enabled, id)

    fun setSourceOrder(ids: List<String>) = transaction {
        ids.forEachIndexed { i, id -> execSQL("UPDATE sources SET sort_index = ? WHERE id = ?", arrayOf<Any>(i.toLong(), id)) }
    }

    fun putScopeSecret(scopeKey: String, key: String, value: ByteArray?) {
        if (value == null) {
            exec("DELETE FROM scope_meta WHERE scope = ? AND key = ?", scopeKey, key)
            return
        }
        putRawScopeMeta(scopeKey, key, secretBox.encrypt(value))
    }

    private fun putRawScopeMeta(scopeKey: String, key: String, value: ByteArray) {
        db.compileStatement("INSERT OR REPLACE INTO scope_meta (scope, key, value) VALUES (?, ?, ?)").use {
            it.bindAll(listOf(scopeKey, key, value))
            it.executeInsert()
        }
    }

    fun scopeSecret(scopeKey: String, key: String): ByteArray? =
        rawScopeMeta(scopeKey, key)?.let { runCatching { secretBox.decrypt(it) }.getOrNull() }

    private fun rawScopeMeta(scopeKey: String, key: String): ByteArray? =
        query("SELECT value FROM scope_meta WHERE scope = ? AND key = ?", arrayOf(scopeKey, key)) { c ->
            if (!c.moveToFirst() || c.isNull(0)) null else c.getBlob(0)
        }

    private fun seal(text: String?): String? = if (text.isNullOrEmpty()) text else rowSeal.seal(text)

    private fun open(stored: String?): String? = if (stored.isNullOrEmpty()) stored else rowSeal.open(stored)

    /**
     * Seals the addresses stored in the clear before build 115. Runs once, in
     * short transactions, next to whatever else the app does.
     */
    fun sealPlainRows() {
        if (rawScopeMeta("", ROWS_SEALED) != null) return
        rowSeal.prepare()
        for ((table, columns) in SEALED_COLUMNS) {
            var after = 0L
            while (true) {
                val last = transaction {
                    val rows = rawQuery(
                        "SELECT rowid, ${columns.joinToString(", ")} FROM $table WHERE rowid > $after ORDER BY rowid LIMIT $SEAL_BATCH",
                        null,
                    ).use { c ->
                        buildList {
                            while (c.moveToNext()) add(c.getLong(0) to columns.indices.map { if (c.isNull(it + 1)) null else c.getString(it + 1) })
                        }
                    }
                    compileStatement("UPDATE $table SET ${columns.joinToString(", ") { "$it = ?" }} WHERE rowid = ?").use { s ->
                        for ((rowId, values) in rows) {
                            if (values.none { !it.isNullOrEmpty() && !it.startsWith(IptvRowSeal.PREFIX) }) continue
                            s.bindAll(values.map { if (it?.startsWith(IptvRowSeal.PREFIX) == true) it else seal(it) } + rowId)
                            s.executeUpdateDelete()
                        }
                    }
                    rows.lastOrNull()?.first
                } ?: break
                after = last
            }
        }
        for (id in query("SELECT id FROM sources", null) { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }) {
            secretMeta(id, IptvMetaKeys.HEADER_EPG)?.let { putSecretMeta(id, IptvMetaKeys.HEADER_EPG, it) }
        }
        putRawScopeMeta("", ROWS_SEALED, byteArrayOf(1))
    }

    // ---- channels ------------------------------------------------------------

    fun beginChannelImport(sourceId: String) = exec("DELETE FROM channels_staging WHERE source_id = ?", sourceId)

    fun stageChannels(sourceId: String, channels: List<IptvChannel>) {
        rowSeal.prepare()
        insertMany("INSERT OR REPLACE INTO channels_staging ($CHANNEL_COLUMNS) VALUES (${marks(19)})", channels) { c ->
            val name = c.originalName ?: c.name
            listOf(
                sourceId, c.id, name, c.playlistNumber, c.sortIndex, c.group, c.logo, seal(c.url), c.tvgId, c.tvgName,
                c.tvgShiftHours, c.catchupMode.id, c.catchupDays, seal(c.catchupSource), c.radio, seal(encodeHeaders(c.headers)),
                c.xtreamId, c.epgChannelId, name.lowercase(),
            )
        }
    }

    fun stagedChannelCount(sourceId: String): Int =
        count("SELECT COUNT(*) FROM channels_staging WHERE source_id = ?", sourceId)

    /** Swap the staged channels and the live [groups] in, in one transaction. */
    fun commitChannelImport(sourceId: String, groups: List<IptvGroup>) = transaction {
        execSQL("DELETE FROM channels WHERE source_id = ?", arrayOf(sourceId))
        execSQL(
            "INSERT INTO channels ($CHANNEL_COLUMNS) SELECT $CHANNEL_COLUMNS FROM channels_staging WHERE source_id = ?",
            arrayOf(sourceId),
        )
        execSQL("DELETE FROM channels_staging WHERE source_id = ?", arrayOf(sourceId))
        execSQL("DELETE FROM groups WHERE source_id = ? AND kind = ?", arrayOf(sourceId, IptvGroupKind.LIVE.id))
        insertGroupsIn(this, sourceId, groups)
    }

    /** Small lists (tests and helpers): stage and commit at once. */
    fun replaceChannels(sourceId: String, channels: List<IptvChannel>, groups: List<IptvGroup>) {
        beginChannelImport(sourceId)
        stageChannels(sourceId, channels)
        commitChannelImport(sourceId, groups)
    }

    private fun insertGroupsIn(d: SQLiteDatabase, sourceId: String, groups: List<IptvGroup>) {
        if (groups.isEmpty()) return
        val statement = d.compileStatement("INSERT OR REPLACE INTO groups (source_id, kind, id, name, sort_index) VALUES (?, ?, ?, ?, ?)")
        statement.use { s ->
            for (g in groups) {
                s.bindAll(listOf(sourceId, g.kind.id, g.id, g.name, g.sortIndex))
                s.executeInsert()
            }
        }
    }

    /** Without [addresses] the stream address, headers and archive template stay sealed and are left out. */
    private fun channelFrom(c: Cursor, addresses: Boolean): IptvChannel {
        val overrideName = c.strOrNull("o_name")
        val original = c.str("name")
        val manualEpg = c.strOrNull("o_epg")
        return IptvChannel(
            sourceId = c.str("source_id"),
            id = c.str("id"),
            name = if (overrideName.isNullOrEmpty()) original else overrideName,
            originalName = original,
            number = c.strOrNull("o_number"),
            playlistNumber = c.strOrNull("number"),
            sortIndex = c.int("sort_index"),
            group = c.strOrNull("grp"),
            logo = c.strOrNull("logo"),
            url = if (addresses) open(c.str("url")).orEmpty() else "",
            tvgId = c.strOrNull("tvg_id"),
            tvgName = c.strOrNull("tvg_name"),
            tvgShiftHours = c.doubleOrNull("tvg_shift"),
            catchupMode = IptvCatchupMode.parse(c.strOrNull("catchup")),
            catchupDays = c.intOrNull("catchup_days"),
            catchupSource = if (addresses) open(c.strOrNull("catchup_source")) else null,
            radio = c.int("radio") == 1,
            headers = if (addresses) decodeHeaders(open(c.strOrNull("headers"))) else emptyMap(),
            xtreamId = c.strOrNull("xtream_id"),
            epgChannelId = manualEpg ?: c.strOrNull("epg_id"),
            manualEpgId = manualEpg,
            hidden = (c.intOrNull("o_hidden") ?: 0) == 1,
            shiftMinutes = c.intOrNull("o_shift") ?: 0,
        )
    }

    private fun readChannels(sql: String, args: Array<String>, addresses: Boolean = false): List<IptvChannel> = query(sql, args) { c ->
        val out = ArrayList<IptvChannel>(c.count)
        while (c.moveToNext()) out += channelFrom(c, addresses)
        out
    }

    /**
     * Every channel of [sourceId] in playlist order, overrides applied (also
     * hidden ones). Lists carry no address or headers: only [channel], which
     * playback reads, opens them.
     */
    fun channels(sourceId: String): List<IptvChannel> =
        readChannels("$CHANNEL_SELECT WHERE c.source_id = ? ORDER BY c.sort_index", arrayOf(sourceId))

    /** One channel, with the address and headers it plays from. */
    fun channel(sourceId: String, channelId: String): IptvChannel? =
        readChannels("$CHANNEL_SELECT WHERE c.source_id = ? AND c.id = ?", arrayOf(sourceId, channelId), addresses = true).firstOrNull()

    /** The channels with [ids] (overrides applied), in the order of [ids]. */
    fun channelsByIds(sourceId: String, ids: List<String>): List<IptvChannel> {
        if (ids.isEmpty()) return emptyList()
        val out = ArrayList<IptvChannel>()
        for (slice in ids.chunked(500)) {
            out += readChannels(
                "$CHANNEL_SELECT WHERE c.source_id = ? AND c.id IN (${marks(slice.size)})",
                arrayOf(sourceId, *slice.toTypedArray()),
            )
        }
        val order = ids.withIndex().associate { it.value to it.index }
        return out.sortedBy { order[it.id] ?: 0 }
    }

    /** What guide matching needs of every channel, [pageSize] at a time. */
    fun forEachChannelGuideKey(sourceId: String, pageSize: Int = 5000, onKey: (IptvChannelGuideKey) -> Unit) {
        var after = Long.MIN_VALUE
        while (true) {
            var last = after
            val rows = query(
                "SELECT c.id, c.name, c.tvg_id, c.tvg_name, c.sort_index, o.name AS o_name, o.epg_id AS o_epg " +
                    "FROM channels c LEFT JOIN channel_overrides o ON o.source_id = c.source_id AND o.channel_id = c.id " +
                    "WHERE c.source_id = ? AND c.sort_index > $after ORDER BY c.sort_index LIMIT $pageSize",
                arrayOf(sourceId),
            ) { c ->
                var n = 0
                while (c.moveToNext()) {
                    n++
                    val original = c.str("name")
                    val override = c.strOrNull("o_name")
                    onKey(
                        IptvChannelGuideKey(
                            id = c.str("id"),
                            name = if (override.isNullOrEmpty()) original else override,
                            originalName = original,
                            tvgId = c.strOrNull("tvg_id"),
                            tvgName = c.strOrNull("tvg_name"),
                            manualEpgId = c.strOrNull("o_epg")?.ifEmpty { null },
                        ),
                    )
                    last = c.long("sort_index")
                }
                n
            }
            if (rows < pageSize) return
            after = last
        }
    }

    /** Ids of the channels whose guide key is one of [epgIds], playlist order. */
    fun channelIdsByEpg(sourceId: String, epgIds: Set<String>): List<String> {
        if (epgIds.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        for (slice in epgIds.toList().chunked(400)) {
            val m = marks(slice.size)
            out += query(
                "SELECT id FROM channels WHERE source_id = ? AND (epg_id IN ($m) OR (epg_id IS NULL AND 'xs:' || xtream_id IN ($m))) " +
                    "ORDER BY sort_index",
                arrayOf(sourceId, *slice.toTypedArray(), *slice.toTypedArray()),
            ) { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        }
        return out
    }

    fun channelCount(sourceId: String): Int = count("SELECT COUNT(*) FROM channels WHERE source_id = ?", sourceId)

    /** Channels whose name (or the user's rename) contains [query], playlist order. */
    fun searchChannels(sourceId: String, query: String, limit: Int = 50): List<IptvChannel> {
        val like = like(query)
        return readChannels(
            "$CHANNEL_SELECT WHERE c.source_id = ? AND (c.name_lower LIKE ? ESCAPE '\\' OR lower(o.name) LIKE ? ESCAPE '\\') " +
                "ORDER BY c.sort_index LIMIT $limit",
            arrayOf(sourceId, like, like),
        )
    }

    private fun like(query: String): String {
        val escaped = query.lowercase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return "%$escaped%"
    }

    fun setChannelEpgIds(sourceId: String, epgIdByChannel: Map<String, String?>) {
        val entries = epgIdByChannel.entries.toList()
        for (slice in entries.chunked(BATCH)) {
            transaction {
                compileStatement("UPDATE channels SET epg_id = ? WHERE source_id = ? AND id = ?").use { s ->
                    for (e in slice) {
                        s.bindAll(listOf(e.value, sourceId, e.key))
                        s.executeUpdateDelete()
                    }
                }
            }
        }
    }

    /** Save the user's changes to one channel; an empty override removes the row. */
    fun setChannelOverride(sourceId: String, channelId: String, o: IptvChannelOverride) {
        val empty = !o.hidden && o.name.isNullOrEmpty() && o.number.isNullOrEmpty() && o.epgId.isNullOrEmpty() && o.shiftMinutes == 0
        if (empty) {
            exec("DELETE FROM channel_overrides WHERE source_id = ? AND channel_id = ?", sourceId, channelId)
            return
        }
        exec(
            "INSERT OR REPLACE INTO channel_overrides (source_id, channel_id, hidden, name, number, epg_id, shift_minutes) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            sourceId, channelId, o.hidden, o.name?.ifEmpty { null }, o.number?.ifEmpty { null }, o.epgId?.ifEmpty { null },
            o.shiftMinutes,
        )
    }

    fun channelOverride(sourceId: String, channelId: String): IptvChannelOverride? = query(
        "SELECT * FROM channel_overrides WHERE source_id = ? AND channel_id = ?",
        arrayOf(sourceId, channelId),
    ) { c ->
        if (!c.moveToFirst()) null
        else IptvChannelOverride(c.int("hidden") == 1, c.strOrNull("name"), c.strOrNull("number"), c.strOrNull("epg_id"), c.int("shift_minutes"))
    }

    // ---- groups ----------------------------------------------------------------

    /** Groups of [kind] in display order (the user's, then the source's), with item counts. */
    fun groups(sourceId: String, kind: IptvGroupKind, withCounts: Boolean = true): List<IptvGroup> {
        // One grouped count, not a correlated count per group.
        val countJoin = when {
            !withCounts -> ""
            kind == IptvGroupKind.LIVE ->
                "LEFT JOIN (SELECT grp AS cid, COUNT(*) AS n FROM channels WHERE source_id = ?1 GROUP BY grp) cnt ON cnt.cid = g.id "
            else ->
                "LEFT JOIN (SELECT category_id AS cid, COUNT(*) AS n FROM vod WHERE source_id = ?1 AND kind = ?2 " +
                    "GROUP BY category_id) cnt ON cnt.cid = g.id "
        }
        return query(
            "SELECT g.*, o.hidden AS o_hidden, o.sort_index AS o_sort${if (withCounts) ", cnt.n AS n" else ""} FROM groups g " +
                "LEFT JOIN group_overrides o ON o.source_id = g.source_id AND o.kind = g.kind AND o.group_id = g.id " +
                countJoin +
                "WHERE g.source_id = ?1 AND g.kind = ?2 ORDER BY COALESCE(o.sort_index, 1000000 + g.sort_index)",
            arrayOf(sourceId, kind.id),
        ) { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        IptvGroup(
                            sourceId = sourceId,
                            kind = kind,
                            id = c.str("id"),
                            name = c.str("name"),
                            sortIndex = c.intOrNull("o_sort") ?: (1_000_000 + c.int("sort_index")),
                            hidden = (c.intOrNull("o_hidden") ?: 0) == 1,
                            count = if (withCounts) c.intOrNull("n") ?: 0 else 0,
                        ),
                    )
                }
            }
        }
    }

    // No `ON CONFLICT … DO UPDATE`: Android below 11 ships SQLite older than 3.24.
    fun setGroupHidden(sourceId: String, kind: IptvGroupKind, groupId: String, hidden: Boolean) = transaction {
        execSQL(
            "INSERT OR IGNORE INTO group_overrides (source_id, kind, group_id) VALUES (?, ?, ?)",
            arrayOf(sourceId, kind.id, groupId),
        )
        execSQL(
            "UPDATE group_overrides SET hidden = ? WHERE source_id = ? AND kind = ? AND group_id = ?",
            arrayOf<Any>(if (hidden) 1L else 0L, sourceId, kind.id, groupId),
        )
    }

    /** Store [orderedGroupIds] as the user's order of [kind]'s groups. */
    fun setGroupOrder(sourceId: String, kind: IptvGroupKind, orderedGroupIds: List<String>) = transaction {
        orderedGroupIds.forEachIndexed { i, id ->
            execSQL(
                "INSERT OR IGNORE INTO group_overrides (source_id, kind, group_id) VALUES (?, ?, ?)",
                arrayOf(sourceId, kind.id, id),
            )
            execSQL(
                "UPDATE group_overrides SET sort_index = ? WHERE source_id = ? AND kind = ? AND group_id = ?",
                arrayOf<Any>(i.toLong(), sourceId, kind.id, id),
            )
        }
    }

    // ---- guide -----------------------------------------------------------------

    fun beginProgrammeImport(sourceId: String) = exec("DELETE FROM programmes_staging WHERE source_id = ?", sourceId)

    fun stageProgrammes(sourceId: String, programmes: List<IptvProgramme>) =
        insertMany("INSERT INTO programmes_staging ($PROGRAMME_COLUMNS) VALUES (${marks(16)})", programmes) { p ->
            programmeValues(sourceId, p.epgChannelId, p)
        }

    private fun programmeValues(sourceId: String, key: String, p: IptvProgramme): List<Any?> = listOf(
        sourceId, key, p.startSec, p.stopSec, p.title, p.subTitle, p.description, p.category, p.icon, p.episode,
        p.season, p.episodeNumber, p.rating, p.year, p.title.lowercase(), p.isNew,
    )

    /** Swap the staged guide in, in one transaction. Returns the rows now stored. */
    fun commitProgrammeImport(sourceId: String): Int {
        transaction {
            execSQL("DELETE FROM programmes WHERE source_id = ?", arrayOf(sourceId))
            execSQL(
                "INSERT INTO programmes ($PROGRAMME_COLUMNS) SELECT DISTINCT $PROGRAMME_COLUMNS FROM programmes_staging WHERE source_id = ?",
                arrayOf(sourceId),
            )
            execSQL("DELETE FROM programmes_staging WHERE source_id = ?", arrayOf(sourceId))
            // The per-channel guide rows went with the old guide: read them again.
            execSQL("DELETE FROM epg_fetched WHERE source_id = ?", arrayOf(sourceId))
        }
        return programmeCount(sourceId)
    }

    /** Whether guide key [key] has a programme overlapping `[fromSec, toSec)`. */
    fun hasProgrammes(sourceId: String, key: String, fromSec: Long, toSec: Long): Boolean = query(
        "SELECT 1 FROM programmes WHERE source_id = ? AND channel = ? AND stop > $fromSec AND start < $toSec LIMIT 1",
        arrayOf(sourceId, key),
    ) { it.moveToFirst() }

    /** Store a channel's guide read from the provider (replacing what overlaps) and when ([fetchedAtSec]). */
    fun putChannelProgrammes(sourceId: String, channelId: String, key: String, programmes: List<IptvProgramme>, fetchedAtSec: Long) =
        transaction {
            if (programmes.isNotEmpty()) {
                val first = programmes.minOf { it.startSec }
                val last = programmes.maxOf { it.stopSec }
                execSQL(
                    "DELETE FROM programmes WHERE source_id = ? AND channel = ? AND stop > $first AND start < $last",
                    arrayOf(sourceId, key),
                )
                compileStatement("INSERT INTO programmes ($PROGRAMME_COLUMNS) VALUES (${marks(16)})").use { s ->
                    for (p in programmes) {
                        s.bindAll(programmeValues(sourceId, key, p))
                        s.executeInsert()
                    }
                }
            }
            execSQL(
                "INSERT OR REPLACE INTO epg_fetched (source_id, channel_id, fetched_at) VALUES (?, ?, ?)",
                arrayOf<Any>(sourceId, channelId, fetchedAtSec),
            )
        }

    fun guideFetchedAt(sourceId: String, channelId: String): Long? = query(
        "SELECT fetched_at FROM epg_fetched WHERE source_id = ? AND channel_id = ?",
        arrayOf(sourceId, channelId),
    ) { c -> if (c.moveToFirst()) c.getLong(0) else null }

    fun guideFetchedCount(sourceId: String): Int = count("SELECT COUNT(*) FROM epg_fetched WHERE source_id = ?", sourceId)

    fun beginEpgChannelImport(sourceId: String) = exec("DELETE FROM epg_channels_staging WHERE source_id = ?", sourceId)

    fun stageEpgChannels(sourceId: String, rows: List<IptvEpgChannelRow>) = insertMany(
        "INSERT OR IGNORE INTO epg_channels_staging (source_id, id, display_name, name_norm, icon) VALUES (?, ?, ?, ?, ?)",
        rows,
    ) { r -> listOf(sourceId, r.id, r.displayName, r.norm, r.icon) }

    /** Swap the staged guide channels in (in the order staged). */
    fun commitEpgChannelImport(sourceId: String) = transaction {
        execSQL("DELETE FROM epg_channels WHERE source_id = ?", arrayOf(sourceId))
        execSQL(
            "INSERT OR IGNORE INTO epg_channels (source_id, id, display_name, name_norm, icon) " +
                "SELECT source_id, id, display_name, name_norm, icon FROM epg_channels_staging WHERE source_id = ? ORDER BY rowid",
            arrayOf(sourceId),
        )
        execSQL("DELETE FROM epg_channels_staging WHERE source_id = ?", arrayOf(sourceId))
    }

    fun replaceEpgChannels(sourceId: String, rows: List<IptvEpgChannelRow>) {
        beginEpgChannelImport(sourceId)
        stageEpgChannels(sourceId, rows)
        commitEpgChannelImport(sourceId)
    }

    fun epgChannels(sourceId: String): IptvEpgChannels = query(
        "SELECT id, display_name, name_norm, icon FROM epg_channels WHERE source_id = ? ORDER BY rowid",
        arrayOf(sourceId),
    ) { c ->
        val names = LinkedHashMap<String, String>()
        val byNorm = HashMap<String, String>()
        val icons = HashMap<String, String?>()
        while (c.moveToNext()) {
            val id = c.getString(0)
            names.putIfAbsent(id, c.getString(1))
            if (!icons.containsKey(id)) icons[id] = if (c.isNull(3)) null else c.getString(3)
            val norm = c.getString(2)
            if (norm.isNotEmpty()) byNorm.putIfAbsent(norm, id)
        }
        IptvEpgChannels(names, byNorm, icons)
    }

    private fun programmeFrom(c: Cursor) = IptvProgramme(
        epgChannelId = c.str("channel"),
        startSec = c.long("start"),
        stopSec = c.long("stop"),
        title = c.str("title"),
        subTitle = c.strOrNull("sub_title"),
        description = c.strOrNull("descr"),
        category = c.strOrNull("category"),
        icon = c.strOrNull("icon"),
        episode = c.strOrNull("episode"),
        season = c.intOrNull("season"),
        episodeNumber = c.intOrNull("ep"),
        rating = c.strOrNull("rating"),
        year = c.intOrNull("year"),
        isNew = (c.intOrNull("is_new") ?: 0) == 1,
    )

    private fun readProgrammes(sql: String, args: Array<String>): List<IptvProgramme> = query(sql, args) { c ->
        val out = ArrayList<IptvProgramme>(c.count)
        while (c.moveToNext()) out += programmeFrom(c)
        out
    }

    /** Raw (unshifted) programmes overlapping `[fromSec, toSec)`, optionally for some guide keys only. */
    fun programmes(sourceId: String, fromSec: Long, toSec: Long, channels: Set<String>? = null): List<IptvProgramme> {
        if (channels != null && channels.isEmpty()) return emptyList()
        if (channels == null) {
            return readProgrammes(
                "SELECT * FROM programmes WHERE source_id = ? AND stop > $fromSec AND start < $toSec ORDER BY channel, start",
                arrayOf(sourceId),
            )
        }
        val out = ArrayList<IptvProgramme>()
        for (slice in channels.toList().chunked(400)) {
            out += readProgrammes(
                "SELECT * FROM programmes WHERE source_id = ? AND channel IN (${marks(slice.size)}) AND stop > $fromSec " +
                    "AND start < $toSec ORDER BY channel, start",
                arrayOf(sourceId, *slice.toTypedArray()),
            )
        }
        return out
    }

    /** Programmes whose title contains [query], still running or later than [fromSec]. */
    fun searchProgrammes(sourceId: String, query: String, fromSec: Long, limit: Int = 50): List<IptvProgramme> = readProgrammes(
        "SELECT * FROM programmes WHERE source_id = ? AND stop > $fromSec AND title_lower LIKE ? ESCAPE '\\' ORDER BY start LIMIT $limit",
        arrayOf(sourceId, like(query)),
    )

    /** Future programmes titled exactly [titleLower] (raw times): series rules. */
    fun programmesTitled(sourceId: String, titleLower: String, fromSec: Long): List<IptvProgramme> = readProgrammes(
        "SELECT * FROM programmes WHERE source_id = ? AND title_lower = ? AND stop > $fromSec ORDER BY start",
        arrayOf(sourceId, titleLower),
    )

    fun programmeCount(sourceId: String): Int = count("SELECT COUNT(*) FROM programmes WHERE source_id = ?", sourceId)

    fun pruneProgrammes(sourceId: String, beforeSec: Long) = exec("DELETE FROM programmes WHERE source_id = ? AND stop < $beforeSec", sourceId)

    // ---- VOD -------------------------------------------------------------------

    fun beginVodImport(sourceId: String, kind: IptvGroupKind) =
        exec("DELETE FROM vod_staging WHERE source_id = ? AND kind = ?", sourceId, kind.id)

    fun stageVod(sourceId: String, kind: IptvGroupKind, rows: List<IptvVodRow>) {
        rowSeal.prepare()
        insertMany("INSERT OR REPLACE INTO vod_staging ($VOD_COLUMNS) VALUES (${marks(16)})", rows) { r ->
            listOf(
                sourceId, kind.id, r.id, r.name, r.name.lowercase(), r.categoryId, r.poster, r.rating, r.year, r.added,
                r.extension, r.plot, r.genre, r.sortIndex, seal(r.url), seal(encodeHeaders(r.headers)),
            )
        }
    }

    /** Swap the staged rows of [kind] and its [groups] in, in one transaction. */
    fun commitVodImport(sourceId: String, kind: IptvGroupKind, groups: List<IptvGroup>) = transaction {
        execSQL("DELETE FROM vod WHERE source_id = ? AND kind = ?", arrayOf(sourceId, kind.id))
        execSQL(
            "INSERT INTO vod ($VOD_COLUMNS) SELECT $VOD_COLUMNS FROM vod_staging WHERE source_id = ? AND kind = ?",
            arrayOf(sourceId, kind.id),
        )
        execSQL("DELETE FROM vod_staging WHERE source_id = ? AND kind = ?", arrayOf(sourceId, kind.id))
        execSQL("DELETE FROM groups WHERE source_id = ? AND kind = ?", arrayOf(sourceId, kind.id))
        insertGroupsIn(this, sourceId, groups)
    }

    fun replaceVod(sourceId: String, kind: IptvGroupKind, rows: List<IptvVodRow>, groups: List<IptvGroup>) {
        beginVodImport(sourceId, kind)
        stageVod(sourceId, kind, rows)
        commitVodImport(sourceId, kind, groups)
    }

    /** Without [addresses] the stream address and headers stay sealed and are left out. */
    private fun vodFrom(c: Cursor, addresses: Boolean) = IptvVodRow(
        sourceId = c.str("source_id"),
        kind = IptvGroupKind.parse(c.str("kind")),
        id = c.str("id"),
        name = c.str("name"),
        sortIndex = c.int("sort_index"),
        categoryId = c.strOrNull("category_id"),
        poster = c.strOrNull("poster"),
        rating = c.doubleOrNull("rating"),
        year = c.intOrNull("year"),
        added = c.longOrNull("added"),
        extension = c.strOrNull("ext"),
        plot = c.strOrNull("plot"),
        genre = c.strOrNull("genre"),
        url = if (addresses) open(c.strOrNull("url")) else null,
        headers = if (addresses) decodeHeaders(open(c.strOrNull("headers"))) else emptyMap(),
    )

    private fun vodOrder(sort: IptvVodSort, descending: Boolean): String {
        val dir = if (descending) "DESC" else "ASC"
        return when (sort) {
            IptvVodSort.NAME -> "v.name_lower $dir"
            // Plain `added` so `vod_added` serves it.
            IptvVodSort.ADDED -> "v.added $dir, v.sort_index"
            IptvVodSort.YEAR -> "COALESCE(v.year, 0) $dir, v.name_lower"
            IptvVodSort.RATING -> "COALESCE(v.rating, 0) $dir, v.name_lower"
            IptvVodSort.PLAYLIST -> "v.sort_index $dir"
        }
    }

    /** One page of movies or series (hidden categories left out) and the total. */
    fun vodPage(
        sourceId: String,
        kind: IptvGroupKind,
        offset: Int,
        limit: Int,
        categoryIds: Set<String>? = null,
        search: String? = null,
        sort: IptvVodSort = IptvVodSort.PLAYLIST,
        descending: Boolean = false,
        hiddenCategoryIds: Set<String> = emptySet(),
    ): Pair<List<IptvVodRow>, Int> {
        val where = mutableListOf("v.source_id = ?", "v.kind = ?")
        val args = mutableListOf(sourceId, kind.id)
        if (!categoryIds.isNullOrEmpty()) {
            where += "v.category_id IN (${marks(categoryIds.size)})"
            args += categoryIds
        }
        if (hiddenCategoryIds.isNotEmpty()) {
            where += "(v.category_id IS NULL OR v.category_id NOT IN (${marks(hiddenCategoryIds.size)}))"
            args += hiddenCategoryIds
        }
        if (!search.isNullOrBlank()) {
            where += "v.name_lower LIKE ? ESCAPE '\\'"
            args += like(search.trim())
        }
        val whereSql = where.joinToString(" AND ")
        val total = count("SELECT COUNT(*) FROM vod v WHERE $whereSql", *args.toTypedArray())
        val rows = query(
            "SELECT v.* FROM vod v WHERE $whereSql ORDER BY ${vodOrder(sort, descending)} LIMIT $limit OFFSET $offset",
            args.toTypedArray(),
        ) { c -> buildList { while (c.moveToNext()) add(vodFrom(c, addresses = false)) } }
        return rows to total
    }

    fun vodRow(sourceId: String, kind: IptvGroupKind, id: String): IptvVodRow? = query(
        "SELECT v.* FROM vod v WHERE v.source_id = ? AND v.kind = ? AND v.id = ?",
        arrayOf(sourceId, kind.id, id),
    ) { c -> if (c.moveToFirst()) vodFrom(c, addresses = true) else null }

    fun vodCount(sourceId: String, kind: IptvGroupKind): Int =
        count("SELECT COUNT(*) FROM vod WHERE source_id = ? AND kind = ?", sourceId, kind.id)

    // ---- favourites and recents --------------------------------------------------

    fun favoriteChannelIds(sourceId: String): List<String> = query(
        "SELECT channel_id FROM favorites WHERE source_id = ? ORDER BY sort_index",
        arrayOf(sourceId),
    ) { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    fun setFavoriteChannelIds(sourceId: String, channelIds: List<String>) = transaction {
        execSQL("DELETE FROM favorites WHERE source_id = ?", arrayOf(sourceId))
        compileStatement("INSERT OR REPLACE INTO favorites (source_id, channel_id, sort_index) VALUES (?, ?, ?)").use { s ->
            channelIds.forEachIndexed { i, id ->
                s.bindAll(listOf(sourceId, id, i))
                s.executeInsert()
            }
        }
    }

    fun addRecent(sourceId: String, channelId: String, atMs: Long) = transaction {
        execSQL("INSERT OR REPLACE INTO recents (source_id, channel_id, watched_at) VALUES (?, ?, ?)", arrayOf<Any>(sourceId, channelId, atMs))
        execSQL(
            "DELETE FROM recents WHERE source_id = ? AND channel_id NOT IN " +
                "(SELECT channel_id FROM recents WHERE source_id = ? ORDER BY watched_at DESC LIMIT $MAX_RECENTS)",
            arrayOf(sourceId, sourceId),
        )
    }

    /** Recently watched channel ids with their time (epoch ms), newest first. */
    fun recents(sourceId: String): List<Pair<String, Long>> = query(
        "SELECT channel_id, watched_at FROM recents WHERE source_id = ? ORDER BY watched_at DESC",
        arrayOf(sourceId),
    ) { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getLong(1)) } }

    // ---- progress ----------------------------------------------------------------

    fun saveProgress(p: IptvProgress) = exec(
        "INSERT OR REPLACE INTO progress (source_id, item_id, position_ms, duration_ms, watched, updated_at, meta) VALUES (?, ?, ?, ?, ?, ?, ?)",
        p.sourceId, p.itemId, p.positionMs, p.durationMs, p.watched, p.updatedAtMs, encodeHeaders(p.meta),
    )

    private fun progressFrom(c: Cursor) = IptvProgress(
        sourceId = c.str("source_id"),
        itemId = c.str("item_id"),
        positionMs = c.long("position_ms"),
        durationMs = c.long("duration_ms"),
        watched = c.int("watched") == 1,
        updatedAtMs = c.long("updated_at"),
        meta = decodeHeaders(c.strOrNull("meta")),
    )

    fun progress(sourceId: String, itemId: String): IptvProgress? = query(
        "SELECT * FROM progress WHERE source_id = ? AND item_id = ?",
        arrayOf(sourceId, itemId),
    ) { c -> if (c.moveToFirst()) progressFrom(c) else null }

    fun progressFor(sourceId: String, itemIds: Collection<String>): Map<String, IptvProgress> {
        val out = HashMap<String, IptvProgress>()
        for (slice in itemIds.toSet().toList().chunked(400)) {
            query(
                "SELECT * FROM progress WHERE source_id = ? AND item_id IN (${marks(slice.size)})",
                arrayOf(sourceId, *slice.toTypedArray()),
            ) { c -> while (c.moveToNext()) progressFrom(c).let { out[it.itemId] = it } }
        }
        return out
    }

    /** Started, unfinished items, most recent first. */
    fun inProgress(sourceId: String, limit: Int = 20): List<IptvProgress> = query(
        "SELECT * FROM progress WHERE source_id = ? AND watched = 0 AND position_ms > 0 ORDER BY updated_at DESC LIMIT $limit",
        arrayOf(sourceId),
    ) { c -> buildList { while (c.moveToNext()) add(progressFrom(c)) } }

    fun deleteProgress(sourceId: String, itemId: String) =
        exec("DELETE FROM progress WHERE source_id = ? AND item_id = ?", sourceId, itemId)

    // ---- reminders ---------------------------------------------------------------

    fun addReminder(r: IptvReminder) = exec(
        "INSERT OR REPLACE INTO reminders (source_id, channel_id, start, stop, title, channel_name) VALUES (?, ?, ?, ?, ?, ?)",
        r.sourceId, r.channelId, r.startSec, r.stopSec, r.title, r.channelName,
    )

    fun removeReminder(sourceId: String, channelId: String, startSec: Long) =
        exec("DELETE FROM reminders WHERE source_id = ? AND channel_id = ? AND start = $startSec", sourceId, channelId)

    fun reminders(sourceId: String, afterSec: Long? = null): List<IptvReminder> = query(
        "SELECT * FROM reminders WHERE source_id = ?${afterSec?.let { " AND start >= $it" } ?: ""} ORDER BY start",
        arrayOf(sourceId),
    ) { c ->
        buildList {
            while (c.moveToNext()) {
                add(IptvReminder(c.str("source_id"), c.str("channel_id"), c.long("start"), c.long("stop"), c.str("title"), c.strOrNull("channel_name")))
            }
        }
    }

    fun pruneReminders(sourceId: String, beforeSec: Long) =
        exec("DELETE FROM reminders WHERE source_id = ? AND start < $beforeSec", sourceId)

    // ---- recordings and rules ------------------------------------------------------

    fun putRecording(r: IptvRecording) = exec(
        "INSERT OR REPLACE INTO recordings (id, source_id, channel_id, channel_name, title, start, stop, state, path, bytes, error, " +
            "rule_id, episode) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        r.id, r.sourceId, r.channelId, r.channelName, r.title, r.startSec, r.stopSec, r.state.id, r.path, r.bytes, r.error,
        r.ruleId, r.episode,
    )

    private fun recordingFrom(c: Cursor) = IptvRecording(
        id = c.str("id"),
        sourceId = c.str("source_id"),
        channelId = c.str("channel_id"),
        channelName = c.strOrNull("channel_name"),
        title = c.str("title"),
        startSec = c.long("start"),
        stopSec = c.long("stop"),
        state = IptvRecordingState.parse(c.str("state")),
        path = c.strOrNull("path"),
        bytes = c.long("bytes"),
        error = c.strOrNull("error"),
        ruleId = c.strOrNull("rule_id"),
        episode = c.strOrNull("episode"),
    )

    /** Recordings of [sourceId], newest start first. */
    fun recordings(sourceId: String): List<IptvRecording> = query(
        "SELECT * FROM recordings WHERE source_id = ? ORDER BY start DESC",
        arrayOf(sourceId),
    ) { c -> buildList { while (c.moveToNext()) add(recordingFrom(c)) } }

    fun recording(id: String): IptvRecording? =
        query("SELECT * FROM recordings WHERE id = ?", arrayOf(id)) { c -> if (c.moveToFirst()) recordingFrom(c) else null }

    fun deleteRecording(id: String) = exec("DELETE FROM recordings WHERE id = ?", id)

    /** Every recording of every scope (the recorder works below the profile scope). */
    fun allRecordings(): List<IptvRecording> = query("SELECT * FROM recordings ORDER BY start", null) { c ->
        buildList { while (c.moveToNext()) add(recordingFrom(c)) }
    }

    /** Progress of a running recording, without touching its state. */
    fun setRecordingBytes(id: String, bytes: Long) = exec("UPDATE recordings SET bytes = ? WHERE id = ?", bytes, id)

    fun putRule(rule: IptvRecordingRule) = exec(
        "INSERT OR REPLACE INTO recording_rules (id, source_id, title, title_lower, channel_id, channel_name, any_channel, " +
            "new_only, keep_last, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        rule.id, rule.sourceId, rule.title, rule.title.lowercase(), rule.channelId, rule.channelName, rule.anyChannel,
        rule.newOnly, rule.keepLast, rule.createdAtSec,
    )

    fun rules(sourceId: String): List<IptvRecordingRule> = query(
        "SELECT * FROM recording_rules WHERE source_id = ? ORDER BY title_lower",
        arrayOf(sourceId),
    ) { c ->
        buildList {
            while (c.moveToNext()) {
                add(
                    IptvRecordingRule(
                        id = c.str("id"),
                        sourceId = c.str("source_id"),
                        title = c.str("title"),
                        channelId = c.str("channel_id"),
                        channelName = c.strOrNull("channel_name"),
                        anyChannel = c.int("any_channel") == 1,
                        newOnly = c.int("new_only") == 1,
                        keepLast = c.int("keep_last"),
                        createdAtSec = c.long("created_at"),
                    ),
                )
            }
        }
    }

    fun deleteRule(id: String) = exec("DELETE FROM recording_rules WHERE id = ?", id)

    // ---- sync state and meta -------------------------------------------------------

    fun recordSync(sourceId: String, kind: String, ok: Boolean, error: String? = null, count: Int = 0, nowMs: Long = System.currentTimeMillis()) {
        if (ok) {
            exec(
                "INSERT OR REPLACE INTO sync_state (source_id, kind, last_success, last_attempt, error, count) VALUES (?, ?, ?, ?, ?, ?)",
                sourceId, kind, nowMs, nowMs, error, count,
            )
        } else {
            transaction {
                execSQL("INSERT OR IGNORE INTO sync_state (source_id, kind) VALUES (?, ?)", arrayOf(sourceId, kind))
                execSQL(
                    "UPDATE sync_state SET last_attempt = ?, error = ? WHERE source_id = ? AND kind = ?",
                    arrayOf<Any?>(nowMs, error, sourceId, kind),
                )
            }
        }
    }

    fun syncRecord(sourceId: String, kind: String): IptvSyncRecord = query(
        "SELECT * FROM sync_state WHERE source_id = ? AND kind = ?",
        arrayOf(sourceId, kind),
    ) { c ->
        if (!c.moveToFirst()) IptvSyncRecord()
        else IptvSyncRecord(c.longOrNull("last_success"), c.longOrNull("last_attempt"), c.strOrNull("error"), c.int("count"))
    }

    fun putMeta(sourceId: String, key: String, value: String?) {
        if (value == null) exec("DELETE FROM source_meta WHERE source_id = ? AND key = ?", sourceId, key)
        else exec("INSERT OR REPLACE INTO source_meta (source_id, key, value) VALUES (?, ?, ?)", sourceId, key, value)
    }

    fun meta(sourceId: String, key: String): String? = query(
        "SELECT value FROM source_meta WHERE source_id = ? AND key = ?",
        arrayOf(sourceId, key),
    ) { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }

    /** [putMeta] for a value that holds addresses. */
    fun putSecretMeta(sourceId: String, key: String, value: String?) {
        if (value != null) rowSeal.prepare()
        putMeta(sourceId, key, seal(value))
    }

    fun secretMeta(sourceId: String, key: String): String? = open(meta(sourceId, key))

    /**
     * Forget everything of [sourceId]: imported data, the user's own rows and
     * the source itself. Recorded files are deleted by the caller.
     */
    fun deleteSource(sourceId: String) {
        transaction {
            for (table in IptvDatabase.SOURCE_TABLES) execSQL("DELETE FROM $table WHERE source_id = ?", arrayOf(sourceId))
            execSQL("DELETE FROM sources WHERE id = ?", arrayOf(sourceId))
        }
        IptvLog.i("removed the stored data of a source")
    }

    /** Recording file paths of [sourceId] (to delete with the source). */
    fun recordingPaths(sourceId: String): List<String> = query(
        "SELECT path FROM recordings WHERE source_id = ? AND path IS NOT NULL",
        arrayOf(sourceId),
    ) { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    companion object {
        const val BATCH = 2000
        const val MAX_RECENTS = 30
        private const val SEAL_BATCH = 500
        private const val ROW_KEY = "row_key"
        private const val ROWS_SEALED = "rows_sealed"
        private val SEALED_COLUMNS = mapOf(
            "channels" to listOf("url", "headers", "catchup_source"),
            "channels_staging" to listOf("url", "headers", "catchup_source"),
            "vod" to listOf("url", "headers"),
            "vod_staging" to listOf("url", "headers"),
        )

        const val CHANNEL_COLUMNS =
            "source_id, id, name, number, sort_index, grp, logo, url, tvg_id, tvg_name, tvg_shift, catchup, catchup_days, " +
                "catchup_source, radio, headers, xtream_id, epg_id, name_lower"

        const val PROGRAMME_COLUMNS =
            "source_id, channel, start, stop, title, sub_title, descr, category, icon, episode, season, ep, rating, year, " +
                "title_lower, is_new"

        const val VOD_COLUMNS =
            "source_id, kind, id, name, name_lower, category_id, poster, rating, year, added, ext, plot, genre, sort_index, url, headers"

        private const val CHANNEL_SELECT =
            "SELECT c.*, o.name AS o_name, o.number AS o_number, o.epg_id AS o_epg, o.hidden AS o_hidden, " +
                "o.shift_minutes AS o_shift FROM channels c " +
                "LEFT JOIN channel_overrides o ON o.source_id = c.source_id AND o.channel_id = c.id "
    }
}
