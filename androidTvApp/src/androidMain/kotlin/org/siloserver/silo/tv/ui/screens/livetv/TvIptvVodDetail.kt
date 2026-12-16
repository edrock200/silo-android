package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvEpisode
import org.siloserver.silo.common.iptv.IptvMovieDetail
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvResult
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvSeriesDetail
import org.siloserver.silo.common.iptv.player.IptvProgressMeta
import org.siloserver.silo.common.iptv.ui.IptvGuideText
import org.siloserver.silo.tv.ui.components.TvErrorScreen
import org.siloserver.silo.tv.ui.components.TvFilterChip
import org.siloserver.silo.tv.ui.components.TvLoadingScreen
import org.siloserver.silo.tv.ui.components.TvPrimaryPillButton
import org.siloserver.silo.tv.ui.components.TvSecondaryPillButton
import org.siloserver.silo.tv.ui.focus.rememberTvContentInitialFocus
import org.siloserver.silo.tv.ui.theme.FocusedContent
import org.siloserver.silo.tv.ui.theme.TvSkyline

/** A provider movie: poster, facts, plot; Play/Resume, From the beginning, Mark watched. */
@Composable
fun TvIptvMovieDetailScreen(sourceId: String, itemId: String, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val repository: IptvRepository = koinInject()
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<IptvResult<IptvMovieDetail>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        reload++
        onPauseOrDispose { }
    }
    LaunchedEffect(reload) { if (reload > 0) result = repository.movie(sourceId, itemId) }
    val playFocus = remember { FocusRequester() }
    when (val r = result) {
        null -> TvLoadingScreen()
        is IptvResult.Failed -> TvErrorScreen(message = rememberIptvErrorText(r.error) ?: stringResource(CommonR.string.fork_iptv_player_vodFailed), onRetry = { reload++ })
        is IptvResult.Ok -> {
            val m = r.value
            val progress = m.progress?.takeIf { !it.watched && it.positionMs > 0 }
            val initial = rememberTvContentInitialFocus(playFocus, m.itemId)
            TvIptvDetailLayout(
                image = m.backdrops.firstOrNull() ?: m.poster,
                poster = m.poster,
                title = m.title,
                facts = listOfNotNull(
                    m.year?.toString(),
                    m.durationMs?.let { IptvGuideText.duration(it) },
                    m.rating?.let { "★ %.1f".format(it) },
                    m.contentRating,
                    m.genres.takeIf { it.isNotEmpty() }?.joinToString(", "),
                ).joinToString(" · "),
                plot = m.plot,
                extra = listOfNotNull(
                    m.directors.takeIf { it.isNotEmpty() }?.joinToString(", "),
                    m.cast.takeIf { it.isNotEmpty() }?.take(6)?.joinToString(", "),
                ),
                modifier = initial,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvPrimaryPillButton(
                        icon = Icons.Filled.PlayArrow,
                        title = stringResource(if (progress != null) CommonR.string.fork_iptv_tv_resume else CommonR.string.fork_iptv_player_play),
                        onClick = { TvIptvNav.open(IptvRoutes.vodPlayer(sourceId, m.itemId)) },
                        focusRequester = playFocus,
                    )
                    if (progress != null) {
                        TvSecondaryPillButton(
                            icon = Icons.Filled.Replay,
                            title = stringResource(CommonR.string.fork_iptv_tv_fromBeginning),
                            onClick = { TvIptvNav.open(IptvRoutes.vodPlayer(sourceId, m.itemId, 0)) },
                        )
                    }
                    val watched = m.progress?.watched == true
                    TvSecondaryPillButton(
                        icon = if (watched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                        title = stringResource(if (watched) CommonR.string.fork_iptv_tv_markUnwatched else CommonR.string.fork_iptv_tv_markWatched),
                        onClick = {
                            scope.launch {
                                repository.setWatched(sourceId, m.itemId, !watched, m.durationMs ?: 0, mapOf(IptvProgressMeta.TITLE to m.title, IptvProgressMeta.THUMB to (m.poster ?: "")))
                                reload++
                            }
                        },
                    )
                }
            }
        }
    }
}

