package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.components.MediaRowHeader
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.IptvProgrammeHit
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvReminder
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.remind.IptvReminderEvents
import org.siloserver.silo.common.iptv.ui.IptvGuideText

// One-line hooks for upstream screens. Each is called from exactly one place:
// AppNavigation (IptvPhoneHost), MainScreen (rememberShowLiveTvTab),
// HomeScreen (rememberIptvHomeFavourites + iptvFavouritesItem) and
// SearchScreen (IptvSearchSection).

// ---------------------------------------------------------------------------
// App root
// ---------------------------------------------------------------------------

/**
 * AppNavigation's IPTV host: opens the live player for a tapped reminder
 * notification (when the source belongs to the active profile), shows the
 * in-app "starting now" dialog for due reminders, and performs navigation
 * requests from [IptvPhoneNav].
 */
@Composable
fun IptvPhoneHost(navController: NavHostController) {
    val repository: IptvRepository = koinInject()
    LaunchedEffect(navController) {
        IptvPhoneNav.routes.collect { route -> runCatching { navController.navigate(route) } }
    }
    LaunchedEffect(navController) {
        IptvReminderEvents.openRequests.collect { ref ->
            // Wait for a signed-in profile and its sources (a cold start from the notification).
            repository.scope.filterNotNull().first()
            val owned = withTimeoutOrNull(5_000) {
                repository.sources.first { list -> list.any { it.id == ref.sourceId } }
            } != null
            IptvReminderEvents.consumeOpenRequest()
            if (owned) runCatching { navController.navigate(IptvRoutes.livePlayer(ref.sourceId, ref.channelId)) }
        }
    }
    val due = remember { mutableStateListOf<IptvReminder>() }
    LaunchedEffect(Unit) {
        IptvReminderEvents.due.collect { r ->
            if (repository.sources.value.any { it.id == r.sourceId }) due += r
        }
    }
    due.firstOrNull()?.let { r ->
        AlertDialog(
            onDismissRequest = { due.remove(r) },
            title = { Text(r.title) },
            text = {
                Text(
                    r.channelName?.let { stringResource(CommonR.string.fork_iptv_remind_startingOn, it) }
                        ?: stringResource(CommonR.string.fork_iptv_remind_starting),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    due.remove(r)
                    runCatching { navController.navigate(IptvRoutes.livePlayer(r.sourceId, r.channelId)) }
                }) { Text(stringResource(CommonR.string.fork_iptv_remind_watchNow)) }
            },
            dismissButton = {
                TextButton(onClick = { due.remove(r) }) { Text(stringResource(CommonR.string.fork_iptv_remind_dismiss)) }
            },
        )
    }
}

// ---------------------------------------------------------------------------
// Bottom bar
// ---------------------------------------------------------------------------

/**
 * Whether the bottom bar shows the Live TV tab. [IptvRepository.hasLiveTv]
 * comes from the local database within moments of start; while the user is
 * ON the Live TV tab (a restored back stack) it is held true for a short
 * grace period so the tab is not bounced to Home before the data arrived.
 * Once it turns false for real, MainScreen's vanished-tab fallback moves on.
 */
@Composable
fun rememberShowLiveTvTab(onLiveTvTab: Boolean): Boolean {
    val repository: IptvRepository = koinInject()
    val has by repository.hasLiveTv.collectAsState()
    var grace by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(4_000)
        grace = false
    }
    return has || (onLiveTvTab && grace)
}

// ---------------------------------------------------------------------------
// Home
// ---------------------------------------------------------------------------

/** Home's favourite channels with what is on now. */
class IptvHomeFavourites internal constructor(
    internal val channels: List<IptvShownChannel>,
    internal val nowNext: Map<org.siloserver.silo.common.iptv.IptvChannelRef, IptvNowNext>,
)

/**
 * Home's IPTV state: the favourite channels (now/next refreshed every
 * minute) and, once Home's first load settled ([homeLoading] false), the
 * repository's [IptvRepository.homeLoaded] signal for automatic refreshes.
 */
@Composable
fun rememberIptvHomeFavourites(homeLoading: Boolean): State<IptvHomeFavourites> {
    val repository: IptvRepository = koinInject()
    LaunchedEffect(homeLoading) {
        if (!homeLoading) repository.homeLoaded()
    }
    val revision by repository.dataRevision.collectAsState()
    return produceState(IptvHomeFavourites(emptyList(), emptyMap()), revision) {
        while (true) {
            val favs = runCatching { repository.favorites() }.getOrDefault(emptyList()).take(30)
            val nn = if (favs.isEmpty()) emptyMap() else runCatching { repository.nowNext(favs.map { it.ref }) }.getOrDefault(emptyMap())
            value = IptvHomeFavourites(favs, nn)
            delay(60_000)
        }
    }
}

