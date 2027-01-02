# Changelog — edrock200/silo-android fork

This fork tracks [Silo-Server/silo-android](https://github.com/Silo-Server/silo-android)
and adds an HEVC level override, in-app YouTube trailers, a Trailer
button, live AI subtitles, and an admin console. Fork builds use the upstream public version with a `-hevc` suffix.
APKs are on the
[`apk-builds`](https://github.com/edrock200/silo-android/tree/apk-builds) branch.

## 1.2.0-hevc (build 125) — 2027-01-02

Based on upstream `main` at `ab23e7540` (public version 1.2.0, tester build
`v1.2.0-beta.38`), as build 124. Signed with the same key as build 46. Only the
admin console changes.

### Admin console (silo-server `952ecf94`)

- A new library can be created switched off: it stays hidden and isn't scanned
  until it is enabled.
- A new library can have its descriptions translated when the providers don't
  have the language.
- Left at "Not set", neither is sent, so older servers still accept the form.

## 1.2.0-hevc (build 124) — 2027-01-02

Based on upstream `main` at `ab23e7540` (public version 1.2.0, tester build
`v1.2.0-beta.38`). Signed with the same key as build 46. Fork changes are
carried over unchanged.

### TV

- New setting Surround Passthrough (Settings → Playback → Advanced) for sound
  systems that claim a format they can't play, such as DTS-HD movies without
  sound: Automatic (as before), DTS Core Only, Dolby Only or Off (upstream
  #1407). It applies to Silo's own player, not to your IPTV sources.

### Admin console (silo-server `406e1632`)

- The order of all TV channel collections can be changed together.

## 1.2.0-hevc (build 123) — 2027-01-01

Based on upstream `main` at `35857448e` (public version 1.2.0, tester build
`v1.2.0-beta.38`). Signed with the same key as build 46.

### Live TV

- Phone: the server's Live TV has its own tab. With five tabs on the bar,
  Calendar moves to the profile menu; tablets keep both (upstream #1708). Your
  own sources keep their tab, named "IPTV" next to it, with its own icon.
- The guide goes back to its top and to now with one button (#1696).

### Playback and subtitles

- TV: films, episodes and channels share one simpler set of player controls
  (#1681).
- A fallback subtitle language can be set (#1624), choosing Always on asks for
  a language (#1629), and subtitles no longer start in a language nobody chose
  (#1628).
- The phone's session ends once Chromecast plays (#1684).

### Fixed

- TV: a finished season finale shows as watched (#1671), Calendar keeps its
  focus (#1702), and detail pages follow the system text size (#1659).
- Downloads load after a profile switch (#1709), and a profile asks for its PIN
  before Require PIN is saved (#1700).
- Error messages no longer show the server's address (#1686, #1689).
- Uploaded subtitles are labelled as uploads on TV (#1685), and a title's only
  edition is named (#1704).

## 1.2.0-hevc (build 122) — 2026-12-31

Based on upstream `main` at `2990e41cb` (public version 1.2.0, tester build
`v1.2.0-beta.36`). Signed with the same key as build 46.

### Live TV

- Silo servers can now offer Live TV of their own: a Live TV tab on TV, a
  button on the phone's Home, On Now rows, a full guide and a channel player
  (upstream #1598, #1608, #1693). Servers without it show nothing new.
- Your own IPTV sources are unchanged and stay on the device. When the server
  has Live TV too, their tab is named "IPTV" so the two can be told apart.

### From upstream

- TV: keep the watch state the server has when a change fails (#1677), pages
  open at their top (#1661), rows keep still when focus moves (#1670), and
  Search, dialogs and the offline notice no longer overlap (#1658, #1660,
  #1662).
- Trailers open in SmartTube and other YouTube apps (#1663).
- Playback goes on when headphones and speaker swap (#1676), and starting over
  keeps the tracks you picked (#1679).
- Phone: Watchlist, Favorites, History and Calendar load again when the server
  is back (#1665).
- The calendar follows a time zone change (#1669), and badge text is easier to
  read (#1672, #1673).

## 1.2.0-hevc (build 121) — 2026-12-31

Based on upstream `main` at `68c0de08d` (public version 1.2.0, tester build
`v1.2.0-beta.36`). Signed with the same key as build 46. Fork changes are
carried over unchanged.

### Admin console (silo-server `beddc064`)

- A scheduled channel has an "on air" page: the program playing now, when it
  started and ends, and how many are watching.
- A new schedule rule can replace the program on air right away. That ends the
  playback of everyone watching it, so it only happens when a program is named.

### From upstream

- TV: a season's favorites are read together instead of one episode at a time
  (#1635).
- TV: All search no longer asks the server for a total it doesn't show (#1636).

## 1.2.0-hevc (build 120) — 2026-12-30

Based on upstream `main` at `52fe3b9fa` (public version 1.2.0, tester build
`v1.2.0-beta.36`). Signed with the same key as build 46. Fork changes are
carried over unchanged.

### From upstream

- TV: Home and other rows move without rebuilding their cards, and the large
  artwork above them is prepared before the next card gets focus (#1634,
  #1638, #1640, #1644).
- TV: the keyboard's Next key moves from the username to the password (#1657).
- TV: starting, stopping or cancelling a timed capture keeps focus (#1653).
- TV: a request shows the step it is really on, as on the phone (#1655).
- The sign-in field says that an email works too, and ignores spaces around it
  (#1654).
- The AI transcription allowance is refreshed after a failed job (#1656).
- The sleep timer list checks no preset while the timer is off (#1648).
- Phone: the device sign-in page has a back arrow (#1651), and the For You
  load error is centred (#1652).

## 1.2.0-hevc (build 119) — 2026-12-29

Based on upstream `main` at `855514af7` (public version 1.2.0, tester build
`v1.2.0-beta.35`). Signed with the same key as build 46. This build fixes what
a second review found in the player, audiobook and settings code.

### Phone

- The sleep timer stops playback while the phone is locked.
- Downloads, ebook progress and audiobook bookmarks work on Android 7. The app
  now uses Google's `desugar_jdk_libs_nio`.
- Audio picked while a subtitle change is loading is kept.
- An error during a track change no longer ends the session being recovered.
- Retry after an error plays instead of opening paused.
- Commands from the server reach episodes that started while the phone was
  locked.

### TV

- A subtitle change that fails goes back to where you were, not to where
  playback was started.
- A track pick that fails is no longer kept as your choice, or shown as
  playing.
- A track chosen from another device can't switch tracks in a later episode.
- Changing the audio output is noticed while a downloaded subtitle is on.
- Up Next stays reachable with the remote after the next episode fails to
  start.
- Subtitle and language settings changed quickly show the right values.

### Audiobooks

- Books in several files go on when a file is shorter than the server measured.
- Your place is kept in downloads stored without a length.

### From upstream

- TV: no stutter when artwork loads after a pause (#1641), backdrops loaded at
  the size they are drawn (#1643), and less drawing for closed menus (#1637).
- TV: the libraries behind the interface are compiled ahead of time (#1642).

## 1.2.0-hevc (build 118) — 2026-12-29

Based on upstream `main` at `10ae3b214` (public version 1.2.0, tester build
`v1.2.0-beta.35`), as build 117. Signed with the same key as build 46. This
build fixes what a review of the apps found.

### Admin console

- Editing a collection no longer removes its poster and backdrop. An edit now
  sends only the fields that were changed.
- Editing an overlay's items loads the whole list first. Before, saving a list
  of more than 50 removed the rest.
- An account without an email address can be edited.
- Single settings and a collection's items can be saved.
- Lists show what the server says beside them, such as backup warnings and the
  Live TV access mode.
- A change that is still being sent when you press Back finishes, and the list
  under it is read again.

### Live TV

- Opening an episode while the provider is down shows an error instead of
  closing the app.
- Catch-up carries on from where you were when its stream ends or drops.
- A stored IPTV PIN can only be replaced or removed with that PIN.
- Phone: reminders also arrive while the phone is idle.
- TV: Watch now on a reminder switches channels while another one is playing.
- Changing a source's settings during its refresh reads it again with them,
  and a source removed during its refresh leaves no data behind.
- Recordings that finish are not marked as interrupted; adding a favourite no
  longer reloads a large channel list.

### Playback and downloads

- The sleep timer also stops the countdown to the next episode.
- Up Next skips a season that has nothing to play.
- Phone: Dolby Vision `.ts` files are downloaded in a form that shows their
  picture. Such files already on the phone need downloading again.
- Asking again for an AI subtitle you deleted always makes a new one.
- TV: a subtitle download interrupted by a playback change can be tried again.

### TV navigation

- Search: Live TV results can always be reached with the remote.
- Removing a card on the Continue Watching page highlights the next one.
- The Trailer button is remembered on a season without episodes.
- The PIN pad takes a new PIN after two quick refusals.

## 1.2.0-hevc (build 117) — 2026-12-29

Based on upstream `main` at `10ae3b214` (public version 1.2.0, tester build
`v1.2.0-beta.35`). Signed with the same key as build 46.

### From upstream

- TV: moving up on Home goes one row at a time, and a row returns to the card
  you left (#1633).

### Admin console

Refreshed from silo-server `99a7e168`:

- Libraries can check whether the server is able to watch a folder for changes
  before a library uses it.
- The hardware acceleration page lists the machine's graphics cards and
  whether the server can use them.
- "Watch Companion" is now called "Understory", as in Silo.

## 1.2.0-hevc (build 116) — 2026-12-28

Same app as build 115 (upstream `main` at `3e549e2c1`, public version 1.2.0,
tester build `v1.2.0-beta.35`), signed with the same key as build 46.

### Admin console

Refreshed from silo-server `f73154db`:

- Libraries lists the files that belong to a series but couldn't be matched to
  an episode, so no season shows them, with a search.
- Server Live TV viewers show how the channel reaches them (packaged or
  direct), whether and why the server converts it, and how long it took to
  start.

## 1.2.0-hevc (build 115) — 2026-12-28

Based on upstream `main` at `3e549e2c1` (public version 1.2.0, tester build
`v1.2.0-beta.35`). Signed with the same key as build 46. The admin spec was
refreshed from silo-server `d8afdf21`, with no change an admin would see.
Most of this build fixes what a review of the fork's own code found.

### Live TV

- Taking the lock off a locked group in the group editor asks for the IPTV PIN.
- Stream addresses from M3U playlists are stored encrypted, like the logins.
- TV: Live TV reopens where you left it after the app was closed in the
  background, instead of on Home.
- Another device can't start a Silo video over a playing channel.

### AI subtitles

- TV: a finished subtitle turns on even when the server's notice is missed.
- Asking again for a subtitle you deleted makes a new one.

### Admin console

- Pages reload after a change instead of showing a "changed since" error.
- Channel collections, collection channels and contents, and schedule rules
  open with their current values.
- Saving a collection's profiles or Live TV access is no longer refused, and
  the access page shows its mode.

### From upstream

- Playback keeps going from its buffer before leaving a slow Silo Direct
  connection (#1626).

## 1.2.0-hevc (build 114) — 2026-12-28

Based on upstream `main` at `c8a015598` (public version 1.2.0, tester build
`v1.2.0-beta.35`). Signed with the same key as build 46.

### From upstream

- Dolby Vision `.ts` files show their video instead of playing sound only;
  the server repackages them (#1619).
- ALAC audio in MKV files plays with correct timing (#1622).
- TV: chosen subtitles stay on when the player recovers from a decoder error
  (#1621).
- Phone: the remote reaches a TV on your network while a VPN is on (#1618),
  and shows the series poster while an episode plays (#1620).

### Admin console

Refreshed from silo-server `44e2fde2`:

- Server Live TV: a channel's schedule can skip titles that exist only in 4K,
  or play only those with a 4K version.
- Item metadata: lock or unlock single fields without replacing the others.
- Task history says when a run was stopped for reaching its time limit, and a
  failed storage check says why.

## 1.2.0-hevc (build 113) — 2026-12-27

Based on upstream `main` at `8041c26c4` (public version 1.2.0, tester build
`v1.2.0-beta.35`). Signed with the same key as build 46. The admin spec was
refreshed from silo-server `f515befe`; its one new operation belongs to the
web app's Server Wrapped pop-up, so the console leaves it out.

### From upstream

- TV: playback speeds from 0.5x to 3x, as on phone (#1393).
- TV: no TrueHD passthrough dropouts at the start or after quick skips
  (#1612); gray HDR PGS subtitles are white again (#1613).
- Search has a new glass look on phone and TV, with requests grouped in their
  own panel (#1617) and matched to the chosen filter (#1609).
- The full page of a collection row has Shuffle (#1593).
- TV: sideloaded installs are compiled with the baseline profile (#1611), and
  Home's backdrops and card badges take less drawing (#1594, #1595, #1596,
  #1600).
- TV: deleting a profile asks on a glass dialog (#1571).
- Evenly spaced badge letters (#1610), larger action captions on phone
  (#1616), a More menu that doesn't shift on first tap (#1614), and calendar
  episode details directly under short titles (#1615).

## 1.2.0-hevc (build 112) — 2026-12-27

Based on upstream `main` at `d0b3b4335` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Signed with the same key as build 46. The admin spec was
refreshed from silo-server `d0a9c150`, with no change an admin would see.

### From upstream

- Phone: the remote for another device shows Up Next in its own panel, no
  longer over the artwork (#1605).
- TV: moving up on Home past For You stays on the cards; the row's "See all"
  link is gone (#1604).

## 1.2.0-hevc (build 111) — 2026-12-26

Based on upstream `main` at `649fe4ae3` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Signed with the same key as build 46. The admin spec was
refreshed from silo-server `66016390`, with no change an admin would see.

### From upstream

- Dolby Vision Profile 10 (AV1) files play through their HDR base layer on
  devices with a 10-bit hardware AV1 decoder but no Dolby Vision support for
  them (#1597).

## 1.2.0-hevc (build 110) — 2026-12-26

Based on upstream `main` at `ba1894e00` (public version 1.2.0, tester build
`v1.2.0-beta.34`), the same as build 109. Signed with the same key as build
46. The admin spec was refreshed from silo-server `8050e778`.

### Fork

- Admin console: a new Server Live TV group for the Live TV the Silo server
  now has (silo-server #7062, off by default): channels, sources (tuners and
  playlists), guide sources, channel collections, who can watch, live streams
  and history, and TV settings. This is separate from the fork's own Live TV,
  which plays sources added on the device.
- Admin console: Media transfers lists files sent outside a playback session;
  users, access groups and policy have the new live stream limits.

## 1.2.0-hevc (build 109) — 2026-12-25

Based on upstream `main` at `ba1894e00` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`893e2b9f`.

### Fork

- AI subtitles shown while they're being made now use upstream's own version
  (#1435); the fork's was removed. Playback pauses for up to 30 seconds until
  the first lines arrive. The fork's other AI subtitle fixes stay.
- Starting Live TV on the phone closes a Silo video still playing in its small
  window, so the two never play together.
- Admin console: libraries have the new Watch Companion switch (dialogue
  recaps), and AI usage lists recaps.

### Upstream changes since the previous build

- fix(profiles): close the open profile when Switch Profile opens on phone (#1319)
- feat(auth): request a password reset link from sign-in (#1377)
- fix(accounts): keep the open account while adding another (#1372)
- fix(accounts): return to the open account when leaving a new server's sign-in (#1374)
- fix(profiles): lock Manage Profiles again when Silo asks who's watching (#1483)
- feat(auth): explain when a saved server can't be used and offer a way on (#1452)
- fix(profiles): let a manager limit a profile's playback quality (#1400)
- fix(profiles): add the maximum advisory age to the profile limits (#1445)
- fix(profiles): allow single titles above a profile's limit (#1446)
- feat(tv): list favorite audiobooks in Favorites (#1448)
- fix(search): leave audiobooks out of phone search when they're hidden (#1470)
- fix(phone): add and delete rows on Home and library pages (#1512)
- fix(tv): add, delete, move and reset rows in Home Sections (#1528)
- fix(catalog): keep loaded titles when the next page fails (#1472)
- fix(detail): put the pickers beside Play on landscape tablets (#1430)
- fix(detail): rate movies and series again on phone, tablet and TV (#1456)
- feat(watch-party): let the host change the title while the party plays (#1463)
- fix(watch-party): offer Return everyone to lobby when the title ends (#1509)
- feat(watch-party): choose an episode inside the party picker (#1511)
- fix(player): show and seek the title's own time on the lock screen (#1425)
- fix(player): make the Skip Credits setting skip credits (#1450)
- fix(player): return to Up Next when the next episode fails to start (#1513)
- fix(player): do not treat a stream or download that stops early as finished (#1514)
- fix(phone): keep saving watch progress while a video plays in the background (#1474)
- fix(audiobooks): show the whole book and its chapter in system media controls (#1502)
- fix(audiobooks): let the sleep timer stop at the end of the chapter (#1488)
- fix(tv): give the phone remote the TV's own audio and subtitle menus (#1510)
- feat(player): show AI subtitles while they are being made (#1435)
- feat(player): show a second subtitle track above the first (#1493)
- fix(downloads): keep one profile's downloads out of the next profile's list (#1500)
- fix(downloads): choose the version and see what is included before downloading (#1489)
- fix(downloads): warn before a large download or one that will not fit (#1538)
- fix(downloads): show running downloads first with size, speed and time left (#1540)
- fix(downloads): show what has been watched on the Downloads page (#1543)
- fix(downloads): find every watched download to clear and let people review the list (#1545)
- fix(downloads): show a download's state on the title page and let it be deleted there (#1535)
- fix(downloads): download new episodes of a series automatically (#1507)
- fix(downloads): notify when downloads finish or fail (#1552)
- fix(downloads): pause and resume a download (#1553)
- feat(downloads): delete episodes of a monitored series after they are watched (#1550)
- feat(tv): read from the right in Arabic and Hebrew (#1549)
- feat(player): keep browsing Silo while a video plays in Picture in Picture (#1548)

## 1.2.0-hevc (build 108) — 2026-12-25

Based on upstream `main` at `4894afc90` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`238544dc` (wording only).

### Fork

- A card removed from a Continue Watching or Next Up "Explore all" page stays
  gone when the page is pulled down to refresh at the same moment.

### Upstream changes since the previous build

- fix(calendar): refresh when you come back to Calendar (#1428)
- fix(i18n): translate rows named after a gallery preset (#1584)
- fix(player): finish episodes properly when Next episode is Off (#1583)
- fix(metadata): keep locks another admin sets while you save (#1564)
- fix(tv): return to the opened title in a library collection (#1418)
- fix(player): return to the title page when a local trailer ends (#1586)
- fix(push): retry a failed notification lookup within its time limit (#1491)
- fix(player): draw italics, bold and authored colours in text subtitles (#1396)
- fix(setup): let people cancel a connection attempt (#1370)
- fix(tv): mark and focus the last used profile on Who's watching? (#1534)
- fix(audiobooks): offer skip back and skip forward on the lock screen (#1465)
- fix(profiles): close the last profile when the app moves to another account or server (#1531)
- fix(profiles): ask for the profile again after Silo was ended in the background (#1364)
- fix(pairing): always ask a refused account to sign in again (#1357)
- fix(auth): mark sign-in fields for password managers (#1369)
- fix(setup): save the HTTPS address when an http:// server redirects (#1376)
- fix(profiles): choose a photo as a profile picture on the phone (#1415)
- fix(tv): return to the opened card in Watchlist and Favorites (#1356)
- fix(downloads): offer Skip Intro, Recap and Credits in downloaded episodes (#1508)
- fix(tv): keep a library's Sort, Filter and Shuffle row below the top menu (#1440)
- fix(tv): show an error and Retry when seasons or episodes fail to load (#1524)
- fix(tv): return to the episode row after playback started from it (#1523)
- fix(requests): ask for a tap before a swipe cancels a request (#1478)
- fix(settings): fit two-pane Settings to small and large tablets (#1481)
- fix(profiles): offer the age-based rating limits and name what each allows (#1388)
- fix(detail): wait for the episode when Play is tapped during a season load (#1403)
- fix(player): list the preferred subtitle language first in both players (#1422)
- feat(libraries): pull down to refresh library pages and Explore all (#1454)
- fix(cards): show the years a series ran (#1441)
- fix(settings): keep settings changes that could not be saved and say so (#1501)
- fix(tv): say when a Watch Party title isn't available to this profile (#1419)
- fix(tv): let the remote scrub the audiobook timeline  (#1487)
- fix(player): draw separate ASS subtitles in the fonts attached to the video (#1434)
- fix(detail): offer Translate for episode descriptions too (#1458)
- fix(tv): show why a speed test was refused right away (#1383)
- fix(search): filter phone results by Movies and Series (#1469)
- fix(tv): say what happened when Up Next has nothing to play (#1394)
- fix(tv): refresh the launcher's Continue Watching row when playback ends (#1324)
- fix(phone): size cards for tablets and open foldables (#1499)
- feat(collections): pin a collection to Home or a library page, and share it (#1471)
- fix(audiobooks): keep Play on screen in landscape and use the room on tablets (#1541)
- fix(downloads): ask before deleting from the Downloads page (#1451)
- fix(downloads): stop offering Download to profiles that cannot use it (#1398)
- fix(downloads): apply the Wi-Fi only setting to downloads already waiting (#1381)
- fix(player): stop playback when the Picture in Picture window is closed (#1546)
- fix(tv): keep settings labels readable beside their values (#1397)
- fix(downloads): keep Wi-Fi only downloads off leftover mobile connections (#1536)

## 1.2.0-hevc (build 107) — 2026-12-24

Based on upstream `main` at `42fbe2071` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`1e6f0ef4` (wording only).

### Upstream changes since the previous build

- fix(tv): add a movie or series to a collection from the More menu (#1386)
- fix(detail): say which subtitle Auto plays and let a single track be picked (#1417)
- fix(ui): keep rows still when a card's long-press menu opens (#1574)
- fix(player): keep a skip made while the stream is being replaced (#1582)
- fix(player): go back to the playing version when another can't start (#1576)
- fix(diagnostics): stop uploads blocking sign-out and profile switches (#1580)
- fix(tv): keep one profile's version and track picks from the next (#1579)
- fix(cards): load the new profile's badges and poster size after Add Server (#1581)
- fix(cards): show a title played after it was marked unwatched as watched (#1578)
- fix(cast): play under the phone's account when profile IDs match (#1577)
- fix(auth): stop sign-out hanging when something else checks the login (#1575)

## 1.2.0-hevc (build 106) — 2026-12-24

Based on upstream `main` at `0747f0a28` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`74c52497`.

### Fork

- Live TV on phone: tapping the Live TV tab again scrolls its list or guide
  to the top, like upstream's other tabs.
- Live AI subtitles treat Bokmål, Nynorsk and Norwegian as one language, so
  Norwegian audio is transcribed instead of translated.
- Admin console: new entry for the metadata languages profiles use.

### Upstream changes since the previous build

- feat(remote): play a title on another phone or tablet that has Silo open (#1558)
- fix(phone): show the remote play prompt on glass (#1568)
- fix(profiles): hide the PIN while it is typed on the phone (#1378)
- fix(auth): say why sign-in is back when the session ends (#1343)
- fix(tv): leave the player with one Back while a title first loads (#1390)
- fix(profiles): keep a profile's limits when Child Profile is switched on and off (#1387)
- fix(home): give a featured row its title link and Explore all (#1447)
- fix(settings): explain the chosen Profile Selection option on phones and tablets (#1467)
- fix(tv): start Delete profile on Cancel and say what is lost (#1468)
- fix(audiobooks): keep a paused book paused when another part loads (#1346)
- fix(tv): keep the timeline's chapter marks when one chapter is short (#1392)
- fix(collections): show every title in a collection opened from a library (#1362)
- fix(audiobooks): add an audio output button to the player (#1485)
- fix(tv): fill the Watch Party picker with Home's rows (#1462)
- fix(remote): show the remote bar on glass on detail pages (#1570)
- fix(player): keep phone controls up for five seconds and after a menu closes (#1436)
- fix(player): open Silo from the playback notification  (#1476)
- fix(player): transcribe without translating when the audio is already in that language (#1420)
- fix(libraries): reopen the library you used last (#1412)
- fix(notifications): show the Silo mark in the status bar (#1464)
- fix(tv): let Right return to a scrolled settings pane (#1348)
- feat(settings): offer regional languages and prefer the exact variant (#1432)
- fix(subtitles): offer regional languages in subtitle search and AI subtitles (#1431)
- fix(home): keep new cards at the front of a row in view (#1414)
- fix(cards): say when a watched change or a removal from Home fails (#1444)
- feat(tv): add watched, Favorites and Watchlist actions to For You cards (#1355)
- fix(detail): ask to resume or start over from an episode card's Play (#1352)
- fix(detail): refresh the phone detail page after the player's last write lands (#1404)
- fix(detail): label Dolby Vision versions DV on the phone (#1329)
- fix(downloads): download the season on screen from a series page (#1367)
- fix(cards): name the show on episode cards in grids and search (#1354)
- fix(people): hide filters a person has no titles for on phones (#1385)
- fix(people): let a long biography be read in full on phones (#1405)
- fix(tv): show the episode length and time left in the Home hero (#1353)
- fix(tv): show the synopsis, series, year and audio language in the Info panel (#1395)
- fix(player): keep the saved subtitle style when system captions are on (#1433)
- fix(player): say why nothing plays next on the phone's Next Up screen (#1438)
- fix(tv): return to the episode when Back closes Up Next (#1389)
- feat(tv): start the focused card with the remote's Play button (#1442)
- fix(tv): remember the Calendar filter after a restart (#1416)
- fix(tv): let Back leave Manage Profiles instead of closing Silo (#1532)
- fix(tv): open the audiobook chapter list on the current chapter (#1345)
- fix(audiobooks): start a finished book from the beginning (#1347)
- fix(audiobooks): show the playing book's live state on its page (#1337)
- fix(audiobooks): show the book while it loads and a retry page when it fails  (#1486)
- fix(profiles): save the subtitle choice shown on New Profile (#1379)
- fix(settings): let one playback setting go back to the profile's value on phones and tablets (#1480)
- fix(notifications): name the title and decision when a request is approved or declined (#1333)
- fix(home): offer New Releases First and Hide Watched Items on Home (#1426)
- fix(artwork): load artwork that failed once the server is back (#1498)
- fix(detail): say when seasons or episodes fail to load and offer Retry (#1402)
- fix(player): keep 2x speed when the thumb slips during a hold (#1437)
- fix(audiobooks): adjust time left for speed and show the chapter's time left (#1484)
- fix(home): let phones reset Home and library rows to the server default (#1460)
- fix(tv): make Left leave a settings row instead of changing it (#1350)
- fix(subtitles): mark SDH tracks from the server's hearing-impaired flag (#1331)
- fix(tv): show long and bracketed subtitle titles (#1421)
- fix(playback): start a new session when recovery finds the old one gone (#1466)
- fix(tv): offer Change account and Sign out when profiles can't load (#1533)
- fix(libraries): refresh a library's pages when you come back to them (#1358)
- fix(detail): list subtitles by language on phone title pages (#1326)
- fix(detail): start a Watch Party from an episode's long-press menu (#1443)
- fix(phone): customize rows from Home and library pages (#1506)
- fix(navigation): scroll to the top when the current tab is tapped (#1413)
- fix(calendar): open the tapped episode instead of the show (#1429)
- fix(cards): mark downloaded titles on phone cards (#1530)
- fix(audiobooks): send streamed listening to the server and resume from the newest place (#1360)
- fix(player): let viewers stream a title they have downloaded (#1409)
- feat(detail): add Media Info to phone title pages (#1473)
- fix(player): stop remembering an automatic subtitle as the viewer's pick (#1423)
- fix(player): make Play work on the first press after an outside pause (#1320)
- fix(player): say when an administrator pauses, resumes or messages playback (#1459)
- fix(player): start the subtitle picked on a phone title page (#1492)
- fix(player): say how and why a title is delivered in playback stats (#1520)
- fix(detail): show description translations that take longer than 45 seconds (#1457)
- fix(tv): keep a moved Home row in view and focused (#1567)
- feat(phone): switch profiles and accounts in a sheet over the app (#1569)
- fix(detail): slide the page away with the back gesture (#1573)
- fix(downloads): say why a download failed and offer Retry (#1366)
- fix(libraries): show a library's collections under their group headings (#1449)
- fix(player): offer Retry and Go Back when playback fails (#1424)
- fix(downloads): say when a download waits for Wi-Fi or a connection (#1332)
- feat(phone): add watched, Favorites and Watchlist actions to For You and library cards (#1479)

## 1.2.0-hevc (build 105) — 2026-12-24

Based on upstream `main` at `569c4123c` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`2ffd89e5`.

### Upstream changes since the previous build

- feat(navigation): give the phone tab bar the iOS Liquid Glass look (#1496)
- build: update Android networking, image and other runtime libraries (#1497)
- feat(ui): give phone headers, menus and title pages the iOS glass look (#1556)
- feat(player): match the iOS and tvOS players' look on phone and TV (#1557)
- fix(player): hide subtitles while loading and stop oversized portrait text (#1561)
- fix(tv): give the player's menus a round shadow, not square corners (#1560)
- fix(tv): hide the typed PIN on the profile form (#1361)
- fix(tv): show the focused episode's own ratings in the series hero (#1363)
- feat(remote): move playback and keep controls in sync across Android screens (#1308)

### Fork

- Live TV uses upstream's new phone tab bar and header style; its multiview
  button moved into the shared header pill.
- Admin console: collections can hide watched titles, and playback history
  can be filtered by how the media was delivered.

## 1.2.0-hevc (build 104) — 2026-12-23

Based on upstream `main` at `feff64390` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`9465c88` (wording only).

### Upstream changes since the previous build

- build: move Android to Compose 1.13, Kotlin 2.5 and Android plugin 9.5 (#1495)
- fix(player): stop showing the old subtitle while the chosen one loads (#1554)
- fix(player): skip at once instead of 200 ms after the press (#1555)
- perf(playback): start MKV films without waiting for their seek index (#1518)
- perf(playback): start MP4 films without reading their whole index (#1521)

## 1.2.0-hevc (build 103) — 2026-12-23

Based on upstream `main` at `8e22ef128` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`c90f659` (wording only).

### Upstream changes since the previous build

- fix(profiles): load farm pictures through signed links on phone and TV (#1461)
- test(player): stop the staged replan test failing at random (#1477)
- test: keep only the tests that guard serious or silent failures (#1503)

## 1.2.0-hevc (build 102) — 2026-12-23

Based on upstream `main` at `da3087f5c` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`fe34b1c`.

### Upstream changes since the previous build

- fix(tv): play a film on after a quick trip to Home (#1323)
- fix(player): fill the Picture in Picture window on phones with a camera cutout (#1316)
- fix(player): stop the Next Up countdown when Auto-play is turned off (#1325)
- fix(tv): name the show and draw progress on launcher Continue Watching cards (#1317)
- fix(tv): open each tab on its own page after a For You menu pick (#1318)
- fix(tv): move Down from the password field to Sign in (#1334)
- fix(tv): let Back close dialogs on Android 15 and older (#1341)
- fix(tv): resume an audiobook from the newest place, not the page's (#1321)
- fix(audiobooks): offer Resume on a second listen of a finished book (#1327)
- fix(audiobooks): keep Next Chapter from jumping back in the last chapter (#1336)
- fix(detail): write out dates and list director and writers in phone Details (#1339)
- fix(audio): keep Atmos and commentary names in audio track lists (#1340)
- fix(detail): mark the shown episode, not the whole series, from the Watched button (#1322)
- fix(detail): show the series description on the phone series page (#1330)
- fix(pairing): approve a TV as another account without switching the phone to it (#1328)
- fix(phone): show whole posters instead of cropping their sides (#1344)
- fix(push): bring notifications back after the Android app is reinstalled (#1349)
- fix(player): start films with many subtitle tracks on slow TV boxes (#1373)
- fix(player): start remote films on the connections opened for them (#1375)
- fix(playback): stop Direct crashing 32-bit devices on Android 8 to 10 (#1401)
- fix(detail): move the phone series page to the next episode after playback (#1342)
- fix(tv): move focus to the nearest scheduled day in Calendar (#1411)
- chore(i18n): sync the translation catalog to 2026.12.22 (#1399)
- fix(detail): stop saying "No trailers found" on titles that have trailers (#1408)

### Admin console (from the new spec)

- Devices: a new list of accounts and their devices, with an optional
  summary that counts every device.

## 1.2.0-hevc (build 101) — 2026-12-22

Based on upstream `main` at `a2de852cc` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`740b713` (extra details in answers, no new actions).

### Upstream changes since the previous build

- fix(navigation): keep one person's tabs from the next person (#1315)

## 1.2.0-hevc (build 100) — 2026-12-22

Based on upstream `main` at `d3962e4fc` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`93cd71a` (wording only).

### Upstream changes since the previous build

- fix(tv): keep HD audio passthrough through a frame rate switch (#1314)
- feat(playback): make Silo Direct automatic and drop the Connection path setting (#1313)

## 1.2.0-hevc (build 99) — 2026-12-22

Based on upstream `main` at `da65c5dea` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`a59557e` (wording only).

### Upstream changes since the previous build

- feat(playback): use Silo Direct for video on Android and Android TV (#1292)
- fix(tv): ignore the pause a Fire TV Cube sends after a mode switch (#1312)

## 1.2.0-hevc (build 98) — 2026-12-21

Based on upstream `main` at `f91885807` (public version 1.2.0, tester build
`v1.2.0-beta.34`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`a12a0d6`.

### Upstream changes since the previous build

- fix(player): fit video around camera cutouts and above the fold (#1306)
- fix(subtitles): start on the film's subtitles, not a commentary track (#1305)
- fix(work): stop downloads and Watch Next sync failing on Android 11 and older (#1304)
- fix(player): pass the server's Content-Type to Media3 so AVI files keep their video (#1303)
- feat(player): add separate track menus and touch lock on Android phones and tablets (#1297)
- feat(detail): show missing and upcoming seasons in the season picker (#1207)
- feat(player): fit the Next Up buttons and say Exit Playback, as on Apple (#1046)

### Admin console (from the new spec)

- Look up catalog items, page through playback problems by day, add custom
  tags to items, change a collection's items in place, and ignore unmatched
  items.

The fork's Trailer button stays on movie, series and season pages, also on a
season the library has no episodes of (where Play is now hidden upstream).

## 1.2.0-hevc (build 97) — 2026-12-19

Based on upstream `main` at `ee5370fbe` (unchanged since build 96). Fork
changes (including Live TV) are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `7d485828`.

### Admin console (from the new spec)

- Media → Custom overlays: list, create, edit and delete your own poster
  overlays, and choose which titles get them.
- Media → Overlay images: list the uploaded overlay images.

## 1.2.0-hevc (build 96) — 2026-12-19

Based on upstream `main` at `ee5370fbe` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(tv): draw ASS subtitles over the whole video, not the title-safe area (#1012)
- ci: run the release-variant unit tests on pull requests (#1278)
- fix(cards): keep watch status and metadata readable on Android (#1288)
- fix(tv): fit card badges beside the watched check or episode count (#1287)

## 1.2.0-hevc (build 95) — 2026-12-18

Based on upstream `main` at `e4b8fda25` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(phone): match the iOS profile menu actions (#1286)

The fork's Admin entry stays in the phone profile menu for administrators.

## 1.2.0-hevc (build 94) — 2026-12-18

Based on upstream `main` at `974c4b477` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- feat(settings): adopt Theatre Glass settings across Phone, Tablet, and Android TV (#1270)
- docs: clarify who can submit bug fixes without a new issue (#1276)

### Where the fork's settings went in the new design

- HEVC Level Override: phone Settings → Playback → Decoder (unchanged);
  TV Settings → Playback → Advanced (next to Force HDR passthrough).
- Live TV: its own category on the TV settings rail, and a row on the phone
  (and tablet) settings overview.
- "Reset playback for this device" now keeps your HEVC Level Override, as it
  keeps upstream's other hardware settings.

## 1.2.0-hevc (build 93) — 2026-12-18

Based on upstream `main` at `550368a13` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- perf(phone): show Manage as soon as access is confirmed (#1268)
- feat(tv): bring Home actions to Recommended library rows (#1266)
- fix(detail): show the title when logo artwork fails (#1267)
- fix(phone): remove Manage from Home and library card menus (#1269)
- fix(phone): align the first row across tabs and clarify navigation (#1258)
- feat(phone): group Settings rows and clarify account controls (#1259)
- feat(phone): open compact menus and dialogs near the tap (#1260)
- feat(cast): keep phone and TV controls in sync through first frame (#1261)
- feat(phone): add collection, trailer and download actions to title menus (#1262)
- feat(phone): let viewers mark recommendations as not interested (#1265)
- feat(detail): resume the selected version locally or on TV (#1263)
- feat(phone): pull down to dismiss any detail page (#1264)
- fix(tv): focus the description only when text is cut off (#1272)

## 1.2.0-hevc (build 92) — 2026-12-17

Based on upstream `main` at `765358ac2` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(setup): explain when the entered address is Silo's Jellyfin API (#1256)

## 1.2.0-hevc (build 91) — 2026-12-17

Based on upstream `main` at `6e1a13ceb` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`c7bd80b2` (wording only).

### Upstream changes since the previous build

- feat(tv): put Audio, Subtitles and Playback beside the timeline (#1251)

The TV quick subtitle picker went away upstream; the fork's live AI subtitles
now hide the player's own subtitles only while their lines show, as before.

## 1.2.0-hevc (build 90) — 2026-12-17

Based on upstream `main` at `a64cfc5c0` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`ae2ac8ee` (wording only).

### Upstream changes since the previous build

- fix(detail): show localized season numbers on Android and Android TV (#1242)
- feat(detail): show missing and upcoming episodes in season rails (#1206)
- ci: build phone and TV release bundles in parallel (#1244)
- fix(playback): send a picked quality's own bitrate as its cap (#1208)
- feat(tv): show audiobook covers full size and framed in the hero (#968)
- fix(tv): ignore a media pause while HDMI settles after a mode switch (#1182)
- feat(navigation): move Libraries and For You to toolbar menus and simplify TV dropdowns (#1248)

## 1.2.0-hevc (build 89) — 2026-12-16

Based on upstream `main` at `52867a7e9` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes (including Live TV) are carried over. Signed
with the same key as build 46. The admin spec was refreshed from silo-server
`73ecb732` (wording only).

### Upstream changes since the previous build

- feat(player): measure four connections in Android's manual speed test (#1240)

## 1.2.0-hevc (build 88) — 2026-12-16

Based on upstream `main` at `18a329c7e` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### New in the fork: Live TV (IPTV) on phone and TV

- Add your own IPTV source in **Settings → Live TV**: an M3U playlist address
  (or a playlist file on phones) or an Xtream Codes login, plus optional
  XMLTV guide addresses. Sources belong to the Silo profile that adds them
  and stay on the device; nothing is sent to your Silo server.
- A **Live TV** tab appears once a profile has a source: a guide grid,
  channel lists with groups, Favorites, Recents, Recordings, and the
  provider's Movies and Series when it offers them.
- Live player: change channels with Up/Down or Channel ±, type a channel
  number, jump back to the last channel, an info banner and a mini guide.
  Catch-up channels let you watch past programmes and start the current one
  from the beginning.
- Watch two or four channels at once (multiview); the selected one plays
  sound.
- Record a programme or a whole series (new episodes only, any channel,
  keep the last N), and set reminders (a notification on phones, a pop-up on
  TV). Recordings run while Silo is open or in the background; a recording
  due while Silo is closed is marked missed.
- Hide, rename, renumber and re-map channels and groups; lock groups behind
  an IPTV PIN.
- Favourite channels on Home, and channels and programmes in search.
- First release: not yet tried with many providers or devices. Please report
  playlists, guides or remotes that don't work.

### Upstream changes since the previous build

- fix(tv): hand control back to the TV when Back leaves a phone-controlled title (#567)
- perf(player): read remote Direct Play files in parallel on Android (#1239)

## 1.2.0-hevc (build 87) — 2026-12-16

Based on upstream `main` at `090915d1b` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(push): register once more so older phones record their login session (#838)
- feat(notifications): drop removed notification toggles and show watchlist.available (#662)
- build(android): update runtime dependencies and Android build tooling (#1233)
- fix(tv): announce the on/off state of profile form switches (#1041)
- fix(playback): show Original Language for audio and drop the TV English fallback (#1217)
- feat(profiles): let a household manager block a profile from requests (#610)
- fix(home): save Home row order and visibility to the profile on the server (#664)
- fix(membership): refresh expiring tokens before Favorites and Watchlist changes (#1236)
- feat(metadata): manage matches, artwork and metadata on Android phones and tablets (#1235)
- test(tv): wait for library settings before checking box set search (#1237)
- ci: remove unused Linux runner routing (#1238)

## 1.2.0-hevc (build 86) — 2026-12-15

Based on upstream `main` at `f57f295cd` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `30dfaaaf` (wording
only).

### Upstream changes since the previous build

- fix(player): skip damaged Dolby Vision video without switching playback routes (#1229)

## 1.2.0-hevc (build 85) — 2026-12-15

Based on upstream `main` at `98df6383d` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `8e36c6bc`.

### Upstream changes since the previous build

- feat(watch-party): prepare the next episode on Android and Android TV (#1223)
- feat(profiles): load avatar choices from the server on Android and TV (#1225)
- revert: hold Android Sync setup and preserve saved servers (#1224)

### Admin console (from the new spec)

- Activity → AI subtitle jobs: see running and past AI subtitle jobs,
  what the server can do, and cancel a job.

## 1.2.0-hevc (build 84) — 2026-12-14

Based on upstream `main` at `aba4e0008` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `2af214e1`.

### Upstream changes since the previous build

- feat(sync): connect personal and shared devices on Android and Android TV (#1221)

### Admin console (from the new spec)

- Users: see and revoke each user's app keys and device pre-approvals,
  deny a pending app key, create a sign-in link (optionally emailed),
  review profile-set edits, and clear a profile's overrides.
- Sign-in: list the accounts at risk before turning off app keys or
  password sign-in.

## 1.2.0-hevc (build 83) — 2026-12-13 (afternoon)

Based on upstream `main` at `c415d61d2` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(remote): show TV names in the Android phone picker (#1216)

## 1.2.0-hevc (build 82) — 2026-12-13

Based on upstream `main` at `0d28ea222` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(player): decode Dolby audio to PCM on HDMI without bitstream support (#1212)

## 1.2.0-hevc (build 81) — 2026-12-13

Based on upstream `main` at `ba99870ef` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `61f6703e`.

### Upstream changes since the previous build

- feat(tv): add Direct HD Audio Passthrough for TrueHD and DTS-HD on HDMI (#1183)
- docs(agents): separate Android development and submission rules (#1209)

### Admin console (from the new spec)

- Refreshing an item's metadata can name the library to refresh it in, and
  a new library can be created with its metadata providers chosen up front.

## 1.2.0-hevc (build 80) — 2026-12-12

Based on upstream `main` at `86ea00922` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `54a6b450`.

### Upstream changes since the previous build

- feat(profiles): offer Silo farm avatars on Android and Android TV (#1204)
- fix(diagnostics): let child profiles report to their own Silo server (#1202)

### Admin console (from the new spec)

- New Playback Insights › Problems page: failed starts, heavy buffering and
  refused starts over a chosen range, grouped by client and device, with
  the sessions behind them.

## 1.2.0-hevc (build 79) — 2026-12-12

Based on upstream `main` at `83e28c8e4` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `78bc8dc1`.

### Upstream changes since the previous build

- feat(player): support connection_recovery_v1 headroom recovery and retest_after (#1192)

### Admin console (from the new spec)

- Libraries have a new setting to turn seek-preview (trickplay) generation
  on or off, now that the server can import existing `.trickplay` folders
  and `.bif` files. The trickplay pages show where each file's previews
  came from and how many are waiting for a preview file.

## 1.2.0-hevc (build 78) — 2026-12-11

Based on upstream `main` at `3d6faa0b4` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(player): clear subtitle search results when the episode changes (#1194)
- fix(playback): stop treating Android's reported decoder bitrate as a hard limit (#1193)
- fix(tv): use distinct mDNS instance names for SiloCast and pairing (#1190)
- chore(network): send a Silo User-Agent with the app version (#1189)

The decoder bitrate change works alongside the HEVC Level Override: the
override still raises the reported HEVC levels, and HEVC no longer reports a
bitrate ceiling that could force a transcode.

## 1.2.0-hevc (build 77) — 2026-12-10

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `57a91105`.

### Admin console (from the new spec)

- New Server › Node pairings (Mac) page: start adding a Mac as a transcode
  node (it gives a one-time Terminal command and pairing text), check
  whether the Mac has paired, and cancel an unfinished pairing.
- Nodes: each node can now have path mappings that translate server paths
  to the paths the node sees.

## 1.2.0-hevc (build 76) — 2026-12-08

Based on upstream `main` at `974ac543b` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- feat(subtitles): add separate SDR, HDR, and Dolby Vision subtitle brightness (#1174)

### Fork changes

- Live AI subtitles follow the new subtitle brightness too, so they dim the
  same way as regular subtitles on HDR and Dolby Vision video.

## 1.2.0-hevc (build 75) — 2026-12-08

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `7d7e0b0c`.

### Admin console (from the new spec)

- Users: a restricted profile can now be allowed whole server collections,
  which stay up to date as titles join them; new pages list, allow and
  remove them.
- Watch history import runs show how many ratings were imported (Plex and
  Jellyfin ratings now come across).

## 1.2.0-hevc (build 74) — 2026-12-07

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `6df59a66`.

### Admin console (from the new spec)

- Direct connections: the devices list can be searched and paged, shows the
  total and whether the direct connection engine is running, and the status
  page lists the addresses the server offers for direct connections.

## 1.2.0-hevc (build 73) — 2026-12-06

Based on upstream `main` at `c568e0df7` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over; the HEVC Level Override
still applies on every capability read, so upstream's new probe warm-up and
settings cache leave it working. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `835131fe`.

### Upstream changes since the previous build

- perf(player): warm startup probes, cache capabilities and settings, and cut first-frame buffer (#1135)

### Admin console (from the new spec)

- Reported issues show the title's poster, its media files (codecs,
  container, edition), folder paths and provider IDs, and the latest
  description.

## 1.2.0-hevc (build 72) — 2026-12-06

Based on upstream `main` at `ad1e17c33` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `580cc900`.

### Upstream changes since the previous build

- feat(detail): show a multi-episode file as one episode (#1098)

### Admin console (from the new spec)

- Users: administrators can now manage another account's profiles: their
  collections (including MDBList and TMDB imports), the titles and
  collections a profile is allowed, the profile's catalog and libraries,
  Home dismissals, navigation shortcuts, and the account's settings and
  plugin settings, including the effective value of each setting.

## 1.2.0-hevc (build 71) — 2026-12-05

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `cdf344f9`.

### Admin console (from the new spec)

- New Playback Insights › AI usage page: how many AI tokens (and seconds of
  audio) each AI feature and model used, over a chosen date range.
- Issue trackers: new options to send comments to the tracker and to show
  the tracker's messages, and each report shows whether it reached the
  tracker.

## 1.2.0-hevc (build 70) — 2026-12-04 (afternoon)

Based on upstream `main` at `ecd342310` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `94a3690f` (one new
field when saving Home row overrides).

### Upstream changes since the previous build

- refactor(playback): trust server edition and version order (#1133)
- fix(player): prevent direct passthrough seek stalls on Android TV (#1132)

## 1.2.0-hevc (build 69) — 2026-12-04

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `a55887d3`.

### Admin console (from the new spec)

- Plugins: a sign-in plugin can now map the groups people have at the
  sign-in provider to Silo access groups. New pages show and change the
  mapping, list the accounts it affects, and adopt existing accounts into it.
- Users: each user has an access-group management page showing which access
  group the provider's groups would give them, with an option to pin their
  current group so the mapping leaves it alone.

## 1.2.0-hevc (build 68) — 2026-12-03 (afternoon)

Based on upstream `main` at `b15d2be29` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(player): draw Arabic subtitle text in a face that follows Font family (#1129)

## 1.2.0-hevc (build 67) — 2026-12-03

Based on upstream `main` at `801955b20` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `e3047ba4` (small
additions to the direct-connections status only).

### Upstream changes since the previous build

- fix(home): open a single-library Home row's titles in that library (#1126)
- build(deps): bump addressable from 2.9.1 to 2.10.0 (#1123)

## 1.2.0-hevc (build 66) — 2026-12-02

Based on upstream `main` at `9a443da16` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `c7392418`.

### Upstream changes since the previous build

- fix(player): apply playback speed when audio is passthrough or tunneled (#1119)

### Admin console (from the new spec)

- New Media › Metadata curation page: lists the movies and series in your
  libraries with their metadata locks and missing artwork, filterable by
  library, type and search.
- Image uploads accept episode stills.

## 1.2.0-hevc (build 65) — 2026-12-01 (afternoon)

Based on upstream `main` at `cf81afafd` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- perf(library): smooth fast scrolling in the Library Browse grid (#1115)
- fix(tv): keep ASS subtitles readable while the player controls are up (#1116)

### Fork changes

- TV: live AI subtitles merged with upstream's new subtitle handling: player
  subtitles hide while the options panel, the quick subtitle picker, or live
  AI lines are on screen.

## 1.2.0-hevc (build 64) — 2026-12-01

Based on upstream `main` at `be26d2e2e` (public version 1.2.0, tester build
`v1.2.0-beta.33`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(home): show the series name on episode poster cards (#1055)
- feat(player): time the recap and credits skip pills like Skip Intro (#1045)
- fix(player): avoid video reloads during subtitle switches and sync adjustments (#1111)
- fix(libass): release AssHandler native resources and harden MKV font extraction (#1112)
- fix(playback): fix session renewal, replan cancellation, exit journaling, and mount attribution (#1113)
- fix(playback): stop spurious output_route_changed replans and remounts (#1109)
- fix(player): retry mid-body TLS/HTTP2 reload drops and preserve offline state on reset (#1108)
- fix(playback): harden DV7 stall recovery, supplemental framing, and per-mount video state (#1110)

## 1.2.0-hevc (build 63) — 2026-12-01

Based on upstream `main` at `1c287a679` (public version 1.2.0, tester build
`v1.2.0-beta.32`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(player): size TV 4K/DV buffer from runtime heap and plan bitrate (#1107)

## 1.2.0-hevc (build 62) — 2026-11-30

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `bc17dc05`.

### Admin console (from the new spec)

- New Activity › Reported issues: see the problems users report about a
  title (with the playback details they sent), reply to reporters, resolve,
  dismiss or reopen an issue, and forward it to an outside tracker.
- New Issue trackers and Issue reporting pages: connect a tracker, test the
  connection, and turn issue reporting on or off for the server.
- Items: read and change a series' episode order, and its custom season
  arrangement (season poster uploads stay in the web admin).
- Libraries show and accept an episode order provider.

## 1.2.0-hevc (build 61) — 2026-11-29

Based on upstream `main` at `cb588a39f` (public version 1.2.0, tester build
`v1.2.0-beta.32`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged.

### Upstream changes since the previous build

- fix(tv): return to the last focused hero action when moving up (#1099)

### Fork changes

- TV: the Trailer button takes part in that: moving up to the top row of a
  detail page returns to Trailer if you were on it last.

## 1.2.0-hevc (build 60) — 2026-11-29

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `fb6718e4`.

### Admin console (from the new spec)

- Collections: a new page lists the lists of the MDBList account behind the
  server's MDBList key, private lists included, so they can be synced as
  server collections.
- Direct connections: a new page shows which devices have a direct path to
  the server right now, with their addresses and ports.

## 1.2.0-hevc (build 59) — 2026-11-27

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `0a631fb9`.

### Admin console (from the new spec)

- New People › Sign-in page: before you turn off password sign-in, it lists
  the accounts that would lose their way in (grouped by e-mail match or admin
  link).
- Now Playing can show how much data each viewer's stream has sent (the
  "include egress" option, when the server supports it).
- System resources now show CPU use for the Silo process and FFmpeg.

## 1.2.0-hevc (build 58) — 2026-11-25 (afternoon)

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `cfc51c90`.

### Admin console (from the new spec)

- New Playback Insights › Library page: how much of each movie and TV
  library was played, titles nobody has started, plays by genre, decade and
  content rating, and how soon new titles get their first play. It can be
  filtered by date range, library, user and profile.

## 1.2.0-hevc (build 57) — 2026-11-25

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `3f7985e7`.

### Admin console (from the new spec)

- New Playback Insights pages: activity, bandwidth, devices, people, and
  titles (with a page per title), listed under Activity.
- Playback History is richer: a page for each session, more filters (series
  and more), and each entry shows the source and delivered codecs,
  resolution, bitrate, HDR, container and which server node handled it.

## 1.2.0-hevc (build 56) — 2026-11-24 (morning)

Based on upstream `main` at `b7c0412af` (public version 1.2.0, tester build
`v1.2.0-beta.32`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged apart from its source stamp.

### Upstream changes since the previous build

- feat(catalog): label sports episodes by air date (#1035)

## 1.2.0-hevc (build 55) — 2026-11-24

Based on upstream `main` at `137fca310` (public version 1.2.0, tester build
`v1.2.0-beta.32`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `bfc21bb4`.

### Upstream changes since the previous build

- fix(downloads): count an offline stop in the end credits as watched (#1038)

## 1.2.0-hevc (build 54) — 2026-11-23 (afternoon)

Based on upstream `main` at `56e23561a` (public version 1.2.0, tester build
`v1.2.0-beta.32`). Fork changes are carried over; on Android TV the AI
subtitle player code now sits next to upstream's new paused-too-long notice.
Signed with the same key as build 46. The admin spec was refreshed from
silo-server `dde5ed21`.

### Upstream changes since the previous build

- feat(player): say when playback stopped because it was paused too long (#1043)

## 1.2.0-hevc (build 53) — 2026-11-23

Based on upstream `main` at `bbbfdeeb5` (public version 1.2.0, tester build
`v1.2.0-beta.32`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged apart from its source stamp.

### Upstream changes since the previous build

- feat(playback): default cellular quality to Auto up to 10 Mbps and cap Data Saver at 2 Mbps (#1036)

## 1.2.0-hevc (build 52) — 2026-11-22 (morning)

Based on upstream `main` at `e8071640a` (public version 1.2.0, tester build
`v1.2.0-beta.32`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `c90e406d`.

### Admin console (from the new spec)

- Two new pages for direct connections: what the server supports and its
  current status (listeners, hosts and settings).

### Upstream changes since the previous build

- test(browse): serialize main thread and wait for seeded page in CatalogLetterIndexViewModelTest (#1031)
- fix(tv): list each embedded subtitle track once in the player menu (#1013)
- feat(detail): show the collections a movie or series is in on its page (#1007)
- fix(player): play an ASS pick that the server burns in on an HLS transcode (#1010)
- fix(player): time Up Next from the end of the file, not the credits marker (#994)
- fix(playback): report a slow link on a stall only with slow-transfer evidence (#1011)

## 1.2.0-hevc (build 51) — 2026-11-22

Based on upstream `main` at `9f5de3107` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec is unchanged apart from its source stamp.

### Upstream changes since the previous build

- chore(i18n): sync translations 2026.11.21-f78acfd (#1018)

## 1.2.0-hevc (build 50) — 2026-11-21 (morning)

No new upstream Android changes. Signed with the same key as build 46. The
admin spec was refreshed from silo-server `ae610da1`.

### Admin console (from the new spec)

- AI providers show which environment variable sets them.
- Task backlog samples show the series, season and episode, not only a title.
- Backup restore previews list home sections' missing collection items.

## 1.2.0-hevc (build 49) — 2026-11-21

Based on upstream `main` at `c6dfd52a6` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `0d649bd3`.

### Admin console (from the new spec)

- Media server nodes show whether the deployment manages them, and the
  request counts show whether requests are turned on.
- The server now serves request posters itself, but that address needs a
  signed-in image request, which the app's image loader doesn't send. The
  hand-built Requests screens keep loading posters from TMDB.

### Upstream changes since the previous build

- fix(tv): stop the hero backdrop banding on dark art (#1015)
- fix(pairing): make device sign-in approval copy device-neutral and remove legacy match-word footnotes (#1014)
  (this commit also ships translation catalogs for many more languages, which is why the APKs grew by about 4 MB)

## 1.2.0-hevc (build 48) — 2026-11-20 (morning)

Based on upstream `main` at `1b4732d90` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over. Signed with the same key as
build 46. The admin spec was refreshed from silo-server `975bbf4`.

### Added in this fork (admin console, from the new spec)

- Two new plugin pages: every plugin capability on the server, and plugin
  provisioning status. Plugins, their capabilities and their sign-in bindings
  show which settings the server's environment controls, and sign-in bindings
  show their callback mode and whether a callback is pending.

### Upstream changes since the previous build

- fix(home): refresh watch state when Android Home returns (#1009)

## 1.2.0-hevc (build 47) — 2026-11-20

Based on upstream `main` at `61a4bf1ea` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over. Signed with the same key as
build 46, so it installs over it. The admin spec was refreshed from silo-server
`f42b932`.

### Fixed in this fork

- **Admin Dashboard keeps showing series and episode names.** The server
  renamed the series field of a playing session and dropped the separate
  episode name, so the Dashboard now reads the new names. Without this, a
  series episode would show only its episode title under "Now playing".

### Added in this fork (admin console, from the new spec)

- Catalog items carry a poster, downloads show the client IP address that
  created and last used them, playback sessions and history show the subtitle
  in use, and history reports where playback ended.

### Upstream changes since the previous build

- fix(diagnostics): record Media3 player and load error codes (#635)
- fix(player): hide subtitle search when the server has no provider (#608)
- fix(tv): open top bar menus on Down every time, and sooner (#970)
- docs: send siloserver.org docs changes to a docs issue (#1008)

## 1.2.0-hevc (build 46) — 2026-11-19

Based on upstream `main` at `e15879514` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over. The admin spec is unchanged
apart from its source stamp.

### Upstream changes since the previous build

- fix(detail): open the standard edition before comparing quality (#996)
- fix(player): renew direct play retries after sustained progress (#993)
- feat(home): show rows of collections on Home and library pages (#979)
- feat(navigation): collapse the phone bottom bar on scroll like iOS (#977)
- feat(audiobooks): match the iOS and tvOS detail and player screens (#975)
- feat(audiobooks): keep audiobooks playing behind a mini player on phones (#976)
- feat(libraries): switch library pages from a dock above the nav bar on phones (#973)
- fix(cards): show audiobook covers square on phone cards (#974)
- fix(playback): advertise PCM so WAV audiobooks can play (#707)
- fix(audiobooks): send offline listening on downloaded books to the server (#961)
- feat(detail): open detail pages from the tapped card on phone and TV (#971)
- fix(browse): drop the capsule behind the A–Z rail while dragging (#964)
- fix(profiles): show long profile names in full on Who's watching (#965)

## 1.2.0-hevc (build 45) — 2026-11-19

No new upstream Android changes. The admin spec was refreshed from
silo-server `663882f1`.

### Added in this fork

- **Admin console shows settings set by environment variables.** Media server
  nodes list the settings their own environment controls (the server refuses
  changes to those), and protected settings name the environment variable
  that sets each one.
- **Plugin tasks show their default schedule.** Scheduled-task plugins show
  the schedule their manifest declares, and a plugin task binding's trigger
  now takes an interval, daily, weekly or startup schedule.

## 1.2.0-hevc (build 44) — 2026-11-18

No new upstream Android changes. The admin spec was refreshed from
silo-server `651e55a3`.

### Added in this fork

- **Admin catalog items can show file paths.** The catalog items list in the
  admin console has a new "include file paths" option. When it is on, each
  version shows its file's path as the server stores it. Login sessions,
  unscoped keys and keys with `admin:catalog:paths` can use it.

## 1.2.0-hevc (build 43) — 2026-11-17 (afternoon)

No new upstream Android changes. The admin spec was refreshed from
silo-server `13dec5cc`: connection check results in admin settings now carry a
translation key, and ratings are documented as 1 to 10. The admin console
still shows the server's English check message. No hand-built screen changed.

## 1.2.0-hevc (build 42) — 2026-11-17

No new upstream Android changes. The admin spec was refreshed from
silo-server `217ff25a`. The admin console's generic screens now show API keys'
profile and audience, and collection counts and collections in section
previews. No hand-built screen changed.

## 1.2.0-hevc (build 41) — 2026-11-16

Based on upstream `main` at `40d34e6d9` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over. Upstream's Google TV voice
search now shares the fork's single microphone permission entry, and removing
cards from a Continue Watching or Continue Listening full page still works with
upstream's new Continue Listening page on TV. The admin spec was refreshed from
silo-server `699f84ec` (node keys and source access, book authors).

### Upstream changes since the previous build

- fix(tv): show the server's resume point once the player's stop lands (#955)
- fix(requests): close request screens whenever the server turns requests off (#855)
- fix(progress): send download progress to the server and stop stale local resume (#847)
- fix(tv): re-read the episode rail after the player's stop lands (#954)
- fix(tv): open the Continue Listening row's full page instead of a missing section (#953)
- chore(i18n): sync translations 2026.11.15-0ba1666 (#952)
- fix(home): drop Explore all from a Continue Watching row that shows its whole list (#908)
- fix(player): stack subtitles that are on screen at the same time (#862)
- feat(i18n): ship 13 more languages from translations 2026.11.15-8dbdfe4 (#950)
- fix(cast): stop the phone app crashing when Remote Control and local playback overlap (#949)
- fix(cast): name the connected TV on Play and in the Remote menu on phones (#947)
- fix(tv): fill the search field from voice on Google TV with Android 12+ (#945)
- feat(i18n): ship Dutch from translations 2026.11.15-277265f (#943)

## 1.2.0-hevc (build 40) — 2026-11-15 (evening)

No new upstream Android changes. The admin spec was refreshed from
silo-server `c9ce328b`.

### Added in this fork

- **Admin Dashboard shows why a stream is transcoded.** Each session under
  Now playing now lists the server's reasons in plain words, such as "video
  codec not supported", "not enough bandwidth" or "subtitles burned in", on
  phone and TV. Direct-played streams show no reason.

## 1.2.0-hevc (build 39) — 2026-11-15 (afternoon sync)

Based on upstream `main` at `c1371178b` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over; on Android TV the Trailer
button keeps its place next to Play while Show Series Info moves into the
More menu. The admin spec was refreshed from silo-server `e12193d6`.

### Upstream changes since the previous build

- fix(tv): keep Show Series Info on the series after returning to a season page (#938)
- fix(tv): keep Show Series Info on the series after an entry episode (#937)
- fix(tv): keep Play off for the previous season while a new season loads (#936)
- feat(tv): move Show to the series More menu as Show Series Info (#932)
- fix(player): mark every marker occurrence above the played fill on phone and TV (#934)
- fix(player): mark every credits range on the phone and TV seek bars (#933)
- fix(catalog): keep the Specials chip in view and label season zero Specials (#931)
- fix(catalog): list Specials first as season zero (#929)
- fix(tv): let Left and Right seek while a skip pill has focus (#928)

## 1.2.0-hevc (build 38) — 2026-11-15

Based on upstream `main` at `73e55b96b` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over. The admin spec was
refreshed from silo-server `2cc78e4c`; the admin console's Tasks screen now
shows when a running task started.

### Upstream changes since the previous build

- fix(auth): let an invitee retry an invitation claim the server refused (#923)
- fix(auth): send the invitation token in the request body (#920)
- fix(i18n): group thousands in collection, Browse and person counts (#916)
- feat(browse): match the web client's sort options on phone and TV (#843)
- build: take the Compose Gradle plugin from Maven Central only (#918)

## 1.2.0-hevc (build 37) — 2026-11-14 (afternoon sync)

Based on upstream `main` at `cc4fd6662` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over; the admin spec is unchanged.

### Upstream changes since the previous build

- fix(overlays): scale card badges with text size and poster size (#912)

## 1.2.0-hevc (build 36) — 2026-11-14

Based on upstream `main` at `4686d6dd8` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over. The admin console's spec
was refreshed from silo-server `4448e401`: the plugin list now shows each
plugin's signature (source, state and when it was verified).

### Upstream changes since the previous build

- fix(detail): use a several-videos icon for the Version selector (#905)
- fix(tv): let the keyboard Space bar pause and resume playback (#844)
- feat(android): make watch-progress bars visible on bright artwork (#902)
- build(deps): bump addressable from 2.9.0 to 2.9.1 (#904)
- feat(detail): keep Version Auto inside the chosen edition on phone and TV (#899)
- docs: require parity issues in the other Silo clients (#897)
- ci: check translations without a silo-translations token (#895)
- ci: require evidence on every pull request and close contributors' drafts (#894)

## 1.2.0-hevc (build 35) — 2026-11-13

### Added in this fork

- **Remove from Continue Watching on the full row page.** Opening the
  Continue Watching (or Next Up) row's "Explore all" page now lets you
  remove a title from its card menu, on phone and TV, just like on the Home
  row. The title leaves the page straight away and is gone from Home when
  you go back.

## 1.2.0-hevc (build 34) — 2026-11-12 (review fixes)

Fixes from a full code review of the fork's own features. Based on the same
upstream code as build 33.

### Admin console

- Every change now asks before it is sent. Before, one OK press on the TV
  could start a backup restore, merge items or rotate a secret.
- Clearing a field now really clears it on the server (for example removing
  a profile PIN or rating limit), instead of reporting success and changing
  nothing.
- "Someone else changed this record" errors can be recovered from with
  "Reload current values", and eight settings that always failed with that
  error can be saved now.
- Passwords, tokens and API keys are hidden while you type them (the phone
  has a show/hide button).
- Lists keep their place when you go back, "load more" no longer mixes in
  pages from an old filter, polling stops while the app is in the
  background, and the Admin menu item no longer gets stuck hidden after a
  network blip.
- Item actions find the right item more often, list filters with several
  values work, and download-only server operations are no longer offered.

### AI subtitles

- Choosing another subtitle track, or Off, now hides the live AI lines.
  The finished AI track still appears in the list without replacing your
  choice.
- Languages the app's short list doesn't name (Norwegian, Catalan, Serbian,
  Cantonese, Brazilian Portuguese and others) are translated again instead
  of only being transcribed.
- Live lines follow your subtitle size, colour and position settings, show
  without stray formatting tags, and no longer hide the regular subtitles
  between lines.
- A retried request can no longer start a second AI job for the same
  subtitles, and a cancelled job's late lines no longer come back.

### HEVC Level Override

- The setting shows what your decoder reports and only offers higher levels.
  It no longer changes software decoders or decoders with no level limit.

### Trailers and TV

- The in-app trailer player hands off to the YouTube app at once when
  YouTube can't load, no longer opens YouTube while the app is in the
  background, lets the screen sleep while paused, and ignores remote presses
  until the player is ready. The TV Trailer button follows the app language.
- The TV asks for the microphone once per install instead of every launch.

## 1.2.0-hevc (build 33) — 2026-11-12

Based on upstream `main` at `e8c10f1db` (public version 1.2.0, tester build
`v1.2.0-beta.31`). Fork changes are carried over. The admin spec was
refreshed from silo-server `0b579aa6` (the catalog capabilities now report
whether item metadata can be reset).

### Upstream changes since the previous build

- fix(player): keep the end time moving while paused and add it to phones (#875)
- feat(browse): jump to a letter in title-ordered library grids on phone and tablet (#888)
- fix(tv): reset the still-watching count when the viewer pauses or seeks (#876)

## 1.2.0-hevc (build 32) — 2026-11-12 (live subtitles on phone)

### Added in this fork

- **The phone shows AI subtitles while they're being made.** Like the TV,
  the phone now draws the lines the server streams while an AI translation
  or transcription runs, starting at your position, and switches to the
  finished subtitle track when it's ready. The AI sheet closes on its own
  when the first lines arrive.

### Fixed in this fork

- **Transcribing no longer translates by mistake.** When an audio track had
  no language tag, Transcribe always ran "transcribe and translate", even
  English to English: it said "Transcribing & translating", used extra AI
  quota and took longer to show the first lines. Untagged audio is now
  transcribed directly, with the chosen language as a hint. Audio tagged with
  a different language than the one you pick is still translated.
- While waiting for the first lines, the overlay says "Transcribing…" for a
  transcription instead of "Translating subtitles…".

## 1.2.0-hevc (build 31, rebuilt) — 2026-11-12

Based on upstream `main` at `c2ad874cd`. No new public upstream build, so
the version is unchanged. Fork changes are carried over; the admin spec was
refreshed from silo-server `aa827602` (help text only).

### Upstream changes since the previous build

- fix(tv): start the embedded subtitle mount deadline on the new mount's tracks (#879)

## 1.2.0-hevc (build 31) — 2026-11-11

Based on upstream `main` at `84ea05a6b`, five commits past the public
tester build `v1.2.0-beta.31` (the translation release). Fork changes, including the Admin item in both
profile menus, are carried over. The admin spec was refreshed from
silo-server `4a9e527a`.

### Upstream changes since the previous build

- fix(tv): match the Apple TV profile menu's header line, Sign Out colour and divider (#883)
- feat(profiles): offer Switch Profile or Add Profile by profile count (#881)
- feat(accounts): open Change Account at launch when several accounts are saved (#880)
- feat(overlays): match the web's poster overlay layout on phone and TV (#882)
- docs(agents): tell contributor agents to treat the code as someone else's (#878)

## 1.0.0-hevc (build 30, rebuilt) — 2026-11-10

Based on upstream `main` at `09f43a215`. No new public upstream build, so
the version is unchanged. Fork changes are carried over; the admin spec was
refreshed from silo-server `30a6abd1` (help text only).

### Upstream changes since the previous build

- fix(i18n): keep Android TV text beside its labels and digits consistent in Arabic (#874)
- fix(i18n): fix layouts and gaps found in translation QA (#873)
- feat(i18n): format dates, numbers and durations in the app language (#872)
- feat(i18n): translate text built in the shared module (#871)
- feat(i18n): offer pseudo-locales in the debug App language picker (#870)
- feat(i18n): translate settings, playback, browse, account and shell screens (#869)
- feat(i18n): apply the profile's app language and ship the translation catalog (#868)

### Fork changes in this build

- The phone's Trailer button now uses the app's translated "Trailer" label.
  The admin console and the HEVC Level Override text are still English only.

## 1.0.0-hevc (build 30, rebuilt) — 2026-11-09 (afternoon sync)

Based on upstream `main` at `075e37d6a`. No new public upstream build, so
the version is unchanged.

### Upstream changes since the previous build

- ci: move feature requests to Discussions and close out-of-policy pull requests (#866)

### Fork changes in this build

- Admin console updated to silo-server `7695787c`: the plugin list now
  shows why a plugin update failed, and some field descriptions were
  reworded. The hand-built screens needed no changes.

## 1.0.0-hevc (build 30) — 2026-11-09

Based on upstream `v1.0.0-beta.30` (`58d9aac6e`). Fork changes, including the
admin console, are carried over. The admin spec was checked against
silo-server `67d0936` and needed no changes.

### Upstream changes since the previous build

- fix(playback): keep loading when a Dolby Vision start stalls on passthrough audio (#861)
- fix(tv): restore Google voice search on Android 11 (#860)

### Fork changes in this build

- The TV app asks for the microphone once for both upstream's Android 11
  voice search and the fork's keyboard voice typing, on every Android
  version.

## 1.0.0-hevc (build 29, rebuilt) — 2026-11-08 (admin console)

### Added in this fork

- **Admin console on phone and TV.** Administrator accounts now have an
  **Admin** item in the profile menu with the controls the Silo website
  offers admins. It opens on shortcuts (now playing, pending requests,
  scheduled tasks, library scan, libraries, server stats and status, logs,
  users) and four groups: Activity & requests, People & access, Media &
  libraries, and Server setup. Together they reach all 471 admin operations
  the server documents. Lists page through results; each item shows its
  details and what you can do to it (approve, run, edit, delete). Edits
  start from the current values, and anything that deletes, resets or
  restarts asks first. The server accepts admin changes only from the
  account's main profile, so the console asks you to switch if you're on
  another one.
- **Hand-built admin screens for the daily jobs**, on phone and TV:
  - **Dashboard:** server health and uptime, errors and warnings in the
    last day, a restart button, library numbers, CPU, memory, GPU and disk
    use, and everyone watching right now, with direct play or transcode
    details. Pause, resume, message or stop anyone's playback.
  - **Requests:** needs approval, in progress, failed and done, with counts
    and posters. Approve, decline with a reason, retry a failure, or cancel.
  - **Tasks and scans:** scan every library or one, cancel running scans,
    and run or cancel any scheduled task, with live progress.
  - **Logs:** the server log by level with search, and the admin audit
    trail.
  These screens are checked against the server's admin API at every sync, so
  they're updated when the server changes.

## 1.0.0-hevc (build 29, rebuilt) — 2026-11-08

Based on upstream `main` at `93de7e0c4`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- perf(tv): cut startup and marquee fade jank on Android TV (#853)
- fix(tv): open the series episode rail on the next-up episode (#851)
- fix(tv): show Play, not Resume, after a title is marked watched (#845)
- fix(tv): keep the TV layout left to right in right-to-left languages (#833)
- fix(tv): draw the top-bar Silo wordmark as a vector (#849)
- test(tv): match the episode rail guard to its new centering effect (#852)

## 1.0.0-hevc (build 29, rebuilt) — 2026-11-07 (live AI subtitles)

### Added in this fork

- **TV shows AI subtitles while they're being made.** An AI translation or
  transcription takes several minutes to finish, and the TV used to show
  nothing until the whole file was done, while the web player showed lines
  within seconds. The server already streams the translated lines to the
  player as it works, starting at the viewer's position; the Android app
  ignored them. The TV player now draws those lines over the picture as they
  arrive (showing "Translating subtitles…" until the first ones come), then
  switches to the finished subtitle track when it's ready. The phone app
  doesn't have this yet.

## 1.0.0-hevc (build 29, rebuilt) — 2026-11-06 (afternoon sync)

Based on upstream `main` at `f13a2652a`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(phone): stop sort and filter pills looking switched on (#835)
- fix(phone): tell TalkBack which For You list pill is chosen (#834)

## 1.0.0-hevc (build 29, rebuilt) — 2026-11-06 (morning sync)

Based on upstream `main` at `ee178d887`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged. Upstream
brought back an on-screen voice search button on TV (#830), which uses the
system speech recognizer and needs no permission; the fork's microphone
request stays for keyboards whose own mic key needs it.

### Upstream changes since the previous build

- feat(tv): bring back the voice search button on Android TV search (#830)
- feat(requests): let users remove their own failed requests (#792)
- fix(membership): show a dismissable dialog when an offline change isn't confirmed (#827)
- fix(detail): show "Translating description…" for the shown episode on series pages (#822)
- fix(phone): show which For You list is chosen in the pill row (#829)
- fix(tv): close the audiobook Speed panel with Back (#705)

## 1.0.0-hevc (build 29, rebuilt) — 2026-11-06

Based on upstream `main` at `e9861fa66`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(audiobook): start a fresh session when the server expired the old one (#708)

## 1.0.0-hevc (build 29, rebuilt) — 2026-11-05 (afternoon sync)

Based on upstream `main` at `fee491916`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(phone): give every tab the same header and first-row position (#815)
- fix(tv): return focus to a Continue Watching show after its episode advances (#814)

## 1.0.0-hevc (build 29, rebuilt) — 2026-11-05 (morning sync)

Based on upstream `main` at `670f5ba0a`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- feat(pairing): sign an Android TV in to several servers and accounts from a phone (#810)
- feat(overlays): draw the combined resolution, HDR and audio poster badge (#816)
- fix(tv): stop Home flashing the text title before its logo (#813)
- fix(phone): move the cast bar beside the minimized Home control (#811)

## 1.0.0-hevc (build 29, rebuilt) — 2026-11-05 (microphone)

### Added in this fork

- **TV asks for microphone access for voice typing in Search.** The search
  box's voice input comes from the on-screen keyboard's mic key, and some
  Android TV keyboards only listen when the app holding the text field has
  microphone access. Silo didn't declare it, so the mic key did nothing. The
  TV app now declares the microphone (optional hardware, so TVs without one
  can still install it) and asks once the first time you open Search. If you
  said no, turn it on under Android Settings → Apps → Silo → Permissions.

## 1.0.0-hevc (build 29) — 2026-11-05

Based on upstream `main` at `d65b27cec`, after the public 1.0.0 build 29
(`v1.0.0-beta.29`). Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(playback): allow audio passthrough on Android 9 and older HDMI devices (#778)
- fix(tv): move the series page to the next episode after you finish one (#802)
- fix(tv): make the remote's Stop key leave the player (#809)
- refactor(phone): show Watchlist, Favorites and History in the library grid (#808)
- test(tv): wait for view model work to stop before resetting Main (#806)

## 1.0.0-hevc (build 28, rebuilt) — 2026-11-04 (afternoon sync)

Based on upstream `main` at `623bb3513`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged; the HEVC
Level Override now follows upstream's per-account settings files like every
other local playback setting.

### Upstream changes since the previous build

- feat(accounts): sign in to more than one account per server (#795)
- fix(tv): keep focus on a Continue Watching card when its next episode replaces it (#803)
- fix(tv): keep the marquee detail line whole while it fades (#805)

## 1.0.0-hevc (build 28, rebuilt) — 2026-11-04

Based on upstream `main` at `64ae5f08c`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- feat(calendar): show DIGITAL and PHYSICAL badges on movie releases (#722)
- feat(tv): add a clear button to the search field (#798)

## 1.0.0-hevc (build 28, rebuilt) — 2026-11-03 (afternoon sync)

Based on upstream `main` at `6f3e36820`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(box-sets): stop grouping box sets in library grids (#796)

## 1.0.0-hevc (build 28, rebuilt) — 2026-11-03

Based on upstream `main` at `65664d7ce`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(auth): let an account with a temporary password choose its own (#790)

## 1.0.0-hevc (build 28, rebuilt) — 2026-11-02 (afternoon sync)

Based on upstream `main` at `7e4580db1`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(player): show the audio output the sink chose, not the plan's guess (#789)
- fix(tv): drop Watchlist and Favorites from the profile menu (#786)
- test(tv): hold the replan answer until the subtitle switch mounts (#788)

## 1.0.0-hevc (build 28, rebuilt) — 2026-11-02 (morning sync)

Based on upstream `main` at `4c0a2178c`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(tv): move Requests from the top bar to the profile menu (#782)

## 1.0.0-hevc (build 28, rebuilt) — 2026-11-02

Based on upstream `main` at `51d4f9013`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- feat(box-sets): browse, open and search movie box sets (#646)
- feat(playback): draw embedded subtitles from the stream and switch them without a remount (#770)
- fix(player): don't offer or auto-pick subtitles the server can't show (#776)
- fix(tv): outline focused cards in white with a small lift, as on tvOS (#781)
- fix(tv): read only the Watch Next rows instead of all of Home (#775)

## 1.0.0-hevc (build 28, rebuilt) — 2026-11-01 (morning sync)

Based on upstream `main` at `864cd1d6f`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(search): stop listing in-library titles under Available to request (#773)

## 1.0.0-hevc (build 28, rebuilt) — 2026-11-01

Based on upstream `main` at `77e316ff5`. No new public upstream build, so
the version is unchanged. Upstream now trusts the same Gradle Plugin Portal
marker POMs the fork patched (#757), so the fork's build fix is retired.
The other fork changes are carried over unchanged.

### Upstream changes since the previous build

- feat(tv): tell nearby phones a TV is signing in, in release builds too (#747)
- fix(tv): ask to open a profile automatically the way Apple TV does (#762)
- fix(tv): let Sign Out keep or remove the server, as on Apple TV (#764)
- fix(tv): give the server address screen Apple TV's Advanced options and errors (#758)
- fix(tv): match Apple TV's sign-in states for new, declined and wrong-password (#754)
- fix(tv): forget a server the TV never signed in to when you change server (#759)
- fix(tv): outline the username field when the username is missing (#760)
- fix(tv): say "Could not reach a Silo server" when the address answers an HTTP error with no message (#771)
- fix(tv): name the TV by its device name when it asks to sign in (#746)
- fix(tv): word the phone setup panel like Apple TV's (#761)
- fix(tv): withdraw the sign-in request when a phone abandons setup (#752)
- fix(tv): drop a silent phone after three minutes of phone setup (#748)
- fix(pairing): stop the phone approving a TV that cancelled sign-in (#749)
- fix(pairing): word phone setup failures for people, not the server (#753)
- fix(pairing): say "tablet" on the TV setup card on a tablet (#755)
- fix(player): offer skip for every marker occurrence (#694)
- build: trust the Gradle Plugin Portal's own plugin marker POMs (#757)
- docs(license): add a platform library exception to the AGPL (#772)

## 1.0.0-hevc (build 28, rebuilt) — 2026-10-31

Based on upstream `main` at `76dee90ad`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(tv): keep subtitles off when Auto or Off resolves to none at start (#745)
- feat(detail): let Back leave a More Like This chain in two steps (#737)

## 1.0.0-hevc (build 28) — 2026-10-30

Based on upstream `main` at `8fff98ba3`, after the public 1.0.0 build 28
(`v1.0.0-beta.28`). Fork changes are carried over. Upstream's AI subtitle
session change (#726) and the fork's 60-second retry for uncertain
translation requests touched the same code; both are kept.

### Upstream changes since the previous build

- fix(player): attach AI subtitle jobs to the playback session (#726)
- fix(player): show the AI translate menu as a corner card in landscape (#728)
- fix(player): wait 30 seconds before following a network change mid-playback (#729)
- fix(tv): keep focus reachable after scrolling Search results (#736)
- docs: make the beta Downloader codes the default until a store release (#724)

## 1.0.0-hevc (build 27, rebuilt) — 2026-10-29

Based on upstream `main` at `3cecc7a66`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- fix(tv): start Up Next episodes at 0:00 instead of the previous episode's position (#718)
- fix(tv): run a phone's handoff at the TV's own server address (#716)
- fix(tv): advertise the server's identity on TVs not paired from a phone (#717)

## 1.0.0-hevc (build 27, rebuilt) — 2026-10-28 (evening sync)

Based on upstream `main` at `bda6cbdd7`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- feat(sections): cap Home and library rows at 20 cards and open each row as a full page (#688)
- fix(tv): keep match-content output at or above the video's resolution (#713)
- fix(catalog): build boolean filter rules as JSON booleans (#703)
- fix(tv): let the D-pad leave the filter value search field (#704)
- fix(tv): say when marking a card watched fails (#706)

## 1.0.0-hevc (build 27, rebuilt) — 2026-10-28 (afternoon sync)

Based on upstream `main` at `4d489a823`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the previous build

- feat(requests): show the server's Discover rows with See all pages (#709)
- feat(artwork): draw episode heroes from the series backdrop (#711)

## 1.0.0-hevc (build 27, rebuilt) — 2026-10-28 (review fixes)

Fixes from a code review of the fork's changes. No upstream changes.

- **Trailer player:** if YouTube reports an error after a trailer has
  started, the player now closes instead of opening the YouTube app (which
  brought back its profile picker). The start-up allowance now counts from
  when the player page loads (20 seconds, with a 45-second backstop), so slow
  connections no longer get sent to the YouTube app. A trailer paused by an
  interruption (notification shade, multi-window) resumes when you return.
- **HEVC Level Override:** the setting keeps working after a failed settings
  read instead of freezing at its last value until the app restarts. Level
  labels no longer change digits in some languages.
- **Phone:** when a title can be downloaded and has a More menu, the Trailer
  button moves into More ("Play Trailer") so the button row isn't crowded.
- **Docs:** the TV setting is under Settings → Playback → Streaming, not
  Settings → Streaming.
- **AI subtitles (fixes to upstream code, found in a code review):**
  - TV "From audio" now transcribes the audio track you pick. When the
    server remuxed or converted the video, the TV always sent the first audio
    track, so a dubbed track was transcribed in the original language.
  - A brief network drop while starting a translation no longer blocks that
    translation until the app restarts. You can retry after a minute; the
    server reuses the job if it had already started.
  - On TV, if the "subtitle ready" live update is missed, Silo refreshes the
    subtitle list after a few seconds, so a finished translation shows up.
  - Phone no longer runs an extra English → English translation (using AI
    credit) when the audio is tagged "eng" and the target is English.

## 1.0.0-hevc (build 27, rebuilt) — 2026-10-28

Based on upstream `main` at `548617cf6`. No new public upstream build, so
the version is unchanged. Fork changes are carried over unchanged.

### Upstream changes since the 2026-10-27 build

- fix(catalog): send boolean filter values as JSON booleans (#702)

## 1.0.0-hevc (build 27, rebuilt) — 2026-10-27

Based on upstream `main` at `e9c410096`, 4 commits after the public 1.0.0
build 27. Upstream hasn't tagged a new public build, so the version is
unchanged. Fork changes are carried over unchanged.

### Upstream changes since the 2026-10-26 build

- feat(player): show the server's seek-bar previews while scrubbing (#695)
- fix(player): show one centered loading spinner on phone and TV (#696)
- feat(settings): retire the media card caption choice (#700)
- docs(calendar): update the badge label comments (#698)

## 1.0.0-hevc (build 27) — 2026-10-26

Based on upstream `main` at `3627b86c2`, the public 1.0.0 build 27
(`v1.0.0-beta.27`). All fork changes from build 26 below are carried over.

### Changed in this fork

- The Trailer button now uses a screen-with-play icon. It used the same film
  icon as the TV Version selector.

### Upstream changes since build 26

- feat(silocast): control a Roku from the Android phone (#686)
- feat(pairing): sign in a Roku from the Android phone (#685)
- feat(player): remember audio and subtitle choices for the whole series (#680)
- fix(silocast): drop Connect by Address from the remote picker (#687)
- fix(player): adopt a quality change that moves to a version without subtitles (#684)
- test(pairing): hold the connect open in the abandoned-connect test (#690)

## 1.0.0-hevc (build 26) — 2026-10-24

Based on upstream `main` at `51e480a4`, 23 commits after the public
1.0.0 build (`v1.0.0-beta.26`).

### Added in this fork

- **HEVC Level Override** (phone and TV). Silo used to transcode files tagged
  with a higher HEVC level than the decoder advertises, such as HEVC Main 10
  level 6.2 on an NVIDIA Shield, which reports level 5.1, even when the
  decoder plays them fine. The new setting reports a chosen level (Auto, 5.0,
  5.1, 5.2, 6.0, 6.1 or 6.2) to the server so those files direct play, like
  Plex's "ignore level" option. Files that truly exceed the decoder may
  stutter or fail.
  - TV: Settings → Playback → Streaming → HEVC Level Override.
  - Phone: Settings → Playback → Decoder → HEVC Level Override.
  - Stored per profile on the device. Default is Auto, which reports what
    the decoder reports.
- **YouTube trailers play inside Silo** (phone and TV, added in the
  2026-10-25 rebuild). Handing a trailer to the YouTube app could leave you
  on YouTube's "Who's watching?" profile picker, so the trailer never
  played. Trailers now open in a full-screen player that uses YouTube's
  embedded player, which needs no account.
  - Remote: OK / Play-Pause toggles, Left / Right seek 10 seconds, Back
    closes. The player closes itself when the trailer ends.
  - If the trailer's owner blocks embedding, the video is unavailable, or the
    player doesn't start within 15 seconds, Silo hands the trailer to the
    YouTube app as before.
  - YouTube may show its own ads in the embedded player.
- **Trailer button next to Play** (phone and TV, added in the 2026-10-25
  rebuild). Movie and series detail pages get a Trailer button that plays
  the main trailer without scrolling to the "Trailers & More" rail. It
  prefers a local trailer, then a YouTube trailer, then a teaser, and is
  hidden when the item has none.
  - TV: in the action row, after Play / Start Over.
  - Phone: first in the row of round buttons under Play.
- **Build fix:** the Gradle Plugin Portal now serves different bytes for four
  Kotlin/Compose plugin marker POMs, which broke dependency verification on a
  clean machine. The new hashes are trusted alongside the old ones. Each
  marker only points to the matching JetBrains plugin artifact, which is
  still verified.

### Upstream changes since public 1.0.0 (build 26)

- feat(themes): play local theme music on detail pages (#678)
- feat(playback): lower Auto quality when playback keeps buffering, and test connection speed (#636)
- feat(tv): send the playing title's poster and synopsis in remote state (#660)
- feat(tv): keep several Remote Control controllers connected to one TV (#653)
- feat(cast): let the phone share a TV with other controllers and ask before replacing (#652)
- feat(detail): show extra thumbnails in the trailers rail (#641)
- feat(detail): list local extras before YouTube videos (#640)
- feat(episodes): give every episode card the iPhone caption (#644)
- fix(push): stop pushes from a removed server on Android (#657)
- fix(watch-party): cap the in-place seek lead at the host band (#618)
- fix(tv): send YouTube trailers to the TV app's watch page link (#600)
- fix(tv): refresh For You when the tab is shown again (#676)
- fix(pairing): let a phone set up an Android TV on a plain-HTTP server (#666)
- fix(downloads): keep a download going after the app is force-stopped (#675)
- fix(downloads): delete downloads an administrator revoked (#673)
- fix(pairing): keep the TV's pairing key after an iPhone connects (#665)
- fix(tv): show the sign-in code in large digits without boxes (#656)
- fix(tv): grant a handoff only for the profile it prepared (#655)
- fix(player): check the quality row the server says the plan delivers (#649)
- fix(tv): show air dates on the stored day in every time zone (#639)
- fix(home): let phones remove Next Up cards from Home (#632)
- test(cast): add adb hooks to inspect and inject Remote Control targets (#651)
- docs: let projects that work with Silo use the logo and icon (#672)