/** A provider series: seasons, episodes with watched state; Play next episode; OK plays one. */
@Composable
fun TvIptvSeriesDetailScreen(sourceId: String, itemId: String, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val repository: IptvRepository = koinInject()
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<IptvResult<IptvSeriesDetail>?>(null) }
    var episodes by remember { mutableStateOf<List<IptvEpisode>>(emptyList()) }
    var season by remember { mutableStateOf<Int?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var chosen by remember { mutableStateOf<IptvEpisode?>(null) }
    LifecycleResumeEffect(Unit) {
        reload++
        onPauseOrDispose { }
    }
    LaunchedEffect(reload) {
        if (reload == 0) return@LaunchedEffect
        val r = repository.series(sourceId, itemId)
        result = r
        if (r is IptvResult.Ok && season == null) season = r.value.seasons.firstOrNull { it.watchedCount < it.episodeCount }?.number ?: r.value.seasons.firstOrNull()?.number
    }
    LaunchedEffect(season, reload) {
        val s = season ?: return@LaunchedEffect
        episodes = (repository.episodes(sourceId, itemId, s) as? IptvResult.Ok)?.value.orEmpty()
    }
    val playFocus = remember { FocusRequester() }
    when (val r = result) {
        null -> TvLoadingScreen()
        is IptvResult.Failed -> TvErrorScreen(message = rememberIptvErrorText(r.error) ?: stringResource(CommonR.string.fork_iptv_player_vodFailed), onRetry = { reload++ })
        is IptvResult.Ok -> {
            val d = r.value
            val next = episodes.firstOrNull { it.progress?.watched != true }
            val initial = rememberTvContentInitialFocus(playFocus, d.itemId)
            TvIptvDetailLayout(
                image = d.backdrops.firstOrNull() ?: d.poster,
                poster = d.poster,
                title = d.title,
                facts = listOfNotNull(
                    d.year?.toString(),
                    d.rating?.let { "★ %.1f".format(it) },
                    d.genres.takeIf { it.isNotEmpty() }?.joinToString(", "),
                    stringResource(CommonR.string.fork_iptv_tv_watchedOf, d.watchedCount, d.episodeCount),
                ).joinToString(" · "),
                plot = d.plot,
                extra = emptyList(),
                modifier = initial,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvPrimaryPillButton(
                            icon = Icons.Filled.PlayArrow,
                            title = next?.let { "${stringResource(CommonR.string.fork_iptv_player_play)} S${it.season} E${it.number ?: ""}" }
                                ?: stringResource(CommonR.string.fork_iptv_player_play),
                            onClick = { (next ?: episodes.firstOrNull())?.let { TvIptvNav.open(IptvRoutes.vodPlayer(sourceId, it.itemId)) } },
                            focusRequester = playFocus,
                        )
                    }
                    if (d.seasons.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(d.seasons, key = { it.number }) { s ->
                                TvFilterChip(
                                    text = s.name?.takeIf { it.isNotBlank() } ?: stringResource(CommonR.string.fork_iptv_tv_seasonN, s.number),
                                    selected = s.number == season,
                                    onClick = { season = s.number },
                                )
                            }
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(260.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(bottom = 20.dp),
                    ) {
                        itemsIndexed(episodes, key = { _, e -> e.itemId }) { _, e ->
                            TvIptvListRow(
                                onClick = { TvIptvNav.open(IptvRoutes.vodPlayer(sourceId, e.itemId)) },
                                onLongClick = { chosen = e },
                                height = 58.dp,
                            ) { focused ->
                                val fg = if (focused) FocusedContent else Color.White
                                Text("${e.number ?: ""}", color = fg.copy(alpha = 0.7f), fontSize = 15.sp, modifier = Modifier.width(30.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(e.title, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val p = e.progress
                                    if (p != null && !p.watched && p.durationMs > 0) {
                                        TvIptvBar(p.positionMs.toFloat() / p.durationMs, fg, Modifier.fillMaxWidth(0.5f).padding(top = 4.dp))
                                    } else {
                                        e.durationMs?.let { Text(IptvGuideText.duration(it), color = fg.copy(alpha = 0.6f), style = IptvSmallText) }
                                    }
                                }
                                if (e.progress?.watched == true) Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = fg)
                            }
                        }
                    }
                    Text(stringResource(CommonR.string.fork_iptv_tv_episodeHint), color = IptvMuted, style = IptvSmallText)
                }
            }
        }
    }
    chosen?.let { e ->
        val close = { chosen = null }
        val watched = e.progress?.watched == true
        TvIptvActionDialog(
            title = e.title,
            actions = listOf(
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_fromBeginning)) { close(); TvIptvNav.open(IptvRoutes.vodPlayer(sourceId, e.itemId, 0)) },
                TvIptvAction(stringResource(if (watched) CommonR.string.fork_iptv_tv_markUnwatched else CommonR.string.fork_iptv_tv_markWatched)) {
                    close()
                    scope.launch {
                        repository.setWatched(
                            sourceId, e.itemId, !watched, e.durationMs ?: 0,
                            mapOf(IptvProgressMeta.TITLE to (e.seriesTitle ?: e.title), IptvProgressMeta.SUBTITLE to "S${e.season} E${e.number ?: ""} · ${e.title}", IptvProgressMeta.THUMB to (e.thumb ?: "")),
                        )
                        reload++
                    }
                },
                TvIptvAction(stringResource(CommonR.string.fork_iptv_player_close), onClick = close),
            ),
            onDismiss = close,
        )
    }
}

@Composable
private fun TvIptvDetailLayout(
    image: String?,
    poster: String?,
    title: String,
    facts: String,
    plot: String?,
    extra: List<String>,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit,
) {
    Box(modifier.fillMaxSize().background(Color.Black)) {
        if (!image.isNullOrBlank()) {
            AsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), alpha = 0.28f)
        }
        Row(
            Modifier.fillMaxSize().padding(horizontal = TvSkyline.safeAreaX, vertical = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Box(Modifier.width(180.dp).height(270.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.06f))) {
                if (!poster.isNullOrBlank()) AsyncImage(model = poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (facts.isNotBlank()) Text(facts, color = IptvMuted, fontSize = 15.sp)
                plot?.takeIf { it.isNotBlank() }?.let { Text(it, color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp, lineHeight = 21.sp, maxLines = 5, overflow = TextOverflow.Ellipsis) }
                extra.forEach { Text(it, color = IptvMuted, style = IptvSmallText, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                Box(Modifier.padding(top = 8.dp)) { actions() }
            }
        }
    }
}
