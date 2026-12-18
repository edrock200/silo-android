# IPTV core API (for the UI, player and recording tasks)

Package root `org.siloserver.silo.common.iptv` (android-shared). Everything here is per **active Silo profile**;
nothing goes to the Silo server. Screens use only `IptvRepository` (Koin singleton) plus the model classes;
the store, sync and Xtream classes are internal plumbing (listed at the end for the recorder and tests).

Conventions:

- **Programme times are epoch SECONDS** (`startSec`, `stopSec`, `fromSec`, `toSec`), as XMLTV. Everything
  else is epoch **milliseconds** (`…Ms`, `atEpochMs`, `updatedAtMs`).
- Channel ids are unique **within a source** only: channels are addressed by `IptvChannelRef(sourceId, channelId)`.
- Suspend functions do their database work on `Dispatchers.IO`; call them from any coroutine.
- Never log a `url` from these APIs (Xtream puts the login in it). Use `IptvLog` (`[iptv]`) and
  `IptvRedactor.describe(e)` for failures.
- Failures surfaced to the UI are `IptvError` (sealed) inside `IptvResult`; map them to `fork_iptv_*` strings.

## Wiring (integrator)

| Symbol | Meaning |
|---|---|
| `di.iptvModule` | Koin module: `IptvSecretBox` (Keystore), `IptvDatabase`, `IptvStore`, `IptvHttp`, `IptvScopeProvider` (+ bound as `IptvScopeSource`), `IptvRefreshScheduler`, `IptvRepository`, and a `CoroutineScope` named `IPTV_SCOPE` (SupervisorJob + `iptvExceptionHandler`, which logs an uncaught failure instead of crashing the app; the repository also catches store failures itself, so an unreadable `iptv.db` means "no Live TV"). Building the database and secret box opens nothing, so `koinInject<IptvRepository>()` on the main thread cannot throw. Needs the apps' `TokenManager`, `ServerRegistry`, `IdentityTransitionBarrier`. |
| `di.startIptv(koin: Koin, context: Context)` | Call once after `startKoin` (in the existing `runCatching` starters): starts the scope provider, `IptvRepository.start()` (which starts the refresh scheduler) and schedules `IptvRefreshWorker` (6 h) **only when the device has a source** (any profile; cancelled otherwise). Register the worker in the factories first. |
| `sync.IptvRefreshWorker(appContext, params, store: IptvStore, scheduler: IptvRefreshScheduler)` | `CoroutineWorker`; build it in `AppWorkerFactory` / `TvWorkerFactory` for `IptvRefreshWorker::class.java.name`. `IptvRefreshWorker.schedule(context)` / `.cancel(context)` / `.setScheduled(context, hasSources)` (never throws). The repository schedules it after `addSource` and cancels it when `removeSource` removed the device's last source; the worker cancels itself when it finds none. |
| `IptvRepository.homeLoaded()` | Call when Home's first load settled: automatic refreshes start 60 s after start AND after this (at most 3 min). |

## IptvRepository

### State flows

| Member | Meaning |
|---|---|
| `scope: StateFlow<IptvScope?>` | The profile the data belongs to (null while signed out / switching). |
| `sources: StateFlow<List<IptvSource>>` | The profile's sources in the user's order (enabled or not). |
| `hasLiveTv: StateFlow<Boolean>` | Show the Live TV tab: an enabled source has channels, or one is being read. |
| `dataRevision: StateFlow<Long>` | Bumped after every refresh, scope switch and user change: reload on it. |
| `guideRevision: StateFlow<Long>` | Bumped when per-channel guide rows arrived (Xtream fallback): re-read schedules. |
| `parentalUnlocked: StateFlow<Boolean>` | Locked groups shown. False on start and after every profile switch. |
| `status(sourceId): StateFlow<IptvRefreshStatus>` | Refresh progress and last outcomes (playlist/guide/vod records, guide state). |

### Sources

| Function | Meaning |
|---|---|
| `suspend addSource(config: IptvSourceConfig, refresh: Boolean = true): IptvResult<IptvSource>` | Validates, encrypts, stores; with `refresh` reads channels now, then guide + VOD. Fails `Invalid` without a profile, `Unknown(IptvRepository.STORAGE_ERROR)` when the Keystore or `iptv.db` refuses the write (the screens show `fork_iptv_ui_error_storage`). |
| `suspend updateSource(sourceId, config): IptvResult<IptvSource>` | Saves settings; a changed address/login/guide list/VOD switch/guide window re-reads (`ALL`). Storage failure as `addSource`. |
| `suspend removeSource(sourceId)` | Deletes every row, recording files and the playlist file copy. |
| `suspend setEnabled(sourceId, enabled: Boolean)` / `suspend reorderSources(ids: List<String>)` | |
| `suspend importPlaylistFile(uri: Uri): IptvResult<String>` | Copies a picked `content://` playlist into app storage; put the path in `config.m3uFilePath` (type `M3U_FILE`). |
| `refresh(sourceId, kind: IptvRefreshKind = ALL)` | Read now, fire and forget (never held back). Watch `status`. |
| `suspend refreshAndWait(sourceId, kind = ALL): IptvError?` | Read now and wait; first error or null. |
| `suspend testXtreamLogin(server, username, password, userAgent: String? = null): IptvResult<XtreamAccount>` | Check a login before adding (`LoginRefused`, `Timeout`, `Http(n)`, `NotJson`, `Network`). |
| `suspend xtreamAccount(sourceId): XtreamAccount?` | The stored account answer (status, expiry, connections). |
| `reloadSources()` | Re-read sources (normally automatic). |

`IptvRefreshKind`: `ALL` (channels → guide → VOD), `PLAYLIST`, `GUIDE`, `VOD`, `GUIDE_AND_VOD`.

### Live

