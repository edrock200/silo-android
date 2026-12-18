package org.siloserver.silo.common.iptv.store

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * The IPTV database `iptv.db`: a framework SQLite file of its own (plain SQL,
 * WAL), apart from Room's `silo.db`, so guides of hundreds of thousands of
 * rows never weigh on the app database's migrations and a source's data can be
 * dropped at once. Schema = Plezilo's (`iptv_store.dart` `_schema`, v4) plus
 * `sources` and `scope_meta`.
 *
 * [name] null opens an in-memory database (tests).
 */
class IptvDatabase(context: Context, name: String? = FILE_NAME) :
    SQLiteOpenHelper(context, name, null, VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        if (db.path != ":memory:") db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        for (statement in SCHEMA) db.execSQL(statement)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 is the first. Later versions: ALTER TABLE here, then the
        // idempotent schema (CREATE … IF NOT EXISTS) adds new tables.
        for (statement in SCHEMA) db.execSQL(statement)
    }

    companion object {
        const val FILE_NAME = "iptv.db"
        const val VERSION = 1

        /** Tables keyed by `source_id` (dropped with a source). */
        val SOURCE_TABLES = listOf(
            "channels", "channels_staging", "groups", "programmes", "programmes_staging", "epg_channels",
            "epg_channels_staging", "epg_fetched", "vod", "vod_staging", "channel_overrides", "group_overrides",
            "favorites", "recents", "progress", "reminders", "recordings", "recording_rules", "sync_state",
            "source_meta",
        )

        private const val CHANNEL_COLUMNS_DDL =
            "source_id TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, number TEXT, sort_index INTEGER NOT NULL, " +
                "grp TEXT, logo TEXT, url TEXT NOT NULL, tvg_id TEXT, tvg_name TEXT, tvg_shift REAL, " +
                "catchup TEXT, catchup_days INTEGER, catchup_source TEXT, radio INTEGER NOT NULL DEFAULT 0, " +
                "headers TEXT, xtream_id TEXT, epg_id TEXT, name_lower TEXT NOT NULL, PRIMARY KEY (source_id, id)"

        private const val PROGRAMME_COLUMNS_DDL =
            "source_id TEXT NOT NULL, channel TEXT NOT NULL, start INTEGER NOT NULL, stop INTEGER NOT NULL, " +
                "title TEXT NOT NULL, sub_title TEXT, descr TEXT, category TEXT, icon TEXT, episode TEXT, " +
                "season INTEGER, ep INTEGER, rating TEXT, year INTEGER, title_lower TEXT NOT NULL, " +
                "is_new INTEGER NOT NULL DEFAULT 0"

        private const val VOD_COLUMNS_DDL =
            "source_id TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, name_lower TEXT NOT NULL, " +
                "category_id TEXT, poster TEXT, rating REAL, year INTEGER, added INTEGER, ext TEXT, plot TEXT, genre TEXT, " +
                "sort_index INTEGER NOT NULL, url TEXT, headers TEXT, PRIMARY KEY (source_id, kind, id)"

        private const val EPG_CHANNEL_COLUMNS_DDL =
            "source_id TEXT NOT NULL, id TEXT NOT NULL, display_name TEXT NOT NULL, name_norm TEXT NOT NULL, icon TEXT, " +
                "PRIMARY KEY (source_id, id, name_norm)"

        val SCHEMA = listOf(
            // Sources of every scope; config is the encrypted IptvSourceConfig JSON.
            "CREATE TABLE IF NOT EXISTS sources (id TEXT NOT NULL PRIMARY KEY, scope TEXT NOT NULL, " +
                "sort_index INTEGER NOT NULL DEFAULT 0, enabled INTEGER NOT NULL DEFAULT 1, created_at INTEGER NOT NULL, " +
                "config BLOB NOT NULL)",
            "CREATE INDEX IF NOT EXISTS sources_scope ON sources (scope, sort_index)",
            // Per-scope settings (the IPTV PIN hash, encrypted).
            "CREATE TABLE IF NOT EXISTS scope_meta (scope TEXT NOT NULL, key TEXT NOT NULL, value BLOB, " +
                "PRIMARY KEY (scope, key))",
            "CREATE TABLE IF NOT EXISTS channels ($CHANNEL_COLUMNS_DDL)",
            "CREATE INDEX IF NOT EXISTS channels_sort ON channels (source_id, sort_index)",
            "CREATE TABLE IF NOT EXISTS channels_staging ($CHANNEL_COLUMNS_DDL)",
            "CREATE INDEX IF NOT EXISTS channels_epg ON channels (source_id, epg_id)",
            "CREATE INDEX IF NOT EXISTS channels_grp ON channels (source_id, grp)",
            "CREATE TABLE IF NOT EXISTS groups (source_id TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, " +
                "name TEXT NOT NULL, sort_index INTEGER NOT NULL, PRIMARY KEY (source_id, kind, id))",
            "CREATE TABLE IF NOT EXISTS programmes ($PROGRAMME_COLUMNS_DDL)",
            "CREATE INDEX IF NOT EXISTS programmes_channel_time ON programmes (source_id, channel, start)",
            "CREATE INDEX IF NOT EXISTS programmes_time ON programmes (source_id, stop, start)",
            "CREATE TABLE IF NOT EXISTS programmes_staging ($PROGRAMME_COLUMNS_DDL)",
            "CREATE INDEX IF NOT EXISTS programmes_staging_source ON programmes_staging (source_id)",
            "CREATE TABLE IF NOT EXISTS epg_channels ($EPG_CHANNEL_COLUMNS_DDL)",
            "CREATE INDEX IF NOT EXISTS epg_channels_norm ON epg_channels (source_id, name_norm)",
            "CREATE TABLE IF NOT EXISTS epg_fetched (source_id TEXT NOT NULL, channel_id TEXT NOT NULL, " +
                "fetched_at INTEGER NOT NULL, PRIMARY KEY (source_id, channel_id))",
            "CREATE TABLE IF NOT EXISTS epg_channels_staging ($EPG_CHANNEL_COLUMNS_DDL)",
            "CREATE TABLE IF NOT EXISTS vod ($VOD_COLUMNS_DDL)",
            "CREATE INDEX IF NOT EXISTS vod_category ON vod (source_id, kind, category_id, sort_index)",
            "CREATE TABLE IF NOT EXISTS vod_staging ($VOD_COLUMNS_DDL)",
            "CREATE INDEX IF NOT EXISTS vod_added ON vod (source_id, kind, added)",
            "CREATE TABLE IF NOT EXISTS channel_overrides (source_id TEXT NOT NULL, channel_id TEXT NOT NULL, " +
                "hidden INTEGER NOT NULL DEFAULT 0, name TEXT, number TEXT, epg_id TEXT, " +
                "shift_minutes INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (source_id, channel_id))",
            "CREATE TABLE IF NOT EXISTS group_overrides (source_id TEXT NOT NULL, kind TEXT NOT NULL, " +
                "group_id TEXT NOT NULL, hidden INTEGER NOT NULL DEFAULT 0, sort_index INTEGER, " +
                "PRIMARY KEY (source_id, kind, group_id))",
            "CREATE TABLE IF NOT EXISTS favorites (source_id TEXT NOT NULL, channel_id TEXT NOT NULL, " +
                "sort_index INTEGER NOT NULL, PRIMARY KEY (source_id, channel_id))",
            "CREATE TABLE IF NOT EXISTS recents (source_id TEXT NOT NULL, channel_id TEXT NOT NULL, " +
                "watched_at INTEGER NOT NULL, PRIMARY KEY (source_id, channel_id))",
            "CREATE TABLE IF NOT EXISTS progress (source_id TEXT NOT NULL, item_id TEXT NOT NULL, " +
                "position_ms INTEGER NOT NULL, duration_ms INTEGER NOT NULL, watched INTEGER NOT NULL DEFAULT 0, " +
                "updated_at INTEGER NOT NULL, meta TEXT, PRIMARY KEY (source_id, item_id))",
            "CREATE INDEX IF NOT EXISTS progress_updated ON progress (source_id, updated_at)",
            "CREATE TABLE IF NOT EXISTS reminders (source_id TEXT NOT NULL, channel_id TEXT NOT NULL, " +
                "start INTEGER NOT NULL, stop INTEGER NOT NULL, title TEXT NOT NULL, channel_name TEXT, " +
                "PRIMARY KEY (source_id, channel_id, start))",
            "CREATE TABLE IF NOT EXISTS recordings (id TEXT NOT NULL PRIMARY KEY, source_id TEXT NOT NULL, " +
                "channel_id TEXT NOT NULL, channel_name TEXT, title TEXT NOT NULL, start INTEGER NOT NULL, " +
                "stop INTEGER NOT NULL, state TEXT NOT NULL, path TEXT, bytes INTEGER NOT NULL DEFAULT 0, error TEXT, " +
                "rule_id TEXT, episode TEXT)",
            "CREATE INDEX IF NOT EXISTS recordings_rule ON recordings (rule_id)",
            "CREATE TABLE IF NOT EXISTS recording_rules (id TEXT NOT NULL PRIMARY KEY, source_id TEXT NOT NULL, " +
                "title TEXT NOT NULL, title_lower TEXT NOT NULL, channel_id TEXT NOT NULL, channel_name TEXT, " +
                "any_channel INTEGER NOT NULL DEFAULT 0, new_only INTEGER NOT NULL DEFAULT 0, " +
                "keep_last INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS sync_state (source_id TEXT NOT NULL, kind TEXT NOT NULL, last_success INTEGER, " +
                "last_attempt INTEGER, error TEXT, count INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (source_id, kind))",
            "CREATE TABLE IF NOT EXISTS source_meta (source_id TEXT NOT NULL, key TEXT NOT NULL, value TEXT, " +
                "PRIMARY KEY (source_id, key))",
        )
    }
}
