package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.record.IptvRecorderState
import org.siloserver.silo.common.iptv.ui.IptvGuideText
import org.siloserver.silo.tv.ui.theme.FocusedContainer
import org.siloserver.silo.tv.ui.theme.FocusedContent

/**
 * The guide's cursor: a row and an anchor time (the focused cell is the one
 * containing it), and the window's start. Kept in the ViewModel between
 * visits so Back from the player lands on the same cell.
 */
@Stable
class TvGuideCursor(row: Int, anchorSec: Long, viewStartSec: Long) {
    var row by mutableIntStateOf(row)
    var anchorSec by mutableLongStateOf(anchorSec)
    var viewStartSec by mutableLongStateOf(viewStartSec)

    fun jumpTo(sec: Long, minSec: Long, maxSec: Long) {
        val t = sec.coerceIn(minSec, maxSec - 1)
        viewStartSec = TvGuideLayout.windowAtNow(t).coerceAtLeast(TvGuideLayout.floorSlot(minSec))
        anchorSec = t
    }

    fun shiftDays(days: Int, minSec: Long, maxSec: Long) {
        val delta = days * 86_400L
        val view = (viewStartSec + delta).coerceIn(TvGuideLayout.floorSlot(minSec), TvGuideLayout.floorSlot(maxSec - 1))
        anchorSec = (anchorSec + (view - viewStartSec)).coerceIn(minSec, maxSec - 1)
        viewStartSec = view
    }
}

private val ChannelColumnWidth = 210.dp
private val RowHeight = 54.dp
private val HeaderHeight = 30.dp
private const val LongPressRepeats = 1

/**
 * Channels × time. One focusable owns the grid and moves a cursor (so focus
 * is never lost to a cell scrolling away, and thousands of rows stay a plain
 * lazy list); only the rows on screen load their guide.
 *
 * Keys: Left/Right step between programmes, Down steps a row (Up is routed
 * here by the shell through [TvGuideCursor] and the screen), Channel/Page
 * up/down move a page, rewind/fast-forward move two hours, OK opens the
 * programme, holding OK or Menu toggles the channel's favourite.
 */
