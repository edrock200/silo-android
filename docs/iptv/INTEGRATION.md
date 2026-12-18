# Where IPTV plugs into the Silo apps (map, 2026-12-16)

`AS` = android-shared/src/androidMain/kotlin/org/siloserver/silo/common, `PH` = androidApp/src/androidMain/kotlin/org/siloserver/silo/android,
`TV` = androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv, `SH` = shared/src/commonMain/kotlin/org/siloserver/silo.

## DI (Koin 4.1)
- Modules: `SH/di/SharedModule.kt` (`sharedModules()`), `AS/di/PlayerModule.kt`, `AS/di/AdminModule.kt`, phone `PH/di/AndroidModule.kt`, TV `TV/di/AndroidTvModule.kt`.
- Startup lists: `PH/SiloApplication.kt:55`, `TV/SiloTvApplication.kt:52` (`modules(sharedModules() + playerModule + ... + androidTvModule + diagnosticsModule)`); post-Koin starters run there in `runCatching` (e.g. `HevcLevelOverrideBinder.start`). Add `iptvModule`.
- Compose: `koinViewModel()` (org.koin.compose.viewmodel), `koinInject()` (org.koin.compose).

## Profile / scope
- `SH/network/ServerRegistry.kt`: `activeServerId`, `activeEntry: StateFlow<ServerEntry?>` (id, url, accountId, profileId), `activeAccountId`.
- `SH/repository/ProfileRepository.kt`: `getActiveProfileId()`, `profileSwitches: SharedFlow<Unit>`; `SH/model/profile/ActiveProfileStore.kt` `activeProfile: StateFlow<Profile?>`.
- `TokenManager.snapshotCurrentScope(): AuthScopeSnapshot?` (serverId, profileId, serverUrl, profileToken, identityGeneration).
- `SH/network/IdentityTransitionBarrier.kt`: `transitions: SharedFlow<IdentityTransition>` (phase WILL_CHANGE/DID_CHANGE, `affectsCurrentIdentity`); pattern: `SH/repository/ImageCapabilitiesSession.kt:start()`.
- Per-profile prefs file naming: `AS/store/AccountScopedKeys.kt`; encrypted prefs: `shared/src/androidMain/.../network/SecureSharedPrefs.kt` (EncryptedSharedPreferences + MasterKey available).

