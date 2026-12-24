package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.android.ui.theme.SiloSurfaceContainer
import org.siloserver.silo.android.ui.theme.SiloSurfaceContainerHigh
import org.siloserver.silo.android.ui.navigation.OnTabReselected
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.record.IptvRecorderState
import org.siloserver.silo.common.iptv.ui.IptvGuideText

private val ChannelColumnWidth = 112.dp
private val GuideRowHeight = 64.dp
private val TimeHeaderHeight = 28.dp
private val DpPerMinute = 4.dp
internal val LiveRed = Color(0xFFE53935)

/** Current time in epoch seconds, ticking every [periodMs]. */
@Composable
internal fun rememberNowSec(periodMs: Long = 30_000): Long {
    val now by produceState(System.currentTimeMillis() / 1000) {
        while (true) {
            delay(periodMs)
            value = System.currentTimeMillis() / 1000
        }
    }
    return now
}

/**
 * The guide grid: channels (number, logo, name) down, time across. One
 * [ScrollState] drives the time header and every row, so they scroll together;
 * the channel column is part of each row, so it follows vertical scrolling.
 * Only cells in (or near) the viewport are composed.
 */
@OptIn(ExperimentalFoundationApi::class, kotlinx.coroutines.FlowPreview::class)
@Composable
internal fun LiveTvGuide(
    channels: List<IptvShownChannel>,
    viewModel: LiveTvViewModel,
    state: LiveTvState,
    recorderState: IptvRecorderState,
    pastDays: Int,
    futureDays: Int,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onPlay: (IptvShownChannel) -> Unit,
    onProgramme: (IptvShownChannel, IptvProgramme) -> Unit,
    onToggleFavorite: (IptvShownChannel) -> Unit,
) {
    val nowSec = rememberNowSec()
    val dayOffset by viewModel.dayOffset.collectAsState()
    val window = remember(dayOffset, nowSec / 3600) { GuideLayout.dayWindow(nowSec, dayOffset) }
    val windowStart = window.first
    val windowEnd = window.last + 1
    val density = LocalDensity.current
    val pxPerSec = with(density) { DpPerMinute.toPx() } / 60f
    val totalWidth = DpPerMinute * ((windowEnd - windowStart) / 60f)
    val hState = rememberScrollState()
    val listState = rememberLazyListState()
    OnTabReselected { listState.animateScrollToItem(0) }
    val scope = rememberCoroutineScope()

    // Show "now" on today; the morning on another day.
    LaunchedEffect(windowStart) {
        val target = if (nowSec in windowStart until windowEnd) GuideLayout.nowScrollSec(nowSec, windowStart, windowEnd) else windowStart + 8 * 3600
        hState.scrollTo(((target - windowStart) * pxPerSec).toInt())
    }

    // Load the guide for the rows on screen (and a few around).
    val currentChannels by androidx.compose.runtime.rememberUpdatedState(channels)
    LaunchedEffect(listState, window) {
        snapshotFlow {
            val info = listState.layoutInfo.visibleItemsInfo
            (info.firstOrNull()?.index ?: 0) to (info.lastOrNull()?.index ?: 0)
        }.distinctUntilChanged().debounce(150).collect { (first, last) ->
            val list = currentChannels
            if (list.isEmpty()) return@collect
            val from = (first - 4).coerceAtLeast(0)
            val to = (last + 8).coerceAtMost(list.lastIndex)
            if (from > to) return@collect
            viewModel.loadSchedule(list.subList(from, to + 1).map { it.ref }, window)
        }
    }
    LaunchedEffect(channels, window) {
        // A new filter or day: the first rows load at once.
        val list = channels.take(20).map { it.ref }
        if (list.isNotEmpty()) viewModel.loadSchedule(list, window)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        GuideControls(
            dayOffset = dayOffset,
            nowSec = nowSec,
            pastDays = pastDays,
            futureDays = futureDays,
            onDay = viewModel::selectDay,
            onNow = {
                if (dayOffset != 0) {
                    viewModel.selectDay(0)
                } else {
                    scope.launch {
                        hState.animateScrollTo(((GuideLayout.nowScrollSec(nowSec, windowStart, windowEnd) - windowStart) * pxPerSec).toInt())
                    }
                }
            },
            onStep = { hours ->
                scope.launch { hState.animateScrollTo(hState.value + (hours * 3600 * pxPerSec).toInt()) }
            },
        )
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val viewportPx = with(density) { (maxWidth - ChannelColumnWidth).toPx() }.coerceAtLeast(1f)
            val slotPx = GuideLayout.SLOT_SEC * pxPerSec
            val firstSlot by remember(slotPx) { derivedStateOf { (hState.value / slotPx).toInt() } }
            val slotsInView = (viewportPx / slotPx).toInt() + 2
            val visibleFrom = windowStart + (firstSlot - 1L) * GuideLayout.SLOT_SEC
            val visibleTo = windowStart + (firstSlot + slotsInView + 1L) * GuideLayout.SLOT_SEC

            Column(modifier = Modifier.fillMaxSize()) {
                // Time header.
                Row(modifier = Modifier.fillMaxWidth().height(TimeHeaderHeight)) {
                    Spacer(modifier = Modifier.width(ChannelColumnWidth))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clipToBounds()
                            .horizontalScroll(hState),
                    ) {
                        Box(modifier = Modifier.width(totalWidth).fillMaxHeight()) {
                            for (slot in GuideLayout.slots(maxOf(windowStart, visibleFrom), minOf(windowEnd, visibleTo))) {
                                val x = DpPerMinute * ((slot - windowStart) / 60f)
                                Text(
                                    text = IptvGuideText.clock(slot),
                                    fontSize = 12.sp,
                                    color = IptvDim,
                                    modifier = Modifier.offset(x = x + 4.dp).align(Alignment.CenterStart),
                                )
                            }
                        }
                    }
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = bottomPadding),
                    ) {
                        items(channels, key = { "${it.channel.sourceId}\u0000${it.channel.id}" }) { channel ->
                            GuideRow(
                                channel = channel,
                                programmes = viewModel.schedule[channel.ref],
                                windowStart = windowStart,
                                windowEnd = windowEnd,
                                visibleFrom = visibleFrom,
                                visibleTo = visibleTo,
                                totalWidth = totalWidth,
                                hState = hState,
                                nowSec = nowSec,
                                state = state,
                                recording = recorderState.isRecordingChannel(channel.channel.sourceId, channel.channel.id),
                                favorite = channel.ref in state.favoriteRefs,
                                onPlay = { onPlay(channel) },
                                onToggleFavorite = { onToggleFavorite(channel) },
                                onProgramme = { onProgramme(channel, it) },
                            )
                        }
                    }
                    // The now line, drawn over the rows (reads the scroll only when drawing).
                    if (nowSec in windowStart until windowEnd) {
                        val colPx = with(density) { ChannelColumnWidth.toPx() }
                        val nowPx = (nowSec - windowStart) * pxPerSec
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawWithContent {
                                    val x = colPx + nowPx - hState.value
                                    if (x >= colPx && x <= size.width) {
                                        drawLine(LiveRed, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
                                    }
                                },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideControls(
    dayOffset: Int,
    nowSec: Long,
    pastDays: Int,
    futureDays: Int,
    onDay: (Int) -> Unit,
    onNow: () -> Unit,
    onStep: (Int) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            TextButton(onClick = { menu = true }) {
                Text(dayLabel(dayOffset, nowSec), color = SiloOnSurface, fontWeight = FontWeight.SemiBold)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = SiloOnSurface)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (offset in GuideLayout.dayOffsets(pastDays, futureDays)) {
                    DropdownMenuItem(
                        text = { Text(dayLabel(offset, nowSec)) },
                        onClick = {
                            menu = false
                            onDay(offset)
                        },
                    )
                }
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        IconButton(onClick = { onStep(-2) }) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(CommonR.string.fork_iptv_phone_guideEarlier),
                tint = SiloOnSurface,
            )
        }
        TextButton(onClick = onNow) { Text(stringResource(CommonR.string.fork_iptv_phone_guideNow), color = SiloOnSurface) }
        IconButton(onClick = { onStep(2) }) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(CommonR.string.fork_iptv_phone_guideLater),
                tint = SiloOnSurface,
            )
        }
    }
}