| Function | Meaning |
|---|---|
| `suspend shownChannels(): List<IptvShownChannel>` | All enabled sources' shown channels in order (source order, group order, playlist order), numbered across the list; hidden channels/groups and locked groups (while locked) left out. Cached per revision. Use for the guide, channel list and zapping. |
| `suspend groups(sourceId: String? = null): List<IptvGroup>` | Shown live groups (bar filter), per source in order. `IptvGroup.id` = name for live groups. |
| `suspend channel(sourceId, channelId): IptvShownChannel?` | One channel; also hidden/locked ones (then with its own number). |
| `suspend shownByRefs(refs): List<IptvShownChannel>` | Shown channels for refs, in that order (hidden ones dropped), without building the full list. |
| `suspend nowNext(refs: List<IptvChannelRef>, atEpochMs: Long? = null): Map<IptvChannelRef, IptvNowNext>` | Stored guide, else the Xtream per-channel guide (waits ≤ 8 s). |
| `suspend schedule(refs: List<IptvChannelRef>?, fromSec, toSec): Map<IptvChannelRef, List<IptvProgramme>>` | Shifted programmes overlapping the window, sorted; `null` refs = every shown channel. |
| `guideRowsShown(refs)` | Grid rows on screen: Xtream channels without a guide fetch their own in the background (bumps `guideRevision`). |
| `suspend searchChannels(query, limit = 30)` / `suspend searchProgrammes(query, limit = 30): List<IptvProgrammeHit>` | Search (programmes running or later). |
| `suspend favorites()`, `suspend isFavorite(ref)`, `suspend toggleFavorite(ref): Boolean`, `suspend reorderFavorites(refs)` | Favourites (stored per source; toggle returns the new state). |
| `suspend recents(limit = 30)`, `suspend addRecent(ref)` | Recently tuned channels (30 per source kept). |

### Playback

| Function | Meaning |
|---|---|
| `suspend liveStream(sourceId, channelId, atEpochMs: Long? = null, recordRecent = true): IptvResult<IptvStreamRequest>` | Live address + headers + `catchup` window. With `atEpochMs` > 45 s behind now and inside the archive: the catch-up address (`isLive=false`, `startedAtEpochMs`). Outside the archive: `Invalid`. Adds to recents. |
| `suspend catchupUrl(sourceId, channelId, startEpochMs, durationMs: Long? = null): String?` | Archive address from a point (duration default: up to now). For `IptvLiveSession.streamUrlAt(offset)`. |
| `catchupWindow(channel: IptvChannel): IptvCatchupWindow?` | `startEpochMs` (now − days) … `endEpochMs` (now), `days`. |
| `headersOf(source, channel): Map<String,String>` | Source UA/Referer, then the channel's own headers. |
| `suspend vodStream(sourceId, itemId): IptvResult<IptvStreamRequest>` | Movie (`m…`) or episode (`e…`) address + headers. |
| `suspend recordingStream(recordingId): IptvStreamRequest?` | `file://` of a finished recording. |
| `suspend recordingTarget(sourceId, channelId): IptvStreamRequest?` | What the recorder fetches (live address + headers, no recent). |
| `LIVE_EDGE_SLACK_MS = 45_000` | Behind-now slack that still counts as live. |

`IptvStreamRequest(url, headers, isLive, catchup: IptvCatchupWindow?, startedAtEpochMs: Long?)`. The player sets
`headers` with `OkHttpDataSource.Factory.setDefaultRequestProperties` on a plain OkHttp client (default UA "Silo"
only when `headers` has none). `IptvSourceConfig.DEFAULT_USER_AGENT = "Silo"`.

### Editors

| Function | Meaning |
|---|---|
| `suspend allGroups(sourceId, kind = LIVE): List<IptvGroup>` | Every group with `hidden`, `locked`, `count`, in display order. |
| `suspend setGroupHidden(sourceId, kind, groupId, hidden)` / `suspend setGroupOrder(sourceId, kind, ids)` | |
| `suspend setGroupLocked(sourceId, groupName, locked)` | Parental lock of a live group (stored in the source config). |
| `suspend editorChannels(sourceId): List<IptvChannel>` | Every channel (hidden included), playlist order, overrides applied. |
| `suspend channelOverride(sourceId, channelId): IptvChannelOverride?` / `suspend setChannelOverride(sourceId, channelId, override)` | `store.IptvChannelOverride(hidden, name, number, epgId, shiftMinutes)`; an empty one removes it. |
| `suspend guideChannels(sourceId): IptvEpgChannels` | Guide channels (`names` id → name, `byNorm`, `icons`) to pick a guide by hand. |

### Parental lock (per profile)

`suspend hasParentalPin()`, `suspend setParentalPin(pin: String?): Boolean` (null removes; false when it could not be
stored, the screens say so with `fork_iptv_ui_error_pinNotSaved`), `suspend unlockParental(pin): Boolean` (false also when
the stored PIN cannot be read), `lockParental()`. Without a PIN locked groups cannot be unlocked.

While locked, a channel of a locked group is never played, however it is opened (reminder, search, "Watch now",
recordings, a stale zapping list): `suspend isChannelLocked(sourceId, channelId)` is true, the live player shows status
`LOCKED` ("Show locked groups with your IPTV PIN in Live TV", Back leaves), multiview leaves the box empty, and
`recordings()` leaves out (and `recordingStream` refuses) recordings of locked channels until the groups are shown.

### Movies and series

