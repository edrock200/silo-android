# IPTV UI brief (TV and phone)

Read DESIGN.md, INTEGRATION.md and CORE-API.md (Core, Player, Recording and reminders sections) first. Plezilo's
screens are the functional reference (scratchpad `plezo-iptv/lib/screens/livetv/`, `lib/screens/settings/*iptv*`);
the Silo app's own components and look are the visual reference. Don't copy Plezilo's look; make it feel native
to Silo on each device.

## Screens and behaviour (both apps)

1. **Settings → Live TV** (phone: a row on the Settings overview opening a page; TV: a `LiveTv` settings
   category/pane). Lists the profile's sources (name, type · host, channel count, last refresh, error), Add source,
   per-source enable switch, reorder, IPTV PIN (set/change/remove) and "Show locked groups" (unlock with PIN).
2. **Add source**: type picker (M3U address, M3U file — phone only uses the system file picker
   (`ActivityResultContracts.OpenDocument`), TV offers address only unless a picker is available —, Xtream login).
   Fields: name, address / server + username + password (masked, show toggle), optional guide addresses (list),
   advanced (user agent, referrer). Xtream: "Test login" (testXtreamLogin) showing status/expiry/connections.
   Save → addSource → shows progress (status flow) → back to the list. Errors mapped from `IptvError` to
   `fork_iptv_*` strings. No sample providers, no links, no hints where to get streams.
3. **Source settings**: every `IptvSourceConfig` field (refresh intervals, guide shift, guide past/future days,
   numbering, use source guide, include VOD, M3U movie files as movies, Xtream output ts/m3u8 and timeshift.php
   switch, UA/referrer, guide address list), Refresh now / Refresh guide, status lines (playlist / guide /
   VOD: counts, last success, error incl. `interrupted`), account info for Xtream, Groups editor, Channels editor,
   Remove source (confirm).
4. **Group editor**: live groups (and movie/series categories as tabs) with hide, reorder (TV: move up/down
   buttons; phone: drag or up/down), lock (live groups; needs a PIN set).
5. **Channel editor**: search, per channel hide, rename, number, guide mapping (pick from `guideChannels`),
   time shift minutes.
6. **Live TV tab** (only while `IptvRepository.hasLiveTv` is true; leave the tab gracefully if it turns false while
   shown): sub-tabs Guide, Channels, Favorites, Recordings, Movies, Series (Movies/Series only when `vodCounts` > 0
   for some source). A group bar filters Guide and Channels (All, Favorites, Recents, then groups).
   - Guide grid: channels (number, logo, name) × time (30-min slots, now line), programme cells sized by duration,
     past cells dimmed and playable when the channel has catch-up (`livePlayer(..., startAtEpochMs)`), report
     visible rows via `guideRowsShown`, reload on `dataRevision`/`guideRevision`, jump to now, day/time step.
     TV: D-pad moves cell to cell across time and rows, OK opens programme details, long-press/Menu toggles
     favourite. Phone: horizontal + vertical scroll, tap opens details.
   - Programme details sheet: title, time, channel, description, episode, actions Watch / Watch from start /
     Record / Record series (rule options: new only, any channel, keep last N) / Remind (toggle) / Cancel recording.
   - Channels: list with logo, number, name, now/next with progress, recording badge (`IptvRecorder.state`),
     favourite star; OK/tap plays; long-press/Menu toggles favourite.
   - Favorites: same rows in saved order, reorder mode.
   - Recordings: Scheduled, Recorded (play, delete), Failed (reason), Series rules (edit/delete); stop a running one.
   - Movies / Series: category bar + poster grid (paged `vodPage`, sorts name/added/rating), search field,
     Continue Watching row at the top; detail screens (movie: plot, year, rating, genre, play/resume, mark watched;
     series: seasons → episodes with watched state, play/resume). Register `IptvRoutes.MOVIE_DETAIL` /
     `SERIES_DETAIL` (and all settings routes) in your app's `tvIptvGraph` / `phoneIptvGraph` (new NavGraphBuilder
     extension in your IPTV package; one-line hook in the outer NavHost next to the player graph call).
   - Multiview button in the tab's header (opens `IptvRoutes.multiview()`).
   - Empty/error states: no channels yet (refreshing… with progress), every source failed (error + Settings).
7. **Search**: a "Channels" section (searchChannels) and "On TV" (searchProgrammes) in the app's search results,
   only when the profile has IPTV; selecting plays / opens details.
8. **Home**: a "Favorite channels" row (favorites with now playing) at the top of Home, only when non-empty; also
   call `IptvRepository.homeLoaded()` once Home's first load settled.
9. **Reminders**: collect `IptvReminderEvents.due` at the app root → in-app dialog (title, channel, Watch now /
   Dismiss). Phone: collect `IptvReminderEvents.openRequests` → navigate to the live player if the source belongs
   to the active profile, then `consumeOpenRequest()`.
10. **Parental**: locked groups hidden until unlocked; the unlock lives in Live TV settings and in the group bar
    ("Show locked" → PIN). Unlock ends on restart/profile switch (core handles).

## Rules

- All strings in `android-shared/src/androidMain/res/values/strings_fork.xml`, English, `fork_iptv_<app>_*` or
  shared `fork_iptv_ui_*`. The TV and phone tasks run in parallel: TV appends its strings as ONE contiguous block
  named `fork_iptv_tv_*` (+ shared ones it needs, prefixed `fork_iptv_ui_*`), phone as `fork_iptv_phone_*` /
  `fork_iptv_ui_*`. If both define the same `fork_iptv_ui_*` name the merge will conflict — so prefer app-specific
  prefixes; use `fork_iptv_ui_*` only for strings you are sure the other app needs identically, and don't worry
  about duplication.
- Logos: third-party images. Use Coil with the app's image loader only if `SiloOkHttp.imageClient`'s
  `localRoute()` TLS falls back to normal trust for non-Silo hosts (verify in `shared/src/androidMain/.../localroute/`);
  otherwise create one IPTV `ImageLoader` (android-shared, `org.siloserver.silo.common.iptv.ui.IptvImages`) on
  `IptvHttp.client`. Whoever finds it first: TV task owns this decision and file; the phone task must use
  `IptvImages` if it exists after merge, so phone code should call a single local helper
  `iptvLogoModel(url)`/composable that is easy to switch.
- Edits to upstream files: one-line hooks only (tab enum value, a `when` branch, a nav call, a settings row). Put
  everything else in new files under the IPTV packages.
- TV: everything reachable and operable by D-pad, sensible initial focus, Back behaviour, focus restoration
  when returning from the player. Follow the shell-tab contract of `TvCalendarScreen`.
- Phone: touch, portrait and landscape, Material 3 as the app uses it.
- Never log URLs, logins or PINs. No new dependencies.
- Gradle: one build at a time — always `flock /tmp/claude-0/fork-work/gradle.lock ./gradlew -q
  -I /tmp/claude-0/fork-work/mirror.gradle -Dorg.gradle.jvmargs=-Xmx6g
  -Pkotlin.compiler.execution.strategy=in-process -Dorg.gradle.parallel=false --max-workers=2 …` with
  `ANDROID_HOME=/home/user/android-sdk`, long timeouts.
- Done means: the IPTV tests pass, your app compiles, your app's `lintDebug` reports no new errors, unit tests
  for any non-trivial pure logic you add (e.g. guide layout maths, group bar model), and (TV) a Robolectric/Compose
  UI test or two for the most important flows if feasible within reasonable time.
