package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.components.ErrorView
import org.siloserver.silo.android.ui.components.SiloTopBar
import org.siloserver.silo.android.ui.theme.SiloBackground
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.android.ui.theme.SiloSurfaceContainerHigh
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvEpisode
import org.siloserver.silo.common.iptv.IptvMovieDetail
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvResult
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvSeriesDetail
import org.siloserver.silo.common.iptv.player.IptvProgressMeta
import org.siloserver.silo.common.iptv.ui.IptvGuideText

/** A movie: artwork, facts, plot; Play / Resume / From the beginning, mark watched. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IptvMovieDetailScreen(sourceId: String, itemId: String, onBack: () -> Unit, onNavigate: (String) -> Unit) {
    val repository: IptvRepository = koinInject()
    val revision by repository.dataRevision.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val result by produceState<IptvResult<IptvMovieDetail>?>(null, sourceId, itemId, revision) {
        value = repository.movie(sourceId, itemId)
    }
    Scaffold(
        topBar = { SiloTopBar(title = "", onBackClick = onBack, containerColor = SiloBackground) },
        containerColor = SiloBackground,
    ) { padding ->
        when (val r = result) {
            null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            is IptvResult.Failed -> ErrorView(message = iptvErrorText(context, r.error), modifier = Modifier.padding(padding))
            is IptvResult.Ok -> {
                val m = r.value
                val progress = m.progress
                LazyColumn(modifier = Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp)) {
                    item {
                        DetailHeader(poster = m.poster, backdrop = m.backdrops.firstOrNull(), title = m.title)
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                            Text(m.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = SiloOnSurface)
                            val facts = listOfNotNull(
                                m.year?.toString(),
                                m.durationMs?.takeIf { it > 0 }?.let { IptvGuideText.duration(it) },
                                m.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) },
                                m.contentRating,
                            ).joinToString(" · ")
                            if (facts.isNotEmpty()) Text(facts, color = IptvDim, fontSize = 13.sp)
                            if (m.genres.isNotEmpty()) Text(m.genres.joinToString(", "), color = IptvDim, fontSize = 13.sp)
                            val meta = mapOf(IptvProgressMeta.TITLE to m.title) + (m.poster?.let { mapOf(IptvProgressMeta.THUMB to it) } ?: emptyMap())
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                val resumable = progress != null && !progress.watched && progress.positionMs > 0
                                Button(onClick = { onNavigate(IptvRoutes.vodPlayer(sourceId, itemId)) }) {
                                    Icon(Icons.Filled.PlayArrow, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (resumable) {
                                            stringResource(CommonR.string.fork_iptv_phone_resume, IptvGuideText.duration(progress!!.positionMs))
                                        } else {
                                            stringResource(CommonR.string.fork_iptv_player_play)
                                        },
                                    )
                                }
                                if (resumable) {
                                    FilledTonalButton(onClick = { onNavigate(IptvRoutes.vodPlayer(sourceId, itemId, resumeMs = 0)) }) {
                                        Icon(Icons.Filled.Replay, null)
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(CommonR.string.fork_iptv_phone_fromStart))
                                    }
                                }
                                val watched = progress?.watched == true
                                FilledTonalButton(onClick = {
                                    scope.launch { repository.setWatched(sourceId, itemId, !watched, m.durationMs ?: 0, meta) }
                                }) {
                                    Icon(if (watched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(if (watched) CommonR.string.fork_iptv_phone_markUnwatched else CommonR.string.fork_iptv_phone_markWatched))
                                }
                            }
                            m.plot?.takeIf { it.isNotBlank() }?.let { Text(it, color = SiloOnSurface.copy(alpha = 0.85f), fontSize = 14.sp) }
                            if (m.directors.isNotEmpty()) Text(stringResource(CommonR.string.fork_iptv_phone_directors, m.directors.joinToString(", ")), color = IptvDim, fontSize = 13.sp)
                            if (m.cast.isNotEmpty()) Text(stringResource(CommonR.string.fork_iptv_phone_cast, m.cast.joinToString(", ")), color = IptvDim, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailHeader(poster: String?, backdrop: String?, title: String) {
    if (backdrop != null) {
        IptvLogo(
            url = backdrop,
            fallback = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(SiloSurfaceContainerHigh),
        )
    } else {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            IptvLogo(
                url = poster,
                fallback = title,
                contentScale = ContentScale.Crop,
                fallbackSize = 28.dp,
                modifier = Modifier.width(180.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(SiloSurfaceContainerHigh),
            )
        }
    }
}

/** A series: artwork, facts, plot; season chips and the season's episodes (watched state, play/resume). */
@Composable
internal fun IptvSeriesDetailScreen(sourceId: String, itemId: String, onBack: () -> Unit, onNavigate: (String) -> Unit) {
    val repository: IptvRepository = koinInject()
    val revision by repository.dataRevision.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val result by produceState<IptvResult<IptvSeriesDetail>?>(null, sourceId, itemId, revision) {
        value = repository.series(sourceId, itemId)
    }
    var seasonIndex by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        topBar = { SiloTopBar(title = "", onBackClick = onBack, containerColor = SiloBackground) },
        containerColor = SiloBackground,
    ) { padding ->
        when (val r = result) {
            null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            is IptvResult.Failed -> ErrorView(message = iptvErrorText(context, r.error), modifier = Modifier.padding(padding))
            is IptvResult.Ok -> {
                val s = r.value
                val season = s.seasons.getOrNull(seasonIndex.coerceIn(0, (s.seasons.size - 1).coerceAtLeast(0)))
                val episodes by produceState<IptvResult<List<IptvEpisode>>?>(null, season?.number, revision) {
                    value = repository.episodes(sourceId, itemId, season?.number)
                }
                LazyColumn(modifier = Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp)) {
                    item { DetailHeader(poster = s.poster, backdrop = s.backdrops.firstOrNull(), title = s.title) }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                            Text(s.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = SiloOnSurface)
                            val facts = listOfNotNull(
                                s.year?.toString(),
                                s.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) },
                                stringResource(CommonR.string.fork_iptv_phone_episodesWatched, s.watchedCount, s.episodeCount).takeIf { s.episodeCount > 0 },
                            ).joinToString(" · ")
                            if (facts.isNotEmpty()) Text(facts, color = IptvDim, fontSize = 13.sp)
                            if (s.genres.isNotEmpty()) Text(s.genres.joinToString(", "), color = IptvDim, fontSize = 13.sp)
                            s.plot?.takeIf { it.isNotBlank() }?.let { Text(it, color = SiloOnSurface.copy(alpha = 0.85f), fontSize = 14.sp) }
                        }
                    }
                    if (s.seasons.size > 1) {
                        item {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 12.dp)) {
                                items(s.seasons.size) { i ->
                                    val se = s.seasons[i]
                                    IptvPill(
                                        se.name?.takeIf { it.isNotBlank() } ?: stringResource(CommonR.string.fork_iptv_phone_season, se.number),
                                        selected = i == seasonIndex,
                                        onClick = { seasonIndex = i },
                                        height = 32.dp,
                                    )
                                }
                            }
                        }
                    }
                    when (val e = episodes) {
                        null -> item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                        is IptvResult.Failed -> item { Text(iptvErrorText(context, e.error), color = IptvDim, modifier = Modifier.padding(16.dp)) }
                        is IptvResult.Ok -> items(e.value, key = { it.itemId }) { ep ->
                            EpisodeRow(
                                episode = ep,
                                onPlay = { onNavigate(IptvRoutes.vodPlayer(sourceId, ep.itemId)) },
                                onToggleWatched = {
                                    val meta = buildMap {
                                        put(IptvProgressMeta.TITLE, s.title)
                                        put(IptvProgressMeta.SUBTITLE, "S${ep.season} E${ep.number ?: 0} · ${ep.title}")
                                        (ep.thumb ?: s.poster)?.let { put(IptvProgressMeta.THUMB, it) }
                                    }
                                    scope.launch {
                                        repository.setWatched(sourceId, ep.itemId, ep.progress?.watched != true, ep.durationMs ?: 0, meta)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeRow(episode: IptvEpisode, onPlay: () -> Unit, onToggleWatched: () -> Unit) {
    val p = episode.progress
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.width(128.dp)) {
            IptvLogo(
                url = episode.thumb,
                fallback = episode.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(SiloSurfaceContainerHigh),
            )
            if (p != null && !p.watched && p.durationMs > 0) {
                LinearProgressIndicator(
                    progress = { (p.positionMs.toFloat() / p.durationMs).coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(4.dp).height(3.dp),
                    drawStopIndicator = {},
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                listOfNotNull(episode.number?.let { "$it." }, episode.title).joinToString(" "),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = SiloOnSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val facts = listOfNotNull(episode.durationMs?.takeIf { it > 0 }?.let { IptvGuideText.duration(it) }, episode.airDate).joinToString(" · ")
            if (facts.isNotEmpty()) Text(facts, fontSize = 12.sp, color = IptvDim)
            episode.plot?.takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 12.sp, color = IptvDim, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        IconButton(onClick = onToggleWatched) {
            val watched = p?.watched == true
            Icon(
                if (watched) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = stringResource(if (watched) CommonR.string.fork_iptv_phone_markUnwatched else CommonR.string.fork_iptv_phone_markWatched),
                tint = if (watched) SiloOnSurface else IptvDim,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
