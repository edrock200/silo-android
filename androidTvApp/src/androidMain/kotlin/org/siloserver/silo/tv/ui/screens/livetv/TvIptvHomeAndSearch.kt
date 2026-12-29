package org.siloserver.silo.tv.ui.screens.livetv

import org.siloserver.silo.tv.ui.focus.claimFocusOrReport
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvProgrammeHit
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.ui.IptvGuideText
import org.siloserver.silo.tv.ui.components.TvSectionHeader
import org.siloserver.silo.tv.ui.theme.FocusedContent
import org.siloserver.silo.tv.ui.theme.TvSkyline

/** Tells IPTV that Home's first load settled (automatic refreshes may start). One call in TvHomeScreen. */
@Composable
fun TvIptvHomeLoaded(loaded: Boolean) {
    val repository: IptvRepository = koinInject()
    LaunchedEffect(loaded) { if (loaded) repository.homeLoaded() }
}

/**
 * Home with a "Favorite channels" strip above the feed (only while the
 * profile has favourite channels). The feed's Up fallback is wrapped: Up
 * from the feed's first row lands on the strip, Up from the strip goes to
 * the top bar. [content] is the feed, given the registrar to use.
 */
@Composable
fun TvIptvHomeFrame(
    onContentUpFallbackChanged: ((((Boolean) -> Boolean)?) -> Unit)?,
    content: @Composable (((((Boolean) -> Boolean)?) -> Unit)?) -> Unit,
) {
    val repository: IptvRepository = koinInject()
    val revision by repository.dataRevision.collectAsState()
    val scope by repository.scope.collectAsState()
    var favorites by remember { mutableStateOf<List<IptvShownChannel>>(emptyList()) }
    var nowNext by remember { mutableStateOf<Map<IptvChannelRef, IptvNowNext>>(emptyMap()) }
    LaunchedEffect(revision, scope) {
        favorites = if (scope == null) emptyList() else runCatching { repository.favorites() }.getOrDefault(emptyList())
        nowNext = if (favorites.isEmpty()) emptyMap() else runCatching { repository.nowNext(favorites.map { it.ref }) }.getOrDefault(emptyMap())
    }
    LaunchedEffect(favorites) {
        while (favorites.isNotEmpty()) {
            delay(60_000)
            nowNext = runCatching { repository.nowNext(favorites.map { it.ref }) }.getOrDefault(nowNext)
        }
    }

    val focusManager = LocalFocusManager.current
    val stripFocus = remember { FocusRequester() }
    var stripHasFocus by remember { mutableStateOf(false) }
    var feedFallback by remember { mutableStateOf<((Boolean) -> Boolean)?>(null) }
    val showStrip = favorites.isNotEmpty()
    val currentShowStrip by rememberUpdatedState(showStrip)
    // Identity-based like the shell's slot: the feed registers and later
    // relinquishes the same lambda.
    val feedRegistrar: (((Boolean) -> Boolean)?) -> Unit = remember {
        { incoming -> feedFallback = if (incoming != null && feedFallback === incoming) null else incoming }
    }
    val wrapper: (Boolean) -> Boolean = remember {
        { isRepeat ->
            when {
                stripHasFocus -> isRepeat // false: the shell moves to the bar
                else -> {
                    val handled = feedFallback?.invoke(isRepeat) ?: focusManager.moveFocus(FocusDirection.Up)
                    if (!handled && currentShowStrip && !isRepeat) {
                        stripFocus.claimFocusOrReport("iptv_home_strip", "up")
                    } else {
                        handled
                    }
                }
            }
        }
    }
    DisposableEffect(onContentUpFallbackChanged, wrapper) {
        onContentUpFallbackChanged?.invoke(wrapper)
        onDispose { onContentUpFallbackChanged?.invoke(wrapper) }
    }

    Column(Modifier.fillMaxSize()) {
        if (showStrip) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = TvSkyline.barTopInset + TvSkyline.barHeight + 12.dp)
                    .onFocusChanged { stripHasFocus = it.hasFocus },
            ) {
                Text(
                    stringResource(CommonR.string.fork_iptv_tv_favoriteChannels),
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = TvSkyline.safeAreaX, bottom = 6.dp),
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(horizontal = TvSkyline.safeAreaX, vertical = 4.dp),
                ) {
                    itemsIndexed(favorites, key = { _, ch -> "${ch.ref.sourceId}\u0000${ch.ref.channelId}" }) { index, ch ->
                        TvIptvChannelCard(
                            channel = ch,
                            now = nowNext[ch.ref]?.now,
                            focusRequester = stripFocus.takeIf { index == 0 },
                            onClick = { TvIptvNav.open(IptvRoutes.livePlayer(ch.ref.sourceId, ch.ref.channelId)) },
                        )
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) { content(feedRegistrar) }
    }
}