| Function | Meaning |
|---|---|
| `suspend vodCounts(sourceId): Pair<Int, Int>` | Movies, series stored (show the tabs when > 0). |
| `suspend vodCategories(sourceId, kind: IptvGroupKind)` | `MOVIE` / `SERIES` categories shown, with counts. |
| `suspend vodPage(sourceId, kind, categoryId = null, sort = PLAYLIST, descending = false, search = null, offset = 0, limit = 60): IptvVodPage` | `rows`, `total`, `progress` (by `IptvVodRow.itemId`). `IptvVodSort`: `PLAYLIST, NAME, ADDED, RATING, YEAR`. |
| `suspend movie(sourceId, itemId): IptvResult<IptvMovieDetail>` | `get_vod_info` (30 min cache, shared in flight) merged with the row. |
| `suspend series(sourceId, itemId): IptvResult<IptvSeriesDetail>` | Seasons with episode/watched counts. |
| `suspend episodes(sourceId, seriesItemId, season: Int? = null): IptvResult<List<IptvEpisode>>` | `s<id>` or `s<id>.<n>`; sorted by season, episode. |
| `suspend saveProgress(sourceId, itemId, positionMs, durationMs, meta: Map<String,String> = emptyMap())` | < 10 s ignored; ≥ 90 % = watched (position 0). `meta` (title, thumb…) feeds Continue Watching. |
| `suspend setWatched(sourceId, itemId, watched, durationMs = 0, meta = emptyMap())`, `suspend progress(sourceId, itemId)` | |
| `suspend continueWatching(limit = 20): List<IptvProgress>`, `suspend removeFromContinueWatching(sourceId, itemId)` | |

Item ids (`IptvItemId.parse/toString`): `m<id>` movie, `s<id>` series, `s<id>.<n>` season, `e<series>.<episode>`,
`c<channel>`, `r<recording>`. M3U movie rows have ids `m<hash>`, so their item id is `mm<hash>`.

### Reminders, recordings, rules (data only; the recorder and notifications are separate tasks)

| Function | Meaning |
|---|---|
| `suspend reminders(): List<IptvReminder>` | Upcoming (and up to 1 h old) reminders, soonest first. |
| `suspend toggleReminder(sourceId, channelId, programme, channelName = null): Boolean` / `suspend removeReminder(sourceId, channelId, startSec)` | |
| `suspend recordings(): List<IptvRecording>`, `suspend recording(id)` | Newest first; without recordings of locked channels while locked. |
| `suspend remindersOutsideScope(): List<IptvReminder>` | Every other profile's reminders on the device (the scheduler cancels their alarms). |
| `suspend scheduleRecording(sourceId, channelId, programme, channelName = null, ruleId = null): IptvRecording` | Books (`SCHEDULED`); the same channel + start is booked once. |
| `suspend putRecording(recording)` | The recorder reports `state`, `path`, `bytes`, `error` (`interrupted`, `missed`, …). |
| `suspend cancelRecording(id)` (→ `CANCELLED`), `suspend deleteRecording(id)` (row + file) | |
| `recordingFile(recordingId): File` | `<filesDir>/iptv_recordings/<id>.ts`; `recordingsDir`. |
| `suspend rules()`, `newRule(sourceId, title, channelId, channelName, anyChannel, newOnly, keepLast): IptvRecordingRule`, `suspend saveRule(rule)`, `suspend deleteRule(id)` | Delete cancels the rule's scheduled airings. |
| `suspend programmesTitled(sourceId, title): List<IptvProgramme>` | Future airings by exact title (raw, unshifted), for rule expansion. |

## Models (IptvModels.kt)

- `IptvScope(serverId, accountId, profileId)`, `.key` (sha256 hex, 32 chars).
- `IptvSourceType { M3U_URL, M3U_FILE, XTREAM }`, `IptvChannelNumbering { PLAYLIST, AUTOMATIC }`.
- `IptvSourceConfig(type, name, m3uUrl, m3uFilePath, m3uFileName, xtreamServer, xtreamUsername, xtreamPassword,
  xtreamOutput "ts"|"m3u8", xtreamTimeshiftPhp, epgUrls, useSourceEpg = true, userAgent, referrer,
  playlistRefreshHours = 24, epgRefreshHours = 12, epgShiftMinutes, epgPastDays = 2, epgFutureDays = 3,
  numbering, includeVod = true, m3uMoviesAsVod = false, lockedGroups)`; `isXtream`, `hasVod`, `displaySubtitle`
  (no login), `streamHeaders()`, `requestHeaders()`.
- `IptvSource(id, scopeKey, sortIndex, enabled, createdAtMs, config)`, `name`.
- `IptvChannel(sourceId, id, name, sortIndex, originalName, number (user's), playlistNumber, group, logo, url ("" for
  Xtream), tvgId, tvgName, tvgShiftHours, catchupMode, catchupDays, catchupSource, radio, headers, xtreamId,
  epgChannelId, manualEpgId, hidden, shiftMinutes)`; `ref`, `guideKey`, `hasCatchup`.
- `IptvShownChannel(channel, number)`, `IptvChannelRef(sourceId, channelId)`.
- `IptvGroup(sourceId, kind, id, name, sortIndex, hidden, locked, count)`, `IptvGroupKind { LIVE, MOVIE, SERIES }`.
- `IptvProgramme(epgChannelId, startSec, stopSec, title, subTitle, description, category, icon, episode, season,
  episodeNumber, rating, year, isNew)`, `IptvNowNext(now, next)`, `IptvProgrammeHit(channel, programme)`.
- `IptvVodRow`, `IptvVodPage`, `IptvProgress(sourceId, itemId, positionMs, durationMs, watched, updatedAtMs, meta)`,
  `IptvMovieDetail`, `IptvSeriesDetail`, `IptvSeason`, `IptvEpisode`.
- `IptvStreamRequest`, `IptvCatchupWindow(startEpochMs, endEpochMs, days)`.
- `IptvReminder(sourceId, channelId, startSec, stopSec, title, channelName)`,
  `IptvRecording(id, sourceId, channelId, channelName, title, startSec, stopSec, state, path, bytes, error, ruleId, episode)`,
  `IptvRecordingState { SCHEDULED, RECORDING, COMPLETED, FAILED, CANCELLED }`,
  `IptvRecordingRule(id, sourceId, title, channelId, channelName, anyChannel, newOnly, keepLast, createdAtSec)`.
