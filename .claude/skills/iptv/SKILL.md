---
name: iptv
description: How the fork's device-side IPTV (Live TV) works in the Silo phone and TV apps — M3U/Xtream sources and XMLTV guides read and stored on the device per Silo profile, the Live TV tab, guide, live/VOD/recording players, multiview, recording and series rules, reminders, parental lock — and how to change, test and debug it. Use for any change under org.siloserver.silo.common.iptv, the tv/android ui/screens/livetv packages, docs/iptv/, or when a user reports an IPTV playlist, guide, catch-up, playback, recording or reminder problem.
---

# IPTV (Live TV) in the Silo fork

Since upstream #1598 (2026-12-31) Silo's server can have Live TV of its own, with its own tab, guide and player
(`shared/.../silo/livetv`, `common.livetv`, `LiveTv*`/`TvLiveTv*` screens, `silo://live`). It is separate from this:
it shows only when the server offers it (`LiveTvStore.available`), and this feature's tab is then named "IPTV"
(`fork_iptv_tab`) instead of "Live TV". On the phone `Tab.LiveTv` is the server's and `Tab.Iptv` is ours; on TV
`TvTopMenuFocus.Iptv` and `TvRootDestination.LiveTv` are ours. Both sides have files in the `ui/screens/livetv` packages; name new fork
files and top-level names `Iptv…`/`TvIptv…`.

This fork adds IPTV the way Plezilo (edrock200/plezo) does: the app reads the
user's playlist and guide itself, stores them in its own database and plays the provider's streams directly.
Nothing goes to the Silo server.

Start with `docs/iptv/DESIGN.md` (owner decisions, rules), then `docs/iptv/CORE-API.md` (every public entry
point: core, player, recording/reminders, TV UI, phone UI). `docs/iptv/INTEGRATION.md` maps the app's hooks.
Plezilo's `iptv-backend` skill (in edrock200/plezo) holds the format quirks and the provider lessons this port
follows.

## Rules (non-negotiable)

- No sources ship with the app: no sample playlists, provider names, links or hints where to get streams.
  Tests use `*.example`, `iptv.test`, `127.0.0.1` only.
- Never log a stream, playlist, guide or Xtream API address, username, password or PIN. Use `IptvLog`
  (`[iptv]`) and `IptvRedactor.describe(e)`. The store never keeps an Xtream stream URL.
- Source settings are encrypted at rest (`IptvSecretBox`, Keystore AES-GCM, alias `silo_iptv_config_v1`).
- Stream addresses, headers and archive templates in `channels`/`vod`, and the playlist's guide addresses, are sealed
  per row (`IptvRowSeal`). Lists (`channels`, `vodPage`, search) return them empty; read `store.channel`/`vodRow` to
  play. Store any new value that can hold an address with `putSecretMeta` or `seal`, never in the clear.
- Unlocking a group needs the PIN: `setGroupLocked` returns false and the editor calls `unlockGroupWithPin`.
- A stored PIN is replaced or removed only with itself: `setParentalPin(new, current)`. Check one with `isParentalPin`.
- Anything that changes which channels show calls `dropShown()` in the repository; `bump()` alone keeps the cached list.
- New player routes go into `IptvRoutes.PLAYERS`, so a remote start can't play a Silo video over them.
- Never send Silo credentials to an IPTV host: the player and refresh use `IptvHttp.client` (plain OkHttp, UA
  "Silo" unless the source sets one). Logos load through the app's Coil loader, which carries no Silo login and
  trusts normally for non-Silo hosts (checked 2026-12).
- Per profile: every row hangs off a source whose `scope` = hash of server + account + profile. The recorder
  runs every profile's bookings; reminders only the active profile's.
- Strings: English, `strings_fork.xml`, prefixes `fork_iptv_*` (`_player_`, `_rec_`, `_remind_`, `_tv_`,
  `_phone_`). Upstream files get one-line hooks marked `Fork`/`fork: IPTV`; everything else is in IPTV packages.
