package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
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
import org.siloserver.silo.tv.ui.components.TvFilterChip
import org.siloserver.silo.tv.ui.components.TvTextInputDialog

data class TvVodUiState(
    val sourceId: String? = null,
    val categories: List<IptvGroup> = emptyList(),
    val categoryId: String? = null,
    val sort: IptvVodSort = IptvVodSort.PLAYLIST,
    val search: String? = null,
    val rows: List<IptvVodRow> = emptyList(),
    val total: Int = 0,
    val progress: Map<String, IptvProgress> = emptyMap(),
    val continueWatching: List<IptvProgress> = emptyList(),
    val loading: Boolean = true,
)

/** One VOD kind's browsing state (paged with [IptvRepository.vodPage]). */
class TvIptvVodViewModel(private val repository: IptvRepository, val kind: IptvGroupKind) : ViewModel() {
    private val _state = MutableStateFlow(TvVodUiState())
    val state: StateFlow<TvVodUiState> = _state.asStateFlow()
    private var job: Job? = null
    var focusIndex = 0

    init {
        viewModelScope.launch { repository.dataRevision.collect { if (_state.value.sourceId != null) load(reset = false) } }
    }

    fun setSources(sources: List<IptvSource>) {
        val current = _state.value.sourceId
        if (current != null && sources.any { it.id == current }) return
        val first = sources.firstOrNull()?.id ?: return
        _state.update { it.copy(sourceId = first, categoryId = null) }
        load(reset = true)
    }

    fun setSource(id: String) { _state.update { it.copy(sourceId = id, categoryId = null) }; load(reset = true) }
    fun setCategory(id: String?) { _state.update { it.copy(categoryId = id) }; load(reset = true) }
    fun cycleSort() {
        val next = IptvVodSort.entries[(_state.value.sort.ordinal + 1) % IptvVodSort.entries.size]
        _state.update { it.copy(sort = next) }
        load(reset = true)
    }
    fun setSearch(q: String?) { _state.update { it.copy(search = q?.trim()?.ifEmpty { null }) }; load(reset = true) }