- `IptvRefreshStatus(running, phase: IptvSyncPhase, count, message, playlist, guide, vod: IptvSyncRecord, guideState: IptvGuideState?)`,
  `IptvSyncRecord(lastSuccessMs, lastAttemptMs, error, count)`, `IptvGuideState(own: ok|empty|failed|none, error, programmes)`.
  `message`/`error` strings map to `IptvError.fromMessage` (`interrupted` = the app died during the last refresh).
- `IptvError`: `LoginRefused`, `Timeout`, `NotJson`, `NoChannels`, `FileNotFound`, `Http(status)`, `Network(detail)`,
  `Invalid(reason)`, `Unknown(detail)`. `IptvResult.Ok(value)` / `IptvResult.Failed(error)`.

## Navigation (IptvRoutes)

Patterns (register): `LIVE_TV`, `LIVE_PLAYER`, `VOD_PLAYER`, `RECORDING_PLAYER`, `MULTIVIEW`, `SETTINGS`, `ADD_SOURCE`,
`SOURCE_SETTINGS`, `GROUP_EDITOR`, `CHANNEL_EDITOR`, `MOVIE_DETAIL`, `SERIES_DETAIL`. Arguments `ARG_SOURCE_ID`,
`ARG_CHANNEL_ID`, `ARG_ITEM_ID`, `ARG_RECORDING_ID`, `ARG_START_AT` / `ARG_RESUME_MS` (Long query args, `NONE = -1`).
Builders: `livePlayer(sourceId, channelId, startAtEpochMs = null)`, `vodPlayer(sourceId, itemId, resumeMs = null)`,
`recordingPlayer(id)`, `multiview(sourceId = null, channelId = null)`, `sourceSettings(id)`, `addSource()`,
`groupEditor(id)`, `channelEditor(id)`, `movieDetail(sourceId, itemId)`, `seriesDetail(sourceId, itemId)`.

## Lower layers (recorder, player session, tests)

- `live.IptvCatchup.build(mode, channelUrl, source, startSec, durationSec, nowSec, catchupId)`,
  `.xtreamTimeshiftUrl(...)`, `.fill(...)`; `live.IptvCatchupMode`; `live.numberChannels(channels, numberingOf)`.
- `sync.IptvHttp(base = defaultClient(), firstByteTimeoutMs = 120_000, stallTimeoutMs = 60_000)`: `client` (plain
  OkHttp, no Silo interceptors), `downloadClient`, `open(address, config): InputStream` (http(s)/file; throws
  `IptvSyncException`), `xtream(config): XtreamApi`. Reuse `client` for the player's `OkHttpDataSource.Factory`.
- `sync.IptvSyncWorker(store, http, onProgress, nowMs)`: `importPlaylist(source, withVod = true)`, `importEpg(source)`,
  `importVod(source)`, `rematch(source)`, `guideUrls(source)`; `runIptvRefreshSteps(worker, source, playlist, guide, vod)`.
  An Xtream live list answered with `[]`, `null` or an empty body fails like an empty M3U ("the playlist has no
  channels") and keeps the stored channels; an empty movie or series list keeps the stored rows of that kind (when there
  were some) and records a VOD sync error; on a first read an empty list is stored as empty.
- `sync.IptvRefreshScheduler(store, http, scope, nowMs, startDelayMs = 60_000, startDeadlineMs = 180_000, checkIntervalMs = 900_000)`:
  `start()`, `homeLoaded()`, `watch(sources)`, `check(source)`, `checkAll()`, `refresh(source, kind)`,
  `refreshAsync(source, kind)`, `status(id)`, `isRunning(id)`, `events: SharedFlow<IptvRefreshEvent>`.
- `sync.IptvGuideFallback`, `xtream.XtreamApi` (`account()`, `forEachRow(...)`, `liveUrl/movieUrl/seriesUrl/timeshiftUrl`,
  `parseListings`), `parse.M3uStreamParser`, `parse.XmltvStreamParser`, `parse.JsonArraySplitter`,
  `parse.IptvEpgMatcher` / `normaliseChannelName`.
- `store.IptvStore` (BLOCKING, call on IO), `store.IptvDatabase(context, name = "iptv.db" | null for memory)`,
  `store.IptvSecretBox` / `KeystoreIptvSecretBox` (alias `silo_iptv_config_v1`).
- `IptvLog.d/i/w(message)` (prefix `[iptv]`, redacted), `IptvRedactor.register/redact/describe`.
- Tests: `androidUnitTest/.../iptv/FakeIptvProvider.kt` (MockWebServer provider; `memoryIptvStore()`,
  `TestSecretBox`, `m3uSource(base)`, `xtreamSource(base)`).

## Player (live, VOD/recordings, multiview)

Package `org.siloserver.silo.common.iptv.player` (android-shared) plus one screen package per app. The Live TV tab
screens only **navigate**; they never build players.

### Opening a player (what the Live TV tab calls)

| To open | Navigate to |
|---|---|
| A channel live (zapping across `shownChannels()`) | `navController.navigate(IptvRoutes.livePlayer(sourceId, channelId))` |
| A past programme of a catch-up channel (guide grid, details sheet "Watch") | `IptvRoutes.livePlayer(sourceId, channelId, startAtEpochMs = programme.startSec * 1000)`; outside the archive the player says so and plays live |
| A movie or episode (`m…` / `e…`) | `IptvRoutes.vodPlayer(sourceId, itemId)` (no `resumeMs`: resumes from `IptvProgress`; `resumeMs = 0`: from the beginning) |
| A finished recording | `IptvRoutes.recordingPlayer(recording.id)` |
| The multiview, empty or with a first channel | `IptvRoutes.multiview()` / `IptvRoutes.multiview(sourceId, channelId)` |