@Composable
internal fun dayLabel(offset: Int, nowSec: Long): String = when (offset) {
    0 -> stringResource(CommonR.string.fork_iptv_phone_today)
    1 -> stringResource(CommonR.string.fork_iptv_phone_tomorrow)
    -1 -> stringResource(CommonR.string.fork_iptv_phone_yesterday)
    else -> {
        val start = GuideLayout.dayStartSec(nowSec, offset)
        android.text.format.DateFormat.format("EEE d MMM", Date(start * 1000)).toString()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GuideRow(
    channel: IptvShownChannel,
    programmes: List<IptvProgramme>?,
    windowStart: Long,
    windowEnd: Long,
    visibleFrom: Long,
    visibleTo: Long,
    totalWidth: androidx.compose.ui.unit.Dp,
    hState: ScrollState,
    nowSec: Long,
    state: LiveTvState,
    recording: Boolean,
    favorite: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onProgramme: (IptvProgramme) -> Unit,
) {
    val cells = remember(programmes, windowStart, windowEnd) {
        GuideLayout.cells(programmes.orEmpty(), windowStart, windowEnd)
    }
    Row(modifier = Modifier.fillMaxWidth().height(GuideRowHeight)) {
        // Channel cell.
        Row(
            modifier = Modifier
                .width(ChannelColumnWidth)
                .fillMaxHeight()
                .padding(2.dp)
                .background(SiloSurfaceContainer, RoundedCornerShape(6.dp))
                .combinedClickable(onClick = onPlay, onLongClick = onToggleFavorite)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.width(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(channel.number, fontSize = 11.sp, color = IptvDim, maxLines = 1)
                if (favorite) Icon(Icons.Filled.Star, null, tint = Color(0xFFFFC107), modifier = Modifier.size(12.dp))
                if (recording) Box(Modifier.size(8.dp).background(LiveRed, CircleShape))
            }
            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                IptvLogo(
                    url = channel.channel.logo,
                    fallback = channel.channel.name,
                    modifier = Modifier.size(width = 56.dp, height = 30.dp),
                )
                Text(
                    channel.channel.name,
                    fontSize = 10.sp,
                    color = SiloOnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // Programme strip.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clipToBounds()
                .horizontalScroll(hState),
        ) {
            Box(modifier = Modifier.width(totalWidth).fillMaxHeight()) {
                for (cell in GuideLayout.visible(cells, visibleFrom, visibleTo)) {
                    val x = DpPerMinute * ((cell.startSec - windowStart) / 60f)
                    val w = DpPerMinute * ((cell.stopSec - cell.startSec) / 60f)
                    GuideCellBox(
                        cell = cell,
                        nowSec = nowSec,
                        catchup = channel.channel.hasCatchup,
                        recording = cell.programme != null &&
                            state.recordingFor(channel.channel.sourceId, channel.channel.id, cell.programme.startSec) != null,
                        reminder = cell.programme != null &&
                            state.hasReminder(channel.channel.sourceId, channel.channel.id, cell.programme.startSec),
                        modifier = Modifier
                            .offset { IntOffset(x.roundToPx(), 0) }
                            .width(w)
                            .fillMaxHeight(),
                        onClick = {
                            val p = cell.programme
                            if (p != null) onProgramme(p) else if (nowSec in cell.startSec until cell.stopSec) onPlay()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun GuideCellBox(
    cell: GuideCell,
    nowSec: Long,
    catchup: Boolean,
    recording: Boolean,
    reminder: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val p = cell.programme
    val past = cell.stopSec <= nowSec
    val onNow = nowSec in cell.startSec until cell.stopSec
    val background = when {
        p == null -> SiloSurfaceContainer.copy(alpha = 0.4f)
        onNow -> SiloSurfaceContainerHigh
        else -> SiloSurfaceContainer
    }
    Box(
        modifier = modifier
            .padding(2.dp)
            .background(background, RoundedCornerShape(6.dp))
            .border(
                width = if (onNow) 1.dp else 0.dp,
                color = if (onNow) Color.White.copy(alpha = 0.25f) else Color.Transparent,
                shape = RoundedCornerShape(6.dp),
            )
            .clickable(onClick = onClick)
            .alpha(if (past && !(catchup && p != null)) 0.45f else if (past) 0.7f else 1f)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        if (p != null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (recording) {
                        Box(Modifier.size(7.dp).background(LiveRed, CircleShape))
                        Spacer(Modifier.width(4.dp))
                    }
                    if (reminder) {
                        Icon(Icons.Outlined.NotificationsActive, null, tint = SiloOnSurface, modifier = Modifier.size(12.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        p.title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SiloOnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    IptvGuideText.span(p),
                    fontSize = 11.sp,
                    color = IptvDim,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}