    private fun load(reset: Boolean) {
        val s = _state.value
        val sourceId = s.sourceId ?: return
        job?.cancel()
        job = viewModelScope.launch {
            if (reset) _state.update { it.copy(loading = true, rows = emptyList()) }
            val categories = repository.vodCategories(sourceId, kind)
            val limit = if (reset) PAGE else _state.value.rows.size.coerceAtLeast(PAGE)
            val page = repository.vodPage(sourceId, kind, s.categoryId, s.sort, descending = s.sort != IptvVodSort.NAME && s.sort != IptvVodSort.PLAYLIST, search = s.search, offset = 0, limit = limit)
            val prefix = if (kind == IptvGroupKind.MOVIE) "m" else "e"
            val cw = repository.continueWatching(20).filter { it.sourceId == sourceId && it.itemId.startsWith(prefix) }
            _state.update {
                it.copy(categories = categories, rows = page.rows, total = page.total, progress = page.progress, continueWatching = cw, loading = false)
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        val sourceId = s.sourceId ?: return
        if (s.rows.size >= s.total || job?.isActive == true) return
        job = viewModelScope.launch {
            val page = repository.vodPage(sourceId, kind, s.categoryId, s.sort, descending = s.sort != IptvVodSort.NAME && s.sort != IptvVodSort.PLAYLIST, search = s.search, offset = s.rows.size, limit = PAGE)
            _state.update { it.copy(rows = it.rows + page.rows, total = page.total, progress = it.progress + page.progress) }
        }
    }

    companion object {
        const val PAGE = 60
    }
}

/**
 * Movies or Series: source and category chips, sort and search, a Continue
 * Watching row, then the poster grid (paged as it scrolls).
 */
@Composable
internal fun TvLiveVod(
    kind: IptvGroupKind,
    sources: List<IptvSource>,
    gridState: LazyGridState,
    firstFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val repository: IptvRepository = koinInject()
    val vm: TvIptvVodViewModel = viewModel(key = "iptv-vod-${kind.id}") { TvIptvVodViewModel(repository, kind) }
    val state by vm.state.collectAsState()
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(sources) { vm.setSources(sources) }
    LaunchedEffect(gridState, state.rows.size, state.total) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (last >= gridState.layoutInfo.totalItemsCount - 12) vm.loadMore()
        }
    }
    val sortLabel = stringResource(
        when (state.sort) {
            IptvVodSort.PLAYLIST -> CommonR.string.fork_iptv_tv_sortDefault
            IptvVodSort.NAME -> CommonR.string.fork_iptv_tv_sortName
            IptvVodSort.ADDED -> CommonR.string.fork_iptv_tv_sortAdded
            IptvVodSort.RATING -> CommonR.string.fork_iptv_tv_sortRating
            IptvVodSort.YEAR -> CommonR.string.fork_iptv_tv_sortYear
        },
    )
    val searchLabel = stringResource(CommonR.string.fork_iptv_tv_search)
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(132.dp),
        modifier = modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 40.dp, top = 4.dp, start = 4.dp, end = 4.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "controls") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                item {
                    TvFilterChip(
                        text = "${stringResource(CommonR.string.fork_iptv_tv_sort)}: $sortLabel",
                        selected = false,
                        onClick = vm::cycleSort,
                        modifier = Modifier.focusRequester(firstFocusRequester),
                    )
                }
                item {
                    TvFilterChip(text = state.search?.let { "$searchLabel: $it" } ?: searchLabel, selected = state.search != null, onClick = { searching = true })
                }
                if (sources.size > 1) {
                    items(sources, key = { "src-${it.id}" }) { s ->
                        TvFilterChip(text = s.name, selected = s.id == state.sourceId, onClick = { vm.setSource(s.id) })
                    }
                }
            }
        }
        if (state.categories.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "categories") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { TvFilterChip(text = stringResource(CommonR.string.fork_iptv_tv_all), selected = state.categoryId == null, onClick = { vm.setCategory(null) }) }
                    items(state.categories, key = { "cat-${it.id}" }) { c ->
                        TvFilterChip(text = c.name, selected = c.id == state.categoryId, onClick = { vm.setCategory(c.id) })
                    }
                }
            }
        }
        if (state.continueWatching.isNotEmpty() && state.search == null && state.categoryId == null) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "cw") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TvIptvTitle(stringResource(CommonR.string.fork_iptv_tv_continueWatching))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
                        items(state.continueWatching, key = { "cw-${it.itemId}" }) { p ->
                            TvIptvPosterCard(
                                title = p.meta[IptvProgressMeta.TITLE] ?: p.itemId,
                                subtitle = p.meta[IptvProgressMeta.SUBTITLE],
                                image = p.meta[IptvProgressMeta.THUMB],
                                progress = if (p.durationMs > 0) p.positionMs.toFloat() / p.durationMs else null,
                                width = 200.dp,
                                aspect = 16f / 9f,
                                onClick = { TvIptvNav.open(IptvRoutes.vodPlayer(p.sourceId, p.itemId)) },
                            )
                        }
                    }
                }
            }
        }
        if (!state.loading && state.rows.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                Text(stringResource(CommonR.string.fork_iptv_tv_nothingHere), color = IptvMuted, fontSize = 16.sp, modifier = Modifier.padding(24.dp))
            }
        }
        itemsIndexed(state.rows, key = { _, r -> "row-${r.itemId}" }) { index, row ->
            val p = state.progress[row.itemId]
            TvIptvPosterCard(
                title = row.name,
                subtitle = listOfNotNull(row.year?.toString(), row.rating?.let { "★ %.1f".format(it) }).joinToString(" · ").ifBlank { null },
                image = row.poster,
                progress = p?.takeIf { it.durationMs > 0 && !it.watched }?.let { it.positionMs.toFloat() / it.durationMs },
                watched = p?.watched == true,
                width = 132.dp,
                aspect = 2f / 3f,
                onFocused = { vm.focusIndex = index },
                onClick = {
                    val sid = row.sourceId
                    TvIptvNav.open(
                        if (kind == IptvGroupKind.SERIES) IptvRoutes.seriesDetail(sid, row.itemId) else IptvRoutes.movieDetail(sid, row.itemId),
                    )
                },
            )
        }
    }
    if (searching) {
        TvTextInputDialog(
            title = searchLabel,
            label = searchLabel,
            confirmLabel = searchLabel,
            initialValue = state.search.orEmpty(),
            allowBlank = true,
            onConfirm = { searching = false; vm.setSearch(it) },
            onDismiss = { searching = false },
        )
    }
}

/** A poster (or still) card with title, a progress bar and a watched tick. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun TvIptvPosterCard(
    title: String,
    subtitle: String?,
    image: String?,
    width: Dp,
    aspect: Float,
    onClick: () -> Unit,
    progress: Float? = null,
    watched: Boolean = false,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit = {},
) {
    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
            border = ClickableSurfaceDefaults.border(
                focusedBorder = Border(BorderStroke(2.dp, Color.White), shape = RoundedCornerShape(8.dp)),
            ),
            colors = ClickableSurfaceDefaults.colors(containerColor = Color.White.copy(alpha = 0.06f), focusedContainerColor = Color.White.copy(alpha = 0.10f)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            modifier = Modifier
                .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
                .width(width)
                .height(width / aspect)
                .onFocusChanged { if (it.isFocused) onFocused() },
        ) {
            Box(Modifier.fillMaxSize()) {
                if (!image.isNullOrBlank()) {
                    AsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Text(title, color = IptvMuted, style = IptvSmallText, modifier = Modifier.align(Alignment.Center).padding(8.dp), maxLines = 4)
                }
                if (progress != null) {
                    TvIptvBar(progress, Color.White, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp))
                }
                if (watched) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                    ) { Text("✓", color = Color.White, style = IptvSmallText) }
                }
            }
        }
        Text(title, color = Color.White, style = IptvSmallText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (subtitle != null) Text(subtitle, color = IptvMuted, style = IptvSmallText, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