Registered by one call in each app's outer NavHost: TV `NavGraphBuilder.tvIptvPlayerGraph(navController)`
(`org.siloserver.silo.tv.ui.screens.livetv.player`, in `TvAppNavigation.kt`), phone
`NavGraphBuilder.phoneIptvPlayerGraph(navController)` (`org.siloserver.silo.android.ui.screens.livetv.player`, in
`AppNavigation.kt`). They register `LIVE_PLAYER`, `VOD_PLAYER`, `RECORDING_PLAYER`, `MULTIVIEW`; the UI task's
`tvIptvGraph` / `phoneIptvGraph` must **not** register these four again. The player's "Multiview" button replaces the
player with the multiview (`popUpTo(LIVE_PLAYER) { inclusive = true }`).

Composables (each takes `onExit`; the graph passes `popBackStack`): TV `TvIptvLivePlayerScreen(sourceId, channelId,
startAtEpochMs, onExit, onOpenMultiview)`, `TvIptvVodPlayerScreen(target: IptvVodTarget, onExit)`,
`TvMultiviewScreen(sourceId?, channelId?, onExit)`; phone `IptvLivePlayerScreen(...)`, `IptvVodPlayerScreen(...)`,
`MultiviewScreen(...)` with the same parameters. `IptvVodTarget.Item(sourceId, itemId, resumeMs?)` /
`IptvVodTarget.Recording(recordingId)`.

### Shared pieces

| Symbol | Meaning |
|---|---|
| `IptvLivePlayerViewModel` (Koin `viewModel`) | `start(sourceId, channelId, startAt)`, `state: StateFlow<IptvLiveUiState>` (status LOADING/CONNECTING/PLAYING/RECONNECTING/FAILED/NO_CHANNEL/LOCKED, channels, current, banner, pending digits, `canTimeShift`, `isLive`), `messages` (`IptvPlayerMessage` → `IptvPlayerStrings.message`), `nowNext` (`IptvNowNextCache`), `zap(±1)`, `digit(d)`, `commitDigits()`, `recall()`, `tuneIndex(i)`, `seekBy(ms)`, `seekToFraction(f)`, `goLive()`, `watchFromStart()`, `recordNow()` (books the programme on now), `remindNext()` (toggles a reminder for the next one), `toggleFavorite()`, `handOffToMultiview(): route`, `retry()`, `timeline(): IptvLiveTimeline?`, `onBackground()` / `onForeground()` (see below). |
| `IptvVodPlayerViewModel` | `start(IptvVodTarget)`; saves progress every 10 s, at the end and on exit with `IptvProgressMeta.TITLE / SUBTITLE / THUMB` (`title` = movie or series title, `subtitle` = "S1 E2 · Episode", `thumb` = poster/still: **Continue Watching should read these keys**); `nextEpisode`, `playNext()`. |
| `multiview.IptvMultiviewViewModel` | `start(sourceId?, channelId?)`, `state: StateFlow<MultiviewState>` (layout, tiles, focused, `audioIndex`), `pick(i, channel)`, `remove(i)`, `retry(i)`, `step(±1)`, `toggleLayout()`, `focus(i)`. |
| `IptvPlayerController(context, IptvHttp.client)` | One ExoPlayer: plain IPTV OkHttp + `setDefaultRequestProperties(headers)` (UA "Silo" only when none), HLS/progressive TS (no DASH module in the app), live TS flags, decoder fallback, FFmpeg audio when it loads, hardware HEVC preferred, audio focus, network wake lock. `open(url, headers, isLive, startPositionMs)`, `tracks(C.TRACK_TYPE_AUDIO/TEXT)`, `selectTrack`, `disableSubtitles`, `state` (phase, error code name only). |
| `IptvLiveSession.open(backend, channel, probe, atEpochMs?)` | Port of Plezilo's session: `window()`, `streamAt(epochMs)` / `streamUrlAt(offsetMs)` (within 45 s of now = live), `timeline(position)`, `watchFromStartEpochMs(programme)`, `recover()` (1, 2, 4, 8, 15 s, probing). `IptvRepository.asLiveBackend()`, `OkHttpStreamProbe`. |
| `LiveChannelZapper<T>` | Pure: queued `step`, `digit` (1.8 s timeout, max 5), `commit` (exact number, then prefix; lone 0 = last), `recall`, `syncCurrent`. |
| `multiview.MultiviewController` / `ExoMultiviewBackend` | Pure box logic (focus = sound, 2 keeps boxes 1–2, reconnect 2/4/8/15 s, gives up after 8) / up to four ExoPlayers (1080p cap for two, 720p for four; one audio focus). |
| `ui.IptvBackgroundEffect(onBackground, onForeground)` | Every player screen (both apps) passes its view model's `onBackground` / `onForeground`: `ON_STOP` stops live (stream and reconnects; a catch-up position is kept) and multiview (`MultiviewController.pause()` releases every box), pauses VOD and saves its position; the next `ON_START` tunes live again (same channel, same catch-up point), restarts the boxes (`resume()`), and plays VOD on if it was playing. Nothing streams in the background. |
| `ui.IptvVideoSurface(player)`, `ui.IptvKeepScreenOn(on)`, `ui.IptvGuideText` (clock, span, progress, duration, episode label), `ui.IptvPlayerStrings` | Shared Compose and formatting for both apps (and the guide). |

Keys on TV go through `TvPlayerRemoteKeyBridge` (installed while a player screen is shown), so a Live TV screen
needs no key code of its own for the player. Strings: `fork_iptv_player_*`.

## Recording and reminders

Packages `record` and `remind` (android-shared), wired by `di.iptvRecordingModule` (included by `iptvModule`) and
started from `startIptv` (`startIptvRecording`). Get the classes with `koinInject()`. Times as above: programme and
recording `startSec`/`stopSec` in epoch **seconds**.

