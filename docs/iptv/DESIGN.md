# IPTV in the Silo HEVC fork — design

Status: in progress on branch `feat/iptv` (worktree `/home/user/silo-iptv`). Ported from Plezilo's IPTV
(`edrock200/plezo`, branch `ccr-15c8f9c0-vmtb6e`; reference copy of the Dart sources and Plezilo's
`iptv-backend` skill in the scratchpad at `plezo-iptv/`). Read Plezilo's skill
(`plezo-iptv/.claude/skills/iptv-backend/SKILL.md`) first: its rules, formats, quirks and lessons apply here
unless this file says otherwise.

## Owner decisions (2026-12-16)

- Everything Plezilo has: sources (M3U address/file, Xtream login), XMLTV guides, Live TV (groups, channel
  list, guide grid, favourites, recents, catch-up), live player (zapping, number entry, last channel, info
  banner, mini guide, watch from start, reconnect), Xtream movies and series (and opt-in M3U movie files),
  local recording (+ series rules, keep-last, background service), reminders, 2/4-channel multiview,
  parental lock of groups, channel/group editors, search and Home integration.
- A **Live TV** tab appears in TV's top bar and the phone's bottom bar **only when the active Silo profile has
  at least one enabled IPTV source**. Sources are added in Settings (phone: Settings → Live TV; TV: a Live TV
  settings category).
- Sources, favourites, recents, progress, recordings, rules and reminders are **per Silo profile**
  (server id + account id + profile id). Nothing goes to the Silo server.
- One published build when everything is done.

## Non-negotiable rules (carried over from Plezilo)

- No sources ship with the app: no sample playlists, provider names or links. Test data uses `*.example`
  hosts / `iptv.test` and `127.0.0.1` only.
- Never log a stream, playlist, guide or API address (Xtream puts the login in the path and query). Log
  decisions with the `[iptv]` tag, counts and status codes only. Never store an Xtream stream URL; build it
  when played or recorded.
- Credentials (playlist address, Xtream server/username/password, guide addresses) are encrypted at rest.
- Never send Silo credentials to an IPTV host (player data source, image loader, HTTP client).
- Large sources: stream everything (lines, XML events, JSON array elements), write in batches of ~2000 rows
  into staging tables, swap in with one transaction. Never hold a whole list in memory. A failed import
  never commits. Automatic refreshes start late (60 s after start and after Home loaded, max 3 min);
  crash-loop guard as in Plezilo.
- Strings: English only, in `android-shared/src/androidMain/res/values/strings_fork.xml`, prefixed
  `fork_iptv_`. Accessed as `org.siloserver.silo.common.R.string.fork_iptv_*`. Never add app `strings.xml`.
- Every TV screen works with the D-pad; every phone screen with touch.
- Keep upstream files' edits small (one-line hooks); put code in new files. The fork is rebased onto upstream
  every 8 hours, so every edit to an upstream file is a future conflict.

## Code layout

| Area | Location (package) |
|---|---|
| Core (models, parsers, Xtream, catch-up, store, refresh, client, player session logic, recorder, reminders, scope) | `android-shared/src/androidMain/kotlin/org/siloserver/silo/common/iptv/` (`org.siloserver.silo.common.iptv`, sub-packages `parse`, `xtream`, `store`, `sync`, `live`, `record`, `remind`, `multiview`) |
| Shared Compose (player surface, OSD pieces usable by both apps) | `org.siloserver.silo.common.iptv.ui` (android-shared) |
| Core tests | `android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/iptv/` (JUnit4 + Robolectric + coroutines-test + okhttp mockwebserver), fake provider `FakeIptvProvider` there |
| DI | `org.siloserver.silo.common.iptv.di.iptvModule` (android-shared), added to both Applications' `modules(...)` lists |
| TV UI | `androidTvApp/.../tv/ui/screens/livetv/` |
| Phone UI | `androidApp/.../android/ui/screens/livetv/` |

## Storage

- Own SQLite database `iptv.db` through the framework `SQLiteOpenHelper` (WAL, plain SQL, no Room/KSP), so
  guides of hundreds of thousands of rows never touch `silo.db`'s migrations. All queries off the main
  thread (`Dispatchers.IO`). Schema = Plezilo's (`iptv_store.dart` `_schema`), versioned with `onUpgrade`.