@OptIn(FlowPreview::class)
@Composable
internal fun TvIptvGuideGrid(
    viewModel: TvLiveTvViewModel,
    state: TvLiveUiState,
    cursor: TvGuideCursor,
    listState: LazyListState,
    focusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onOpen: (IptvShownChannel, IptvProgramme?) -> Unit,
    onToggleFavorite: (IptvShownChannel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val channels = state.channels
    val guide by viewModel.guide.collectAsState()
    val recorderState by viewModel.recorder.state.collectAsState()
    var focused by remember { mutableStateOf(false) }
    val nowSec by produceState(System.currentTimeMillis() / 1000) {
        while (true) {
            delay(20_000)
            value = System.currentTimeMillis() / 1000
        }
    }
    val sourceIds = remember(state.sources) { state.sources.mapTo(HashSet()) { it.id } }
    val cellsOf: (IptvShownChannel) -> List<TvGuideCell> = { ch ->
        guide[ch.ref]?.let { TvGuideLayout.cells(it.programmes, it.fromSec, it.toSec) }.orEmpty()
    }
    val currentChannels by rememberUpdatedState(channels)
    val currentCellsOf by rememberUpdatedState(cellsOf)

    // Load the guide of the rows on screen (and a few around) for the window.
    LaunchedEffect(viewModel, listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()?.index ?: 0
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            Triple(first, last, cursor.viewStartSec) to currentChannels
        }.debounce(120).collect { (pos, rows) ->
            val (first, last, view) = pos
            val refs = rowsWindow(rows.map { it.ref }, first, last)
            val range = TvGuideLayout.loadRange(view)
            viewModel.requestGuide(refs, range.first, range.last)
        }
    }

    // Keep the cursor's row on screen.
    val density = LocalDensity.current
    LaunchedEffect(cursor.row, channels.size) {
        if (channels.isEmpty()) return@LaunchedEffect
        if (cursor.row > channels.lastIndex) cursor.row = channels.lastIndex
        val viewport = listState.layoutInfo.viewportSize.height
        val rowPx = with(density) { RowHeight.toPx() }
        val visible = if (viewport > 0) (viewport / rowPx).toInt() else 6
        TvGuideLayout.scrollTarget(cursor.row, listState.firstVisibleItemIndex, visible)?.let { listState.scrollToItem(it) }
        viewModel.guideRow = cursor.row
    }
    LaunchedEffect(cursor.anchorSec, cursor.viewStartSec) {
        viewModel.guideAnchorSec = cursor.anchorSec
        viewModel.guideViewStartSec = cursor.viewStartSec
    }

    var okDownRepeats by remember { mutableIntStateOf(-1) }
    val pageRows = 6

    fun focusedCell(): TvGuideCell? {
        val ch = currentChannels.getOrNull(cursor.row) ?: return null
        return TvGuideLayout.cellAt(currentCellsOf(ch), cursor.anchorSec)
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val gridWidth = maxWidth - ChannelColumnWidth
        val dpPerSec = gridWidth / TvGuideLayout.SPAN_SEC.toFloat()
        Column(Modifier.fillMaxSize()) {
            TvGuideTimeHeader(cursor.viewStartSec, gridWidth, dpPerSec)
            LazyColumn(
                state = listState,
                userScrollEnabled = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .focusRequester(focusRequester)
                    .onFocusChanged {
                        focused = it.isFocused
                        onFocusChanged(it.isFocused)
                    }
                    .onPreviewKeyEvent { ev ->
                        val code = ev.nativeKeyEvent.keyCode
                        val down = ev.type == KeyEventType.KeyDown
                        val count = currentChannels.size
                        if (count == 0) return@onPreviewKeyEvent false
                        when (code) {
                            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (down && cursor.row < count - 1) cursor.row++
                                true
                            }
                            AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                                // Normally taken by the shell first (see TvLiveTvScreen's up fallback).
                                if (down && cursor.row > 0) {
                                    cursor.row--
                                    true
                                } else {
                                    false
                                }
                            }
                            AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (down) {
                                    focusedCell()?.let { cell ->
                                        TvGuideLayout.moveRight(cell, cursor.viewStartSec, state.guideMaxSec)?.let {
                                            cursor.viewStartSec = it.viewStartSec
                                            cursor.anchorSec = it.anchorSec
                                        }
                                    }
                                }
                                true
                            }
                            AndroidKeyEvent.KEYCODE_DPAD_LEFT -> {
                                if (down) {
                                    val ch = currentChannels.getOrNull(cursor.row)
                                    val cells = ch?.let(currentCellsOf).orEmpty()
                                    focusedCell()?.let { cell ->
                                        TvGuideLayout.moveLeft(
                                            current = cell,
                                            previous = { t -> TvGuideLayout.cellAt(cells, t) },
                                            viewStartSec = cursor.viewStartSec,
                                            minSec = state.guideMinSec,
                                        )?.let {
                                            cursor.viewStartSec = it.viewStartSec
                                            cursor.anchorSec = it.anchorSec
                                        }
                                    }
                                }
                                true
                            }
                            AndroidKeyEvent.KEYCODE_CHANNEL_UP, AndroidKeyEvent.KEYCODE_PAGE_UP -> {
                                if (down) cursor.row = (cursor.row - pageRows).coerceAtLeast(0)
                                true
                            }
                            AndroidKeyEvent.KEYCODE_CHANNEL_DOWN, AndroidKeyEvent.KEYCODE_PAGE_DOWN -> {
                                if (down) cursor.row = (cursor.row + pageRows).coerceAtMost(count - 1)
                                true
                            }
                            AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                                if (down) {
                                    val view = (cursor.viewStartSec + TvGuideLayout.SPAN_SEC)
                                        .coerceAtMost(TvGuideLayout.floorSlot(state.guideMaxSec - 1))
                                    cursor.anchorSec = (cursor.anchorSec + (view - cursor.viewStartSec)).coerceAtMost(state.guideMaxSec - 1)
                                    cursor.viewStartSec = view
                                }
                                true
                            }
                            AndroidKeyEvent.KEYCODE_MEDIA_REWIND -> {
                                if (down) {
                                    val view = (cursor.viewStartSec - TvGuideLayout.SPAN_SEC)
                                        .coerceAtLeast(TvGuideLayout.floorSlot(state.guideMinSec))
                                    cursor.anchorSec = (cursor.anchorSec + (view - cursor.viewStartSec)).coerceAtLeast(state.guideMinSec)
                                    cursor.viewStartSec = view
                                }
                                true
                            }
                            AndroidKeyEvent.KEYCODE_MENU -> {
                                if (!down) currentChannels.getOrNull(cursor.row)?.let(onToggleFavorite)
                                true
                            }
                            AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                val ch = currentChannels.getOrNull(cursor.row)
                                if (down) {
                                    val repeats = ev.nativeKeyEvent.repeatCount
                                    if (repeats == 0) {
                                        okDownRepeats = 0
                                    } else if (okDownRepeats in 0 until LongPressRepeats) {
                                        okDownRepeats = repeats
                                        if (repeats >= LongPressRepeats) ch?.let(onToggleFavorite)
                                    }
                                } else {
                                    if (okDownRepeats in 0 until LongPressRepeats && ch != null) {
                                        onOpen(ch, focusedCell()?.programme)
                                    }
                                    okDownRepeats = -1
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable(),
            ) {
                itemsIndexed(channels, key = { _, ch -> "${ch.ref.sourceId}\u0000${ch.ref.channelId}" }) { index, ch ->
                    val cells = remember(guide[ch.ref]) { cellsOf(ch) }
                    val isCursorRow = index == cursor.row
                    TvGuideRow(
                        channel = ch,
                        cells = cells,
                        loaded = guide.containsKey(ch.ref),
                        viewStartSec = cursor.viewStartSec,
                        gridWidth = gridWidth,
                        dpPerSec = dpPerSec,
                        nowSec = nowSec,
                        focusedCell = if (isCursorRow && focused) TvGuideLayout.cellAt(cells, cursor.anchorSec) else null,
                        isCursorRow = isCursorRow,
                        favorite = ch.ref in state.favoriteRefs,
                        recording = ch.ref.sourceId in sourceIds &&
                            recorderState.isRecordingChannel(ch.ref.sourceId, ch.ref.channelId),
                        recorderState = recorderState,
                    )
                }
            }
        }
        // The now line over the programme area.
        TvGuideLayout.visibleSpan(TvGuideCell(nowSec, nowSec + 1, null), cursor.viewStartSec)?.let { (offset, _) ->
            Box(
                Modifier
                    .offset(x = ChannelColumnWidth + dpPerSec * offset.toFloat())
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(IptvLiveRed),
            )
        }
    }
}