### Booking and editing (UI calls)

| Call | Meaning |
|---|---|
| `IptvRepository.scheduleRecording(sourceId, channelId, programme, channelName)` | "Record" one airing. The recorder picks it up (it follows `dataRevision`); a programme already on air starts at once. |
| `record.IptvSeriesRules.create(repository.newRule(sourceId, programme.title, channelId, channelName, anyChannel, newOnly, keepLast)): Int` | "Record series": saves the rule and books every matching future airing (returns how many). |
| `IptvSeriesRules.update(rule.copy(...)): Int` | Edit (any channel / new only / keep last): drops the rule's scheduled airings, books afresh, applies keep-last. |
| `IptvSeriesRules.delete(ruleId)` | Deletes the rule; its scheduled airings become cancelled, finished recordings stay. |
| `IptvRepository.rules()` | The profile's rules (to list and edit). Do **not** call `saveRule`/`deleteRule` directly for edits: use `IptvSeriesRules`. |
| `record.IptvRecorder.stop(id)` | Stop a running recording (what it recorded is kept: `COMPLETED`), or cancel a scheduled one (`CANCELLED`, never re-booked by a rule). |
| `IptvRecorder.delete(id)` | Delete a recording and its file (stops it first when running). Use instead of `IptvRepository.deleteRecording`. |
| `IptvRepository.recordings()` / `recordingStream(id)` | List (newest first) and play (`file://`, route `IptvRoutes.recordingPlayer(id)`). |

Series rules match the stored guide by exact (case-insensitive) title on the rule's channel, or with `anyChannel` on
any channel of the source with the same guide key (not hidden, not in a hidden or locked group). `newOnly` needs XMLTV
`<new/>` (Xtream's short guide has none). An episode is booked once per rule (`ep:<label>` else `sub:<sub-title>` else
`at:<start>`); a channel + start already booked is never booked again. Rules expand on create/edit, after every source
refresh and at start-up. `keepLast` (0 = all) deletes the oldest completed recordings of the rule after each success.

### Recorder state (badges)

`IptvRecorder.state: StateFlow<IptvRecorderState>` — `active: List<IptvActiveRecording(id, sourceId, channelId, title,
startSec, stopSec, bytes)>` (bytes refresh about every 2 s) and `next: IptvRecording?`; helpers `isRecording(id)`,
`isRecordingChannel(sourceId, channelId)` (red dot on a channel row / guide cell / player banner), `isArmed(nowMs)`. The
state covers **every profile on the device**: filter by `repository.sources` ids before showing. Row state and progress
in the list come from `repository.recordings()` (reload on `dataRevision`; bytes are stored every 30 s without a bump,
so show `state.active[...].bytes` for a running one).

Strings: `IptvRecorder.stateText(state)` and `IptvRecorder.errorText(recording.error)` give `fork_iptv_rec_*` ids
(`interrupted`, `missed`, `channel unavailable`, `stream failed`, `nothing recorded`). `fork_iptv_rec_closedHint`
explains that a recording due while Silo is closed is missed (show it once after booking).

Behaviour: TS copied byte for byte with reconnects (back-off 1–30 s, gives up after 6 failures in a row); HLS follows the
highest-BANDWIDTH variant and appends each new segment once (encrypted segments are copied as fetched). Files are
`<filesDir>/iptv_recordings/<id>.ts`. A partial wake lock is held while recording. Recordings run while the process
lives; `restore()` at start-up marks cut-off ones `failed/interrupted` and missed ones `failed/missed`. Removing a
source stops its running recordings first (`IptvRepository.beforeRemoveSource` hook).

### Background service

`record.IptvRecordingService` (`dataSync` foreground service, declared in both app manifests) shows "Silo is recording …"
/ "Silo has a recording due · 21:00". `IptvRecordingForeground` (installed by `startIptv`, `ActivityLifecycleCallbacks`)
starts it when the **last resumed activity pauses** with a recording running or due within the arm window (an activity
that is pausing is still visible, so Android 12+ allows the start; from `onStop` on it may be refused), stops it when an
activity resumes and nothing records, and when nothing is armed. On Android 15+ the system limits `dataSync` to about
6 h a day; `onTimeout` stops the service then, and no new start is tried until an activity resumed (the system would
refuse it). Nothing for the UI to do.