- Sources live in a `sources` table: `id TEXT PK, scope TEXT NOT NULL, sort_index INT, enabled INT,
  created_at INT, config BLOB` where `config` is the source settings JSON (`IptvSourceConfig`,
  kotlinx.serialization) **encrypted** with an Android Keystore AES-GCM key (`IptvSecretBox`; alias
  `silo_iptv_config_v1`). `scope` = `IptvScope.key` = sha256(`serverId|accountId|profileId`) hex, first 32.
  Every other table is keyed by `source_id`, so a profile sees only its own sources' rows.
- Stream addresses, headers, archive templates and the playlist's own guide addresses are sealed too
  (`IptvRowSeal`): AES-GCM with a random row key that `IptvSecretBox` seals in `scope_meta` (scope `''`, key
  `row_key`), because one Keystore call per row is far too slow for large playlists. Lists never carry
  addresses; only `IptvStore.channel` and `vodRow` open them. Rows from before build 115 are sealed once at start.
- `IptvScopeProvider` (singleton) exposes `scope: StateFlow<IptvScope?>` built from
  `TokenManager.snapshotCurrentScope()` + `ServerRegistry.activeAccountId`, refreshed on
  `IdentityTransitionBarrier.transitions` (DID_CHANGE) — see `ImageCapabilitiesSession.start()`. A profile
  switch also re-locks parental groups.
- Removing a source deletes its rows in every table and its recording files. Signing out of an account does
  not delete IPTV data (the profile can sign in again); "Remove source" does.

## Core API (what the UI and player use)

`IptvRepository` (Koin singleton) is the only entry point for screens. The precise signatures are in
[CORE-API.md](CORE-API.md); the summary below reflects the code as built:

- `sources: StateFlow<List<IptvSource>>` (active scope), `hasLiveTv: StateFlow<Boolean>` (≥1 enabled source
  with ≥1 channel, or a refresh in progress for a new source) — drives the tab.
- `addSource(config)`, `updateSource(id, config)`, `removeSource(id)`, `setEnabled(id, on)`, `reorderSources`,
  `importPlaylistFile(uri)`, `refresh(id, kind)` (fire and forget) / `refreshAndWait(id, kind)`,
  `status(id): StateFlow<IptvRefreshStatus>`, `testXtreamLogin(...)`.
- Channels are addressed by `IptvChannelRef(sourceId, channelId)` (ids are unique per source only).
  Live: `groups()`, `shownChannels()` — one list across the profile's enabled sources (source order, group
  order, playlist order), numbered across the list, hidden/locked removed, cached per data/parental revision —
  `channel(sourceId, id)`, `nowNext(refs)`, `schedule(refs?, fromSec, toSec)`, `guideRowsShown(refs)`,
  `searchChannels(q)`, `searchProgrammes(q)`, favourites (list, toggle, reorder), recents.
- **Programme times are epoch seconds** (`IptvProgramme.startSec/stopSec`); everything else is epoch ms.
- Editors: group overrides (hide, order, lock), channel overrides (hide, name, number, guide id, shift).
- Parental: `setParentalPin`, `unlockParental(pin)`, `lockParental()`, `parentalUnlocked`.
- VOD: `vodCategories(sourceId, kind)`, `vodPage(sourceId, kind, categoryId, sort, …)`, `movie(sourceId, id)`,
  `series(sourceId, id)`, `episodes(sourceId, seriesId)`, progress (`saveProgress`, `continueWatching`, watched ≥ 90 %).
- Playback: `liveStream(sourceId, channelId, atEpochMs?) : IptvResult<IptvStreamRequest(url, headers, isLive,
  catchup)>`, `catchupUrl(...)`, `vodStream(sourceId, itemId)`, `recordingStream(id)`, `recordingTarget(...)`.
- Recording (data only): `recordings`, `scheduleRecording(sourceId, channelId, programme)`, `putRecording`,
  `cancelRecording`/`deleteRecording`, rules (`newRule`, `saveRule`, `deleteRule`), `programmesTitled`.
  Reminders: `reminders`, `toggleReminder(sourceId, channelId, programme)`.
- `dataRevision: StateFlow<Long>` bumped after every refresh or user change; `guideRevision` when per-channel
  guide rows arrive; screens reload on them.
- Failures are typed: `IptvResult<T>` / `IptvError` (UI maps to `fork_iptv_*` strings).

Ids: as Plezilo (`iptv_ids.dart`): channels `x<stream_id>` (Xtream) or `sha1(group,name,tvg-id)[:16]` (M3U,
`~2` for duplicates); VOD `m<id>`, series `s<id>`, episodes `e<series>.<ep>`, recordings by uuid.

## Navigation contract (shared between UI and player work)