## Storage / build
- Only Room DB: `AS/data/db/SiloDatabase.kt` (`silo.db`, v17). IPTV uses its own SQLite file instead.
- android-shared androidMain deps: room, datastore, kotlinx.serialization.json, ktor core, work-runtime-ktx, koin, coil, media3 (exoplayer, hls, datasource-okhttp, session, ui). OkHttp is transitive (no catalog alias; `AS/player/PlayerOkHttpClient.kt` imports it). Avoid new dependencies (a new artifact needs a checksum in gradle/verification-metadata.xml and the owner's approval).

## TV navigation
- `TV/ui/shell/TvRootDestination.kt` sealed (Home, LibraryType, ForYou, Calendar) → add `data object LiveTv`.
- `TV/ui/shell/TvMediaDestinations.kt` `visibleTvRoots(libraries, showAudiobooks)` → add `showLiveTv`; call site `TvMainShell.kt:~360`.
- `TV/ui/shell/TvTopMenuBar.kt:169` — per-root `when` branches + FocusRequesters (~248, ~276, ~553).
- `TvMainShell.kt`: nested NavHost (~1361) `shellComposable(TvMainRoute.X.route)`, route↔root (~2058, ~2082), selection (~954–1003); template = Calendar block (~1645): `TvCalendarScreen(onInitialContentFocus, onMoveUpToMenu = { focusState.requestMenuFocus(TvTopMenuPanel.Root(...)) }, focusRequest = contentFocusRequest, onContentUpFallbackChanged = onContentUpFallback)`. `TvMainRoute` in `TV/ui/navigation/TvRoute.kt:400`.
- Outer graph `TV/ui/navigation/TvAppNavigation.kt` (NavHost ~1076); example `composable(TvRoute.AdminConsole.route) { TvAdminConsoleScreen(onClose = { navController.popBackStack() }) }` (~2038). Shell gets outer callbacks as `TvMainShell` params (~1399–1430).
- Shell-tab screen contract to imitate: `TV/ui/screens/calendar/TvCalendarScreen.kt:173`.

## Phone navigation
- `PH/ui/navigation/BottomNavBar.kt:186` `enum class Tab(route, labelRes, icon, selectedIcon)`; `PH/ui/navigation/MobileMediaTabs.kt` `visibleMobileTabs(...)`; `PH/ui/screens/MainScreen.kt` (visibleTabs ~332–356, vanished-tab fallback ~379–410, content `when` ~627, title ~772).
- `PH/ui/navigation/Routes.kt` `sealed class Route`; `PH/ui/navigation/AppNavigation.kt` NavHost (~842), tabs `composable(Route.X.route) { MainScreen(navController, Tab.X) }` (~1520).

## Settings
- Phone: `PH/ui/screens/settings/SettingsScreen.kt` (overview rows `SettingsNavigationRow`, search `search.matches`), sub-pages in `SettingsPages.kt`, routes `Route.SettingsPlayback`, `AppNavigation.kt:1602+`. Experimental group `SettingsScreen.kt:360–380`.
- TV: `TV/ui/screens/settings/TvSettingsScreen.kt` `TvSettingsCategory` enum (~384), `tvSettingsVisibleCategories`, pane dispatch (~908); rows `SettingsGroup`, `SettingsValueRow`, `SettingsActionRow`, `SettingsToggleRow`, `SettingsInfoRow`, `TvSettingsPickerSheet`, `SettingsFooterText`.

## Player
- Silo player: `AS/player/SiloPlayerFactory.kt` (used only by `SiloPlaybackService`), `AuthenticatedDataSourceFactory`, `MediaAuthInterceptor` (strips Silo credentials off other origins). No arbitrary-URL player exists → IPTV has its own.
- TV keys: `TV/MainTvActivity.kt:343` `dispatchKeyEvent` → `TvPlayerRemoteKeyBridge` (`install/clear(handler)`, used by `TvPlayerScreen.kt:1656` in a DisposableEffect; the AndroidView PlayerView steals first-key focus). `TvPlayerRemoteKeyAction.kt` classifies keys.
- HEVC override: `AS/settings/HevcLevelOverrideBinder.kt`, `MediaCodecCapabilitiesProbe`.

## Strings
- All strings from `android-shared/src/androidMain/res/values*/strings_catalog.xml` (generated) as `org.siloserver.silo.common.R.string.x`; fork strings English-only in `res/values/strings_fork.xml`, prefix `fork_`. Guard test `CatalogSourceTest`.

## Background / notifications
- Workers via custom factories `PH/downloads/AppWorkerFactory.kt`, `TV/watchnext/TvWorkerFactory.kt` (`when (workerClassName)`); WorkManager initialised manually.
- Notification channels phone only (`SiloApplication.registerDownloadsNotificationChannel()`), `POST_NOTIFICATIONS` requested in `PH/MainActivity.kt:412`.
- Phone manifest has FOREGROUND_SERVICE_DATA_SYNC + `SystemForegroundService`; TV manifest lacks DATA_SYNC (add for recording).

## Search / Home
- TV search `TV/ui/screens/search/TvSearchViewModel.kt:63` (+ `TvSearchScreen.kt:136`, people row above grid); phone `PH/ui/screens/search/SearchViewModel.kt:141`, `SearchScreen.kt`.
- Home: TV `TV/ui/screens/home/TvHomeScreen.kt` → `TvSkylineSectionFeed` (complex focus); phone `PH/ui/screens/home/HomeScreen.kt:126` LazyColumn (`item(key=...)`).

## Images
- `AS/images/SiloImageLoader.kt` uses `SiloOkHttp.imageClient` (no Silo auth, but Silo UA and `.localRoute()` TLS). Check LocalRouteTls falls back to normal trust for third-party logo hosts.

## TV components
- `TV/ui/components/`: `TvMediaCard`, `TvMediaRow`, `TvCatalogGrid`, `TvFilterChip`, `TvPrimaryPillButton`/`TvSecondaryPillButton`/`TvSquareToggleButton`, `TvSectionHeader`, `TvLoadingScreen`/`TvErrorScreen`, `TvPinEntryDialog`, `TvChoiceSheet`, `TvOptionDialog`, `TvDialog`. Focus helpers `TV/ui/focus/` (`rememberTvContentInitialFocus`).

## Tests
- JUnit4 (`kotlin("test-junit")`), Robolectric 4.18.1, coroutines-test, okhttp mockwebserver, compose-ui-test; android-shared tests in `android-shared/src/androidUnitTest`. Room example `SiloDatabaseDaoTest` (Robolectric).