**Arm window and wake-up alarm** (`IptvRecorderState.ARM_WINDOW_MS`, `record.IptvRecordingAlarm`,
`IptvRecordingAlarmReceiver`, declared in both manifests). The service runs only while a recording runs or one starts
within **20 min**. For a later recording `IptvRecordingForeground` keeps one alarm 10 min before its start
(`wakeAlarmAtMs`); the receiver starts the service at once and lets the recorder sync. Trade-off: Android 12+ lets a
broadcast start a foreground service from the background only after an **exact** alarm, which needs the special
"Alarms & reminders" access. Both apps declare `SCHEDULE_EXACT_ALARM` (no runtime prompt; granted by default on Android
12–13, off by default on Android 14+ for new installs; `USE_EXACT_ALARM` is not used, Play reserves it for alarm and
calendar apps). Before Android 12 a `setAndAllowWhileIdle` alarm is enough. When `canScheduleExactAlarms()` is false the
old behaviour stays: no alarm, and the service is started on leaving the app with a recording due within 12 h (4 h on
Android 15+, so the daily limit isn't spent before the recording). The app never asks for the access; a user who
records while away can turn on Settings → Apps → Silo → Alarms & reminders.

### Reminders

`remind.IptvReminderScheduler` (started by `startIptv`). Set and clear reminders with `IptvRepository.toggleReminder` /
`removeReminder` as before; the scheduler follows `dataRevision`. A reminder fires 60 s before the start.

- **Phone**, notifications allowed: an inexact `AlarmManager.setWindow` alarm (no exact-alarm permission) shows a
  notification ("Starting now on …"), also while the app is closed; alarms are re-armed at every app start (no boot
  receiver). Only the active profile's reminders are armed: on a profile switch (or the first sync of a process) the
  alarms of every other profile's stored reminders are cancelled (`remindersOutsideScope`), and the receiver shows a
  reminder only when its source belongs to the active profile (re-read like `IptvScopeProvider` when the alarm started
  the process; unknown → not shown, the reminder stays for its profile's in-app tick). Tapping it opens the app with
  `IptvReminderIntents.EXTRA_IPTV_SOURCE` / `EXTRA_IPTV_CHANNEL` / `EXTRA_IPTV_START`; `MainActivity` hands them to
  `IptvReminderIntents.handle(intent)` (wired), which emits **`IptvReminderEvents.openRequests: SharedFlow<IptvChannelRef>`**
  (replayed). The phone UI must collect it (e.g. in `AppNavigation`), navigate to `IptvRoutes.livePlayer(ref.sourceId,
  ref.channelId)` when the ref's source belongs to `repository.sources` (else ignore), and call
  `IptvReminderEvents.consumeOpenRequest()`.
- **TV**, and a phone with notifications off: while the app runs, a 20 s tick emits **`IptvReminderEvents.due:
  SharedFlow<IptvReminder>`** (not replayed). The UI shows a dialog (`IptvReminder.title`, `channelName`,
  `fork_iptv_remind_starting` / `fork_iptv_remind_startingOn`) with **Watch now** (`fork_iptv_remind_watchNow` →
  `livePlayer(sourceId, channelId)`) and **Dismiss** (`fork_iptv_remind_dismiss`). Collect it at the app root (TV:
  `TvAppNavigation`; phone: `AppNavigation`).

A fired reminder is removed from the store (screens reload on `dataRevision`); one whose programme already ended is only
removed.

## TV UI

Package `org.siloserver.silo.tv.ui.screens.livetv` (androidTvApp). Strings `fork_iptv_tv_*` (one block in
`strings_fork.xml`). Logos and posters load through the app's Coil loader: `SiloOkHttp.imageClient` carries no Silo
credentials and its `localRoute()` TLS pins only the Silo server's local address, every other host gets the platform's
trust (checked in `LocalRouteTls`), so no `IptvImages` loader was needed.

| Screen / piece | File | Notes |
|---|---|---|
| Live TV tab | `TvLiveTvScreen.kt`, `TvLiveTvViewModel.kt` | Sub-tabs Guide, Channels, Favorites, Recordings, Movies, Series (VOD tabs only with `vodCounts` > 0); group bar (All, Favorites, Recents, groups, Show/Hide locked); Multiview chip. Shell contract as `TvCalendarScreen` (`focusRequest`, `onInitialContentFocus`, `onMoveUpToMenu`, `onContentUpFallbackChanged`). |
| Guide grid | `TvGuideGrid.kt`, pure maths `TvGuideModel.kt` (`TvGuideLayout`, `TvLiveGroups`, tested in `TvGuideModelTest`) | One focusable owns the grid and moves a cursor (row + anchor time); only visible rows ± 4 load `schedule` (wider window, cached ≤ 300 rows) and are reported with `guideRowsShown`; reloads on `dataRevision`/`guideRevision`. Keys: arrows, Channel/Page ± (page), FF/REW (± 2 h), OK details, hold OK / Menu favourite. Up is routed by the screen's up fallback. |
| Programme details, series rule, generic modal | `TvIptvDialogs.kt` | Watch / Watch from start / Watch (catch-up) / Record / Cancel recording / Record series (`IptvSeriesRules.create`) / Remind. |
| Channels / Favorites lists | `TvLiveChannelList.kt` | Now/next for visible rows; recording dot from `IptvRecorder.state`; Favorites: hold OK → move up/down/remove. |
| Recordings | `TvLiveRecordings.kt` | Running, scheduled, recorded, failed (reason), series rules (edit via `IptvSeriesRules.update`, delete). |
| Movies / Series | `TvLiveVod.kt`, pages `TvIptvVodDetail.kt` | Sort, search, source and category chips, Continue Watching (reads `IptvProgressMeta`), paged poster grid. |
| Settings → Live TV | `TvIptvSettingsPane.kt` (category `TvSettingsCategory.LiveTv`) | Sources (status, settings, refresh, on/off, move), Add source, IPTV PIN, Show locked groups. |
| Add source, source settings, editors | `TvIptvSourceScreens.kt`, `TvIptvEditors.kt`, scaffold `TvIptvPage.kt` | Text entry via `TvTextInputDialog` (platform IME), choices via `TvSettingsPickerSheet`. TV offers M3U address and Xtream (no file picker). |
| Home strip, search rows | `TvIptvHomeAndSearch.kt` | `TvIptvHomeFrame` puts "Favorite channels" above the Skyline feed and wraps the feed's Up fallback (feed top row → strip → bar); `rememberTvIptvSearch` + `TvIptvSearchRows` under the people row. |
| Outer routes + app hooks | `TvIptvGraph.kt` | `tvIptvGraph(navController)` registers `ADD_SOURCE`, `SOURCE_SETTINGS`, `GROUP_EDITOR`, `CHANNEL_EDITOR`, `MOVIE_DETAIL`, `SERIES_DETAIL`. `TvIptvAppHost(navController)` navigates `TvIptvNav.open(route)` requests from the shell and shows `IptvReminderEvents.due` as a dialog. |

Hooks in upstream files: `TvRootDestination.LiveTv`; `visibleTvRoots(..., showLiveTv)`; `TvTopMenuBar` (focus case,
requester, tab); `TvMainRoute.LiveTv` (`main/livetv`); `TvMainShell` (`hasLiveTv` → roots, `shellComposable`, route↔root,
Calendar-style focus hand-off); `TvAppNavigation` (`TvIptvAppHost`, `tvIptvGraph`); `TvSettingsScreen` (enum entry +
pane branch); `TvHomeScreen` (`TvIptvHomeLoaded`, `TvIptvHomeFrame` around the feed); `TvSearchScreen`
(`rememberTvIptvSearch`, focus precedence, rows in the people slot).

## Phone UI

Package `org.siloserver.silo.android.ui.screens.livetv` (androidApp). Strings `fork_iptv_phone_*` (one block at the end
of `strings_fork.xml`); the phone also reuses `fork_iptv_player_*`, `fork_iptv_rec_*` and `fork_iptv_remind_*`.

| Piece | File | What |
|---|---|---|
| `phoneIptvGraph(navController)` | `IptvPhoneGraph.kt` | Registers `LIVE_TV` (the tab: `MainScreen(navController, Tab.LiveTv)`), `SETTINGS`, `ADD_SOURCE`, `SOURCE_SETTINGS`, `GROUP_EDITOR`, `CHANNEL_EDITOR`, `MOVIE_DETAIL`, `SERIES_DETAIL`. Players stay in `phoneIptvPlayerGraph`. |
| `LiveTvTabScreen(navController, headerActions)` + `LiveTvViewModel` | `LiveTvTabScreen.kt`, `LiveTvViewModel.kt` | Header (title, Multiview, shared search/profile actions), sub-tab pills Guide · Channels · Favorites · Recordings · Movies · Series (the last two only when a source has them), group bar (All, Favorites, Recents, groups; "Show locked groups" with the PIN / "Lock groups"), empty states (reading, every source failed, no channels). VM created with `viewModel { }` (no Koin module change); reloads on `dataRevision`, `sources`, `parentalUnlocked`; now/next and guide rows only for rows on screen. |
| Guide | `LiveTvGuide.kt`, `LiveTvModels.kt` | One `ScrollState` shared by the time header and every row (horizontal), `LazyColumn` rows (vertical) with the channel cell inside each row; one local day per page (day menu, Now, ±2 h), 4 dp per minute, only cells near the viewport composed, now line drawn over the rows. Calls `guideRowsShown` + `schedule` for visible rows (debounced), re-reads on `guideRevision`. Tap a programme → details sheet; tap a channel → live; long-press → favourite. Pure maths in `GuideLayout` / `GroupBarModel` (tested in `androidUnitTest/.../livetv/LiveTvModelsTest.kt`). |
| Programme sheet | `LiveTvProgrammeSheet.kt` | Watch (live / catch-up from start), Watch from start, Record / Cancel recording, Record series (`SeriesRuleDialog`: new only, any channel, keep 0/1/3/5/10 → `IptvSeriesRules.create`), Remind toggle. The closed-app hint (`fork_iptv_rec_closedHint`) shows once per app run after a booking. |
| Channels / Favorites / Recordings | `LiveTvChannels.kt`, `LiveTvRecordings.kt` | Rows with logo, number, now/next + progress, red dot from `IptvRecorder.state`, star. Favorites reorder with up/down. Recordings: scheduled/running (stop/cancel via `IptvRecorder.stop`), recorded (play, delete via `IptvRecorder.delete`), failed (reason), series rules (edit via `IptvSeriesRules.update`, delete). |
| Movies / Series | `LiveTvVod.kt`, `IptvVodDetailScreens.kt` | Source pills, search, sort, category pills, Continue Watching (reads `IptvProgressMeta` keys), paged poster grid (`vodPage`, 60 per page). Movie detail: play/resume/from start, mark watched. Series detail: season pills, episodes with progress and watched toggle. |
| Settings | `IptvSettingsScreen.kt`, `IptvSourceScreens.kt`, `IptvEditorScreens.kt` | Live TV page (sources with status and enable switch, reorder, add; IPTV PIN set/change/remove; show locked groups), Add source (M3U address / M3U file via `OpenDocument` + `importPlaylistFile` / Xtream with Test login; guide address list; advanced UA/referrer; progress after adding), source settings (every config field, status lines, account, refresh now / guide, editors, remove), group editor (hide, lock, up/down; movie/series tabs), channel editor (search, hide, rename, number, guide channel picker, shift). |
| Logos | `IptvPhoneCommon.kt` | `iptvLogoModel(url)` / `IptvLogo(url, fallback, …)`: Coil `AsyncImage` with the app's default loader, initials as fallback. Switch this one function to `IptvImages` after the merge if the TV task created it. |
| Hooks | `IptvPhoneHooks.kt` | `IptvPhoneHost(navController)` (reminder `openRequests` → live player when the source is the profile's, then `consumeOpenRequest`; `due` → dialog; `IptvPhoneNav` routes from Home/Search), `rememberShowLiveTvTab(onLiveTvTab)` (hasLiveTv, held for 4 s while on the tab at start), `rememberIptvHomeFavourites(homeLoading)` (also calls `homeLoaded()`), `LazyListScope.iptvFavouritesItem(...)` (`item(key = "iptvFavourites")`), `IptvSearchSection(query)` ("Channels" and "On TV" above the results; tap plays). |

Upstream edits (all marked `// fork: IPTV`): `BottomNavBar.kt` (`Tab.LiveTv` + 2 icon imports), `MobileMediaTabs.kt`
(`showLiveTv` parameter), `MainScreen.kt` (`rememberShowLiveTvTab`, `visibleMobileTabs(showLiveTv)`, `Tab.LiveTv` branch),
`AppNavigation.kt` (`phoneIptvGraph`, `IptvPhoneHost`, Settings `onOpenLiveTv`, 1 import), `SettingsScreen.kt`
(`onOpenLiveTv`, `matchesLiveTv`, the section item), `HomeScreen.kt` (2 lines + 1 import), `SearchScreen.kt` (1 line).