`org.siloserver.silo.common.iptv.IptvRoutes` (android-shared) defines route strings and builders used by both
apps:

- `livePlayer(sourceId, channelId, startAtEpochMs = null)` — the live player (zapping across the active
  scope's shown channels).
- `vodPlayer(sourceId, itemId, resumeMs = null)` — movies/episodes.
- `recordingPlayer(recordingId)` — a finished recording (local file).
- `multiview(sourceId?, channelId?)` — 2/4 multiview.
- `sourceSettings(sourceId)`, `addSource`, `groupEditor(sourceId)`, `channelEditor(sourceId)`.
TV registers them in `TvAppNavigation`'s NavHost, phone in `AppNavigation`'s NavHost, through one helper per
app (`tvIptvGraph(navController)` / `phoneIptvGraph(navController)`) living in the IPTV packages.

## Live TV tab contents (both apps)

Sub-tabs: **Guide** (grid: channels × time, now line, past programmes playable when the channel has catch-up),
**Channels** (group bar + list with now/next), **Favorites** (saved order, reorder), **Recordings**
(scheduled, recorded, rules), **Movies**, **Series** (only when the source has VOD). Group bar filters the
guide and channel list. Program details sheet: watch / watch from start / record / record series / remind.
Multiview button (when ≥1 channel). Empty state with "Add a source" when every source is empty.

## Player

Own lightweight player, not `SiloPlaybackService` (which is tied to Silo items): `IptvPlayerController`
(android-shared) builds an ExoPlayer with an `OkHttpDataSource.Factory` on a **plain OkHttp client** (no Silo
interceptors; default User-Agent "Silo"; source/channel User-Agent and Referer via
`setDefaultRequestProperties`), HLS + progressive (TS) + DASH, `DefaultRenderersFactory` with decoder
fallback, plus the HEVC level override where the Silo player applies it. Live session logic (`IptvLiveSession`:
catch-up window, `streamUrlAt(offset)`, live edge within 45 s, recover with back-off 1/2/4/8/15 s, probing),
`LiveChannelZapper` (queued zaps, digit entry 1.8 s, last channel) are pure Kotlin, unit-tested.
TV: Up/Down/Channel±/Page± zap when the controls are hidden, digits type a number, OK opens the mini guide,
Info banner, Left/Right seek within catch-up, Back exits. Phone: swipe up/down zaps, a channel sheet, the
same mini guide.

## Background work

- Refresh: `IptvRefreshScheduler` (in-process, checks every 15 min while the app runs, late start as above)
  plus a periodic WorkManager `IptvRefreshWorker` (6 h, connected network) registered in both
  `AppWorkerFactory` and `TvWorkerFactory`.
- Recording: `IptvRecorder` (TS byte copy with reconnect; HLS segment polling) in the app process;
  `IptvRecordingService` foreground service (`dataSync`) keeps the process alive while a recording runs or is
  due within 12 h and the app is in the background. Add `FOREGROUND_SERVICE_DATA_SYNC` to the TV manifest.
  Recordings due while the app is closed are marked missed (as Plezilo).
- Reminders: phone — a notification at the programme start (AlarmManager `setWindow`, inexact, receiver in
  android-shared, `POST_NOTIFICATIONS` already requested); TV — in-app dialog while the app runs ("Watch now").

## Parental lock

Groups can be locked per source. Locked groups are hidden until unlocked with the **IPTV PIN** (set in Live TV
settings, per profile, stored as a salted PBKDF2 hash in `iptv.db` `scope_meta`, encrypted with `IptvSecretBox`). Unlock lasts until the app
restarts or the profile switches.

## Testing

Unit tests for every parser and decision (port Plezilo's tests), store tests on Robolectric, sync/client
against `FakeIptvProvider` (MockWebServer: `player_api.php`, `xmltv.php`, `/playlist.m3u`, `/epg.xml(.gz)`,
dummy TS). Large-source tests (60k channels, 200k programmes) must stay within a small heap.

## Build discipline for parallel work

Only one Gradle build at a time on this 4-core / 15 GB machine. Every Gradle invocation is wrapped:
`flock /tmp/claude-0/fork-work/gradle.lock ./gradlew -q -I /tmp/claude-0/fork-work/mirror.gradle
-Dorg.gradle.jvmargs=-Xmx6g -Pkotlin.compiler.execution.strategy=in-process -Dorg.gradle.parallel=false
--max-workers=2 <tasks>`. `ANDROID_HOME=/home/user/android-sdk`.