- No new dependencies (verification-metadata needs the owner's approval). DASH is therefore not supported.

## Where things are

| Piece | Location |
|---|---|
| Core (models, parsers, Xtream, catch-up, store `iptv.db`, refresh, repository, routes, Koin) | `android-shared/.../common/iptv/` (`parse`, `xtream`, `live`, `store`, `sync`, `di`) |
| Player, live session, zapper, multiview | `common/iptv/player/`, `player/multiview/`, shared Compose `common/iptv/ui/` |
| Recorder, series rules, foreground service, reminders | `common/iptv/record/`, `common/iptv/remind/`; manifests of both apps |
| TV screens | `androidTvApp/.../tv/ui/screens/livetv/` (+ `player/`); hooks in TvRootDestination, TvMediaDestinations, TvTopMenuBar, TvRoute, TvMainShell, TvAppNavigation, TvSettingsScreen, TvHomeScreen, TvSearchScreen |
| Phone screens | `androidApp/.../android/ui/screens/livetv/` (+ `player/`); hooks in BottomNavBar, MobileMediaTabs, MainScreen, AppNavigation, SettingsScreen, HomeScreen, SearchScreen, MainActivity (reminder intents) |
| Startup | `startIptv(koin, context)` in both Applications; `IptvRefreshWorker` in `AppWorkerFactory` / `TvWorkerFactory` |

## Behaviour worth knowing

- **Tab visibility**: `IptvRepository.hasLiveTv` (an enabled source has channels or is being read). TV:
  `TvRootDestination.LiveTv`; phone: `Tab.LiveTv` (with a short hold so the bar doesn't jump after a restore).
- **Refresh**: channels → guide → VOD, staged and swapped in one transaction each (an Xtream list answered `[]`/`null`/
  empty never replaces stored channels; an empty movie/series list keeps stored rows and records a VOD error); automatic refreshes start
  60 s after launch and after Home loaded (max 3 min); a refresh the app died in is not retried automatically
  for that run (crash-loop guard). Asked refreshes run at once. WorkManager refreshes every 6 h, scheduled only while the device has a source.
- **Failures**: `IPTV_SCOPE` has a logging exception handler and the repository catches store/Keystore failures: a
  broken `iptv.db` means no Live TV, a source or PIN that can't be stored is an error on screen, never a crash.
- **Background**: every player screen uses `IptvBackgroundEffect`; nothing streams after `ON_STOP` (live and multiview
  stop and re-tune on `ON_START`, VOD pauses).
- **Times**: programme times are epoch **seconds**, everything else milliseconds.
- **Channel refs**: ids are unique per source only — always use `IptvChannelRef(sourceId, channelId)`.
- **Catch-up**: past programmes play via `livePlayer(..., startAtEpochMs)`; seeking reopens the archive stream at
  the new time; within 45 s of now counts as live.
- **Recording** runs in the app process (TS byte copy / HLS segment polling); a `dataSync` foreground service
  keeps the process alive in the background while recording or when one is due within 20 min; an exact alarm
  (`SCHEDULE_EXACT_ALARM`, special access, no prompt) wakes the app 10 min before later ones. Without that access
  (default on Android 14+ new installs) the old 12 h window applies (4 h on Android 15+, whose dataSync limit is ~6 h/day). Recordings due
  while the app is closed are marked missed. Book through `IptvSeriesRules` / `IptvRecorder`, not the
  repository's raw CRUD.
- **Reminders**: phone = inexact alarm + notification (tap opens the live player); TV or notifications off =
  in-app dialog from `IptvReminderEvents.due`. Only the active profile's: other profiles' alarms are cancelled from the
  store on a switch, and the receiver checks the source's scope.
- **Parental**: groups locked per source, hidden until unlocked with the profile's IPTV PIN (PBKDF2 hash);
  unlock ends on restart or profile switch. A locked channel opened directly (reminder, search, recordings) is refused
  (`IptvLiveStatus.LOCKED`), and its recordings are hidden while locked.
- **TV screens**: claim focus with `claimIptvFocus` (observed-focus policy) or `claimFocusOrReport`, never
  `runCatching { requestFocus() }`; secondary text uses `IptvSmallText` (theme `bodySmall`), never < 14 sp. Upstream
  guard tests (`TvSilentFocusClaimSourceTest`, `TvTypographyReadabilityTest`) enforce both.

## Testing

- Unit tests: `android-shared/src/androidUnitTest/.../iptv/` (parsers, store, sync against `FakeIptvProvider`
  (MockWebServer), repository incl. per-profile isolation, large source 60k/200k, zapper, live session,
  multiview controller, recorder, rules, reminders); TV `TvGuideModelTest`; phone `LiveTvModelsTest`.
- Run: `:android-shared:testDebugUnitTest --tests 'org.siloserver.silo.common.iptv.*'` (plus the app tests).
- Real provider/device checks are still needed for: remote keys (Channel/Last/Info/Guide), guide feel with
  thousands of channels, multiview on low-end boxes, catch-up URL shapes, background recording under OEM battery
  savers, reminder notifications, file picker, the exact-alarm wake-up (Android 12–15, access on and off), playback
  stopping/resuming when the app is left.

## Release log

- 1.2.0-hevc build 88 (first IPTV build): everything above, unverified on devices.