/** Home's "Favorite channels" row, only when there are some. */
fun LazyListScope.iptvFavouritesItem(state: IptvHomeFavourites) {
    if (state.channels.isEmpty()) return
    item(key = "iptvFavourites", contentType = "iptv-favourites") {
        Column {
            MediaRowHeader(title = stringResource(CommonR.string.fork_iptv_phone_favoriteChannels))
            val nowSec = rememberNowSec()
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.channels, key = { "${it.channel.sourceId}\u0000${it.channel.id}" }) { ch ->
                    FavouriteChannelCard(ch, state.nowNext[ch.ref], nowSec) {
                        IptvPhoneNav.open(IptvRoutes.livePlayer(ch.channel.sourceId, ch.channel.id))
                    }
                }
            }
        }
    }
}

@Composable
private fun FavouriteChannelCard(channel: IptvShownChannel, nowNext: IptvNowNext?, nowSec: Long, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(168.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        IptvLogo(
            url = channel.channel.logo,
            fallback = channel.channel.name,
            fallbackSize = 20.dp,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .iptvLogoTile(10.dp)
                .padding(16.dp),
        )
        Row(modifier = Modifier.padding(top = 6.dp)) {
            Text(channel.number, fontSize = 12.sp, color = IptvDim, modifier = Modifier.padding(end = 6.dp))
            Text(
                channel.channel.name,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = SiloOnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        nowNext?.now?.let { now ->
            Text(now.title, fontSize = 12.sp, color = IptvDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            LinearProgressIndicator(
                progress = { IptvGuideText.progress(now, nowSec) },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp),
                color = SiloOnSurface,
                trackColor = SiloOnSurface.copy(alpha = 0.15f),
                drawStopIndicator = {},
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Search
// ---------------------------------------------------------------------------

/**
 * Search's IPTV results above the library results: "Channels" (plays) and
 * "On TV" (opens the channel live). Nothing when the
 * profile has no IPTV or nothing matches.
 */
@Composable
fun IptvSearchSection(query: String) {
    val repository: IptvRepository = koinInject()
    val hasLiveTv by repository.hasLiveTv.collectAsState()
    if (!hasLiveTv) return
    var debounced by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        delay(300)
        debounced = query.trim()
    }
    val channels by produceState(emptyList<IptvShownChannel>(), debounced) {
        value = if (debounced.length < 2) emptyList() else runCatching { repository.searchChannels(debounced, 20) }.getOrDefault(emptyList())
    }
    val programmes by produceState(emptyList<IptvProgrammeHit>(), debounced) {
        value = if (debounced.length < 2) emptyList() else runCatching { repository.searchProgrammes(debounced, 20) }.getOrDefault(emptyList())
    }
    if (query.isBlank() || (channels.isEmpty() && programmes.isEmpty())) return
    val nowSec = rememberNowSec()
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        if (channels.isNotEmpty()) {
            Text(
                stringResource(CommonR.string.fork_iptv_phone_searchChannels),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = SiloOnSurface,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(channels, key = { "${it.channel.sourceId}\u0000${it.channel.id}" }) { ch ->
                    Column(
                        modifier = Modifier
                            .width(96.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { IptvPhoneNav.open(IptvRoutes.livePlayer(ch.channel.sourceId, ch.channel.id)) },
                    ) {
                        IptvLogo(
                            url = ch.channel.logo,
                            fallback = ch.channel.name,
                            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 10f).iptvLogoTile().padding(8.dp),
                        )
                        Text(ch.channel.name, fontSize = 12.sp, color = SiloOnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (programmes.isNotEmpty()) {
            Text(
                stringResource(CommonR.string.fork_iptv_phone_searchOnTv),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = SiloOnSurface,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(programmes, key = { "${it.channel.channel.sourceId}\u0000${it.channel.channel.id}\u0000${it.programme.startSec}" }) { hit ->
                    val p = hit.programme
                    val onAir = nowSec in p.startSec until p.stopSec
                    Column(
                        modifier = Modifier
                            .width(200.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                IptvPhoneNav.open(IptvRoutes.livePlayer(hit.channel.channel.sourceId, hit.channel.channel.id))
                            }
                            .iptvLogoTile()
                            .padding(10.dp),
                    ) {
                        Text(p.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SiloOnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${dayLabel(Math.floorDiv(p.startSec - GuideLayout.dayStartSec(nowSec, 0), 86_400L).toInt(), nowSec)} ${IptvGuideText.span(p)}",
                            fontSize = 11.sp,
                            color = if (onAir) LiveRed else IptvDim,
                            maxLines = 1,
                        )
                        Text(hit.channel.channel.name, fontSize = 11.sp, color = IptvDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