@Composable
private fun TvGuideTimeHeader(viewStartSec: Long, gridWidth: Dp, dpPerSec: Dp) {
    Row(Modifier.fillMaxWidth().height(HeaderHeight), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = remember(viewStartSec) { tvGuideDayLabel(viewStartSec) },
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(ChannelColumnWidth).padding(start = 6.dp),
            maxLines = 1,
        )
        Box(Modifier.width(gridWidth).fillMaxHeight()) {
            TvGuideLayout.slotLabels(viewStartSec).forEach { slot ->
                val offset = (slot - viewStartSec).coerceAtLeast(0)
                Text(
                    text = IptvGuideText.clock(slot),
                    color = IptvMuted,
                    style = IptvSmallText,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset(x = dpPerSec * offset.toFloat() + 6.dp),
                )
            }
        }
    }
}

/** The weekday and date of a window ("Tue 16 Dec"). */
internal fun tvGuideDayLabel(sec: Long): String =
    java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(java.util.Date(sec * 1000))

@Composable
private fun TvGuideRow(
    channel: IptvShownChannel,
    cells: List<TvGuideCell>,
    loaded: Boolean,
    viewStartSec: Long,
    gridWidth: Dp,
    dpPerSec: Dp,
    nowSec: Long,
    focusedCell: TvGuideCell?,
    isCursorRow: Boolean,
    favorite: Boolean,
    recording: Boolean,
    recorderState: IptvRecorderState,
) {
    Row(Modifier.fillMaxWidth().height(RowHeight).padding(vertical = 2.dp)) {
        // Channel column.
        Row(
            modifier = Modifier
                .width(ChannelColumnWidth)
                .fillMaxHeight()
                .padding(end = 4.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (isCursorRow) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.04f))
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(channel.number, color = IptvMuted, style = IptvSmallText, maxLines = 1, modifier = Modifier.width(34.dp))
            TvIptvChannelLogo(channel.channel.logo, "", 30.dp)
            Text(
                channel.channel.name,
                color = Color.White,
                style = IptvSmallText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (recording) TvIptvRecBadge()
            if (favorite) Icon(Icons.Filled.Star, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
        }
        // Programmes.
        Box(Modifier.width(gridWidth).fillMaxHeight()) {
            val shown = if (cells.isEmpty() && focusedCell != null) listOf(focusedCell) else cells
            for (cell in shown) {
                val span = TvGuideLayout.visibleSpan(cell, viewStartSec) ?: continue
                TvGuideCellBox(
                    cell = cell,
                    channel = channel,
                    loaded = loaded,
                    focused = focusedCell != null && cell.startSec == focusedCell.startSec,
                    nowSec = nowSec,
                    recorded = cell.programme != null && recorderState.active.any {
                        it.sourceId == channel.ref.sourceId && it.channelId == channel.ref.channelId && it.startSec == cell.programme.startSec
                    },
                    modifier = Modifier
                        .offset(x = dpPerSec * span.first.toFloat())
                        .width(dpPerSec * span.second.toFloat())
                        .fillMaxHeight()
                        .padding(end = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun TvGuideCellBox(
    cell: TvGuideCell,
    channel: IptvShownChannel,
    loaded: Boolean,
    focused: Boolean,
    nowSec: Long,
    recorded: Boolean,
    modifier: Modifier,
) {
    val p = cell.programme
    val past = cell.stopSec <= nowSec
    val airing = cell.startSec <= nowSec && nowSec < cell.stopSec
    val shape = RoundedCornerShape(6.dp)
    val bg = when {
        focused -> FocusedContainer
        p == null -> Color.White.copy(alpha = 0.03f)
        airing -> IptvCellNow
        else -> IptvCellBg
    }
    val fg = if (focused) FocusedContent else Color.White.copy(alpha = if (past && p != null) 0.55f else 1f)
    Box(
        modifier
            .clip(shape)
            .background(bg)
            .then(if (focused) Modifier.border(2.dp, Color.White, shape) else Modifier)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (recorded) {
                    TvIptvRecBadge()
                    Spacer(Modifier.width(4.dp))
                }
                if (past && p != null && channel.channel.hasCatchup) {
                    Icon(Icons.Filled.History, contentDescription = null, tint = fg, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = p?.title ?: if (loaded) stringResource(CommonR.string.fork_iptv_player_noGuide) else "",
                    color = if (p == null && !focused) IptvMuted.copy(alpha = 0.5f) else fg,
                    style = IptvSmallText,
                    fontWeight = if (p != null) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (p != null) {
                Text(
                    text = IptvGuideText.span(p),
                    color = fg.copy(alpha = 0.7f),
                    style = IptvSmallText,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}