/** A compact channel card: logo, name and what is on. */
@Composable
internal fun TvIptvChannelCard(
    channel: IptvShownChannel,
    now: IptvProgramme?,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    TvIptvListRow(
        onClick = onClick,
        onLongClick = onLongClick,
        focusRequester = focusRequester,
        height = 60.dp,
        modifier = modifier.width(250.dp),
    ) { focused ->
        val fg = if (focused) FocusedContent else Color.White
        TvIptvChannelLogo(channel.channel.logo, channel.number, 34.dp, dark = focused)
        Column(Modifier.weight(1f)) {
            Text(channel.channel.name, color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (now != null) {
                Text(now.title, color = fg.copy(alpha = 0.7f), style = IptvSmallText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TvIptvBar(IptvGuideText.progress(now), fg, Modifier.fillMaxWidth().padding(top = 3.dp))
            }
        }
    }
}

/** IPTV search results for the TV search screen ([rememberTvIptvSearch]). */
@Stable
class TvIptvSearchResults(val firstFocusRequester: FocusRequester) {
    var channels by mutableStateOf<List<IptvShownChannel>>(emptyList())
    var programmes by mutableStateOf<List<IptvProgrammeHit>>(emptyList())
    val hasResults: Boolean get() = channels.isNotEmpty() || programmes.isNotEmpty()

    /** The query the results answer; until it is the current one, more may come. */
    internal var answered by mutableStateOf("")
    fun isSearching(query: String): Boolean = answered != query.trim()
}

/** Searches the profile's channels and guide for [query] (2+ characters, debounced); empty without IPTV. */
@Composable
fun rememberTvIptvSearch(query: String): TvIptvSearchResults {
    val repository: IptvRepository = koinInject()
    val sources by repository.sources.collectAsState()
    val results = remember { TvIptvSearchResults(FocusRequester()) }
    LaunchedEffect(query, sources.isEmpty()) {
        val q = query.trim()
        if (q.length < 2 || sources.none { it.enabled }) {
            results.channels = emptyList()
            results.programmes = emptyList()
            results.answered = q
            return@LaunchedEffect
        }
        delay(350)
        results.channels = runCatching { repository.searchChannels(q, 20) }.getOrDefault(emptyList())
        results.programmes = runCatching { repository.searchProgrammes(q, 20) }.getOrDefault(emptyList())
        results.answered = q
    }
    return results
}

/**
 * The "Channels" and "On TV" rows in the search header (under people). Up
 * goes to [upFocusRequester]; a channel plays, a programme on now plays, a
 * later one opens its details (record, remind).
 */
@Composable
fun TvIptvSearchRows(results: TvIptvSearchResults, upFocusRequester: FocusRequester, onFocusChanged: (Boolean) -> Unit = {}) {
    if (!results.hasResults) return
    var details by remember { mutableStateOf<IptvProgrammeHit?>(null) }
    val up = Modifier.focusProperties { up = upFocusRequester }
    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp).onFocusChanged { onFocusChanged(it.hasFocus) },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (results.channels.isNotEmpty()) {
            TvSectionHeader(title = stringResource(CommonR.string.fork_iptv_tv_searchChannels))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
                itemsIndexed(results.channels, key = { _, ch -> "c\u0000${ch.ref.sourceId}\u0000${ch.ref.channelId}" }) { index, ch ->
                    TvIptvChannelCard(
                        channel = ch,
                        now = null,
                        focusRequester = results.firstFocusRequester.takeIf { index == 0 },
                        onClick = { TvIptvNav.open(IptvRoutes.livePlayer(ch.ref.sourceId, ch.ref.channelId)) },
                        modifier = up,
                    )
                }
            }
        }
        if (results.programmes.isNotEmpty()) {
            TvSectionHeader(title = stringResource(CommonR.string.fork_iptv_tv_searchOnTv))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
                itemsIndexed(results.programmes, key = { i, h -> "p$i\u0000${h.channel.ref.channelId}\u0000${h.programme.startSec}" }) { index, hit ->
                    TvIptvListRow(
                        onClick = {
                            val nowSec = System.currentTimeMillis() / 1000
                            if (hit.programme.startSec <= nowSec && nowSec < hit.programme.stopSec) {
                                TvIptvNav.open(IptvRoutes.livePlayer(hit.channel.ref.sourceId, hit.channel.ref.channelId))
                            } else {
                                details = hit
                            }
                        },
                        focusRequester = results.firstFocusRequester.takeIf { index == 0 && results.channels.isEmpty() },
                        height = 60.dp,
                        modifier = Modifier.width(300.dp).then(if (results.channels.isEmpty()) up else Modifier),
                    ) { focused ->
                        val fg = if (focused) FocusedContent else Color.White
                        Column(Modifier.weight(1f)) {
                            Text(hit.programme.title, color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${tvGuideDayLabel(hit.programme.startSec)} ${IptvGuideText.clock(hit.programme.startSec)} · ${hit.channel.channel.name}",
                                color = fg.copy(alpha = 0.7f),
                                style = IptvSmallText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
    details?.let { hit ->
        TvIptvProgrammeDialog(channel = hit.channel, programme = hit.programme, onDismiss = { details = null })
    }
}
