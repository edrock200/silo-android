package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.android.ui.theme.SiloSurfaceContainerHigh
import org.siloserver.silo.android.ui.navigation.OnTabReselected
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvGroupKind
import org.siloserver.silo.common.iptv.IptvProgress
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvSource
import org.siloserver.silo.common.iptv.IptvVodRow
import org.siloserver.silo.common.iptv.IptvVodSort
import org.siloserver.silo.common.iptv.player.IptvProgressMeta

private const val PAGE = 60

/**
 * Movies or Series: source chips (when several sources have them), category
 * bar, sort, search, Continue Watching, then a paged poster grid.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LiveTvVod(
    kind: IptvGroupKind,
    sources: List<IptvSource>,
    repository: IptvRepository,
    bottomPadding: Dp,
    onOpen: (String) -> Unit,
) {
    if (sources.isEmpty()) return
    var pickedSourceId by rememberSaveable(kind) { mutableStateOf(sources.first().id) }
    val sourceId = pickedSourceId.takeIf { id -> sources.any { it.id == id } } ?: sources.first().id
    var categoryId by rememberSaveable(kind, sourceId) { mutableStateOf<String?>(null) }
    var sort by rememberSaveable(kind) { mutableStateOf(IptvVodSort.PLAYLIST) }
    var query by rememberSaveable(kind) { mutableStateOf("") }
    var debounced by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        delay(300)
        debounced = query
    }
    val revision by repository.dataRevision.collectAsState()
    val categories by produceState(emptyList<IptvGroup>(), sourceId, kind, revision) {
        value = runCatching { repository.vodCategories(sourceId, kind) }.getOrDefault(emptyList())
    }
    val continueWatching by produceState(emptyList<IptvProgress>(), revision, kind) {
        value = runCatching { repository.continueWatching(30) }.getOrDefault(emptyList())
            .filter { it.itemId.startsWith(if (kind == IptvGroupKind.MOVIE) "m" else "e") }
    }

    val rows = remember(sourceId, kind, categoryId, sort, debounced, revision) { mutableStateListOf<IptvVodRow>() }
    val progress = remember(sourceId, kind, categoryId, sort, debounced, revision) { mutableStateMapOf<String, IptvProgress>() }
    var total by remember(sourceId, kind, categoryId, sort, debounced, revision) { mutableIntStateOf(-1) }
    var loading by remember(sourceId, kind, categoryId, sort, debounced, revision) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun loadMore() {
        if (loading || (total >= 0 && rows.size >= total)) return
        loading = true
        val offset = rows.size
        scope.launch {
            val page = runCatching {
                repository.vodPage(
                    sourceId, kind, categoryId, sort,
                    descending = sort == IptvVodSort.ADDED || sort == IptvVodSort.RATING || sort == IptvVodSort.YEAR,
                    search = debounced.trim().ifEmpty { null },
                    offset = offset,
                    limit = PAGE,
                )
            }.getOrNull()
            if (page != null && rows.size == offset) {
                rows.addAll(page.rows)
                progress.putAll(page.progress)
                total = page.total
            } else if (page == null) {
                total = rows.size
            }
            loading = false
        }
    }
    LaunchedEffect(rows) { loadMore() }

    val gridState = rememberLazyGridState()
    OnTabReselected { gridState.animateScrollToItem(0) }
    val nearEnd by remember(rows) {
        derivedStateOf {
            val last = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= gridState.layoutInfo.totalItemsCount - 12
        }
    }
    LaunchedEffect(nearEnd, rows.size) { if (nearEnd) loadMore() }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = bottomPadding),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sources.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(sources, key = { it.id }) { s ->
                            IptvPill(s.name, s.id == sourceId, onClick = { pickedSourceId = s.id }, height = 32.dp)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Outlined.Search, null) },
                        placeholder = {
                            Text(
                                stringResource(
                                    if (kind == IptvGroupKind.MOVIE) CommonR.string.fork_iptv_phone_searchMovies else CommonR.string.fork_iptv_phone_searchSeries,
                                ),
                            )
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        modifier = Modifier.weight(1f),
                    )
                    SortMenu(sort) { sort = it }
                }
                if (categories.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item(key = "all") {
                            IptvPill(stringResource(CommonR.string.fork_iptv_phone_all), categoryId == null, onClick = { categoryId = null }, height = 32.dp)
                        }
                        items(categories, key = { it.id }) { c ->
                            IptvPill(c.name, c.id == categoryId, onClick = { categoryId = c.id }, height = 32.dp)
                        }
                    }
                }
            }
        }
        if (continueWatching.isNotEmpty() && categoryId == null && debounced.isBlank()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "cw") {
                Column {
                    SectionTitleSmall(stringResource(CommonR.string.fork_iptv_phone_continueWatching))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(continueWatching, key = { it.sourceId + it.itemId }) { p ->
                            ContinueCard(p, onClick = { onOpen(IptvRoutes.vodPlayer(p.sourceId, p.itemId)) })
                        }
                    }
                }
            }
        }
        items(rows, key = { it.itemId }) { row ->
            PosterCard(
                title = row.name,
                poster = row.poster,
                subtitle = listOfNotNull(row.year?.toString(), row.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) }).joinToString(" · "),
                progress = progress[row.itemId],
                onClick = {
                    onOpen(
                        if (kind == IptvGroupKind.SERIES) IptvRoutes.seriesDetail(row.sourceId, row.itemId)
                        else IptvRoutes.movieDetail(row.sourceId, row.itemId),
                    )
                },
            )
        }
        if (loading) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "loading") {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
        } else if (total == 0) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                Text(stringResource(CommonR.string.fork_iptv_phone_nothingFound), color = IptvDim, modifier = Modifier.padding(24.dp))
            }
        }
    }
}

@Composable
private fun SortMenu(sort: IptvVodSort, onSort: (IptvVodSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.AutoMirrored.Filled.Sort, stringResource(CommonR.string.fork_iptv_phone_sort), tint = SiloOnSurface)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(
                IptvVodSort.PLAYLIST to CommonR.string.fork_iptv_phone_sortDefault,
                IptvVodSort.NAME to CommonR.string.fork_iptv_phone_sortName,
                IptvVodSort.ADDED to CommonR.string.fork_iptv_phone_sortAdded,
                IptvVodSort.RATING to CommonR.string.fork_iptv_phone_sortRating,
                IptvVodSort.YEAR to CommonR.string.fork_iptv_phone_sortYear,
            ).forEach { (s, label) ->
                DropdownMenuItem(
                    text = { Text(stringResource(label), fontWeight = if (s == sort) FontWeight.Bold else FontWeight.Normal) },
                    onClick = {
                        open = false
                        onSort(s)
                    },
                )
            }
        }
    }
}

@Composable
internal fun SectionTitleSmall(text: String) {
    Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = SiloOnSurface, modifier = Modifier.padding(vertical = 6.dp))
}

@Composable
internal fun PosterCard(
    title: String,
    poster: String?,
    subtitle: String,
    progress: IptvProgress?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.clip(RoundedCornerShape(8.dp)).combinedClickableSimple(onClick)) {
        Box {
            IptvLogo(
                url = poster,
                fallback = title,
                contentScale = ContentScale.Crop,
                fallbackSize = 22.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(SiloSurfaceContainerHigh),
            )
            if (progress?.watched == true) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = stringResource(CommonR.string.fork_iptv_phone_watched),
                    tint = SiloOnSurface,
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                )
            } else if (progress != null && progress.durationMs > 0) {
                LinearProgressIndicator(
                    progress = { (progress.positionMs.toFloat() / progress.durationMs).coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp).height(3.dp),
                    drawStopIndicator = {},
                )
            }
        }
        Text(title, fontSize = 13.sp, color = SiloOnSurface, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        if (subtitle.isNotEmpty()) Text(subtitle, fontSize = 11.sp, color = IptvDim, maxLines = 1)
    }
}

@Composable
private fun ContinueCard(p: IptvProgress, onClick: () -> Unit) {
    Column(modifier = Modifier.width(200.dp).clip(RoundedCornerShape(8.dp)).combinedClickableSimple(onClick)) {
        Box {
            IptvLogo(
                url = p.meta[IptvProgressMeta.THUMB],
                fallback = p.meta[IptvProgressMeta.TITLE].orEmpty(),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(SiloSurfaceContainerHigh),
            )
            if (p.durationMs > 0) {
                LinearProgressIndicator(
                    progress = { (p.positionMs.toFloat() / p.durationMs).coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp).height(3.dp),
                    drawStopIndicator = {},
                )
            }
        }
        Text(p.meta[IptvProgressMeta.TITLE].orEmpty(), fontSize = 13.sp, color = SiloOnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        p.meta[IptvProgressMeta.SUBTITLE]?.let { Text(it, fontSize = 11.sp, color = IptvDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableSimple(onClick: () -> Unit): Modifier = this.combinedClickable(onClick = onClick)
