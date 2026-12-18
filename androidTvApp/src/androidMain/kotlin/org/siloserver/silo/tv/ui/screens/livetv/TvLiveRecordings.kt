package org.siloserver.silo.tv.ui.screens.livetv

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvRecording
import org.siloserver.silo.common.iptv.IptvRecordingRule
import org.siloserver.silo.common.iptv.IptvRecordingState
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.record.IptvRecorder
import org.siloserver.silo.common.iptv.record.IptvSeriesRules
import org.siloserver.silo.common.iptv.ui.IptvGuideText
import org.siloserver.silo.tv.ui.components.TvDialogActionStyle
import org.siloserver.silo.tv.ui.theme.FocusedContent

private sealed class RecEntry {
    abstract val key: String

    data class Header(val title: Int) : RecEntry() { override val key = "h$title" }
    data class Rec(val recording: IptvRecording) : RecEntry() { override val key = "r${recording.id}" }
    data class Rule(val rule: IptvRecordingRule) : RecEntry() { override val key = "s${rule.id}" }
}

/** Recordings: running, scheduled, recorded, failed, and the series rules. */
@Composable
internal fun TvLiveRecordings(
    viewModel: TvLiveTvViewModel,
    state: TvLiveUiState,
    listState: LazyListState,
    firstFocusRequester: FocusRequester,
    onFocusedIndex: (Int) -> Unit,
    restoreIndex: Int,
    modifier: Modifier = Modifier,
) {
    val recorder: IptvRecorder = koinInject()
    val rules: IptvSeriesRules = koinInject()
    val recorderState by recorder.state.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var selected by remember { mutableStateOf<RecEntry?>(null) }
    var editing by remember { mutableStateOf<IptvRecordingRule?>(null) }

    val entries = remember(state.recordings, state.rules) {
        buildList {
            fun section(title: Int, list: List<IptvRecording>) {
                if (list.isEmpty()) return
                add(RecEntry.Header(title))
                list.forEach { add(RecEntry.Rec(it)) }
            }
            section(CommonR.string.fork_iptv_rec_stateRecording, state.recordings.filter { it.state == IptvRecordingState.RECORDING })
            section(CommonR.string.fork_iptv_rec_stateScheduled, state.recordings.filter { it.state == IptvRecordingState.SCHEDULED }.sortedBy { it.startSec })
            section(CommonR.string.fork_iptv_rec_stateCompleted, state.recordings.filter { it.state == IptvRecordingState.COMPLETED })
            section(CommonR.string.fork_iptv_rec_stateFailed, state.recordings.filter { it.state == IptvRecordingState.FAILED })
            if (state.rules.isNotEmpty()) {
                add(RecEntry.Header(CommonR.string.fork_iptv_tv_seriesRules))
                state.rules.forEach { add(RecEntry.Rule(it)) }
            }
        }
    }
    if (entries.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(CommonR.string.fork_iptv_tv_noRecordings), color = IptvMuted, fontSize = 16.sp)
        }
        return
    }
    val focusables = entries.withIndex().filter { it.value !is RecEntry.Header }.map { it.index }
    val restoreAt = focusables.firstOrNull { it == restoreIndex } ?: focusables.firstOrNull() ?: -1
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(bottom = 40.dp),
    ) {
        items(entries.size, key = { entries[it].key }) { index ->
            when (val e = entries[index]) {
                is RecEntry.Header -> Text(
                    stringResource(e.title),
                    color = IptvMuted,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 6.dp, top = 10.dp, bottom = 2.dp),
                )
                is RecEntry.Rec -> {
                    val r = e.recording
                    val bytes = recorderState.active.firstOrNull { it.id == r.id }?.bytes ?: r.bytes
                    TvIptvListRow(
                        onClick = { selected = e },
                        focusRequester = firstFocusRequester.takeIf { index == restoreAt },
                        onFocused = { onFocusedIndex(index) },
                    ) { focused ->
                        val fg = if (focused) FocusedContent else Color.White
                        if (r.state == IptvRecordingState.RECORDING) TvIptvRecBadge()
                        Column(Modifier.weight(1f)) {
                            Text(r.title, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val line = buildString {
                                append(tvGuideDayLabel(r.startSec))
                                append("  ")
                                append(IptvGuideText.clock(r.startSec))
                                append(" – ")
                                append(IptvGuideText.clock(r.stopSec))
                                r.channelName?.let { append(" · ").append(it) }
                                if (bytes > 0) append(" · ").append(Formatter.formatShortFileSize(context, bytes))
                            }
                            Text(line, color = fg.copy(alpha = 0.65f), style = IptvSmallText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (r.state == IptvRecordingState.FAILED) {
                            IptvRecorder.errorText(r.error)?.let {
                                Text(stringResource(it), color = fg.copy(alpha = 0.7f), style = IptvSmallText, maxLines = 2, modifier = Modifier.fillMaxWidth(0.35f))
                            }
                        }
                    }
                }
                is RecEntry.Rule -> {
                    val rule = e.rule
                    TvIptvListRow(
                        onClick = { selected = e },
                        focusRequester = firstFocusRequester.takeIf { index == restoreAt },
                        onFocused = { onFocusedIndex(index) },
                    ) { focused ->
                        val fg = if (focused) FocusedContent else Color.White
                        Column(Modifier.weight(1f)) {
                            Text(rule.title, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(ruleSummary(rule), color = fg.copy(alpha = 0.65f), style = IptvSmallText, maxLines = 1)
                        }
                    }
                }
            }
        }
    }

    editing?.let { rule ->
        TvIptvSeriesRuleDialog(
            title = rule.title,
            initialAnyChannel = rule.anyChannel,
            initialNewOnly = rule.newOnly,
            initialKeepLast = rule.keepLast,
            onSave = { any, newOnly, keep ->
                editing = null
                scope.launch {
                    runCatching { rules.update(rule.copy(anyChannel = any, newOnly = newOnly, keepLast = keep)) }
                    viewModel.reload()
                }
            },
            onDismiss = { editing = null },
        )
    }

    when (val e = selected) {
        is RecEntry.Rec -> {
            val r = e.recording
            val close = { selected = null }
            val actions = buildList {
                if (r.state == IptvRecordingState.COMPLETED || r.state == IptvRecordingState.RECORDING ||
                    (r.state == IptvRecordingState.FAILED && r.bytes > 0)
                ) {
                    add(TvIptvAction(stringResource(CommonR.string.fork_iptv_player_play), TvDialogActionStyle.Primary) {
                        close()
                        TvIptvNav.open(IptvRoutes.recordingPlayer(r.id))
                    })
                }
                when (r.state) {
                    IptvRecordingState.RECORDING -> add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_stopRecording), TvDialogActionStyle.Destructive) {
                        close()
                        scope.launch { recorder.stop(r.id); viewModel.reload() }
                    })
                    IptvRecordingState.SCHEDULED -> add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_cancelRecording), TvDialogActionStyle.Destructive) {
                        close()
                        scope.launch { recorder.stop(r.id); viewModel.reload() }
                    })
                    else -> add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_delete), TvDialogActionStyle.Destructive) {
                        close()
                        scope.launch { recorder.delete(r.id); viewModel.reload() }
                    })
                }
                add(TvIptvAction(stringResource(CommonR.string.fork_iptv_player_close), onClick = close))
            }
            TvIptvActionDialog(
                title = r.title,
                message = stringResource(IptvRecorder.stateText(r.state)) +
                    (IptvRecorder.errorText(r.error)?.let { " · " + stringResource(it) } ?: ""),
                actions = actions,
                onDismiss = close,
            )
        }
        is RecEntry.Rule -> {
            val rule = e.rule
            val close = { selected = null }
            TvIptvActionDialog(
                title = rule.title,
                message = ruleSummary(rule),
                actions = listOf(
                    TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_editRule)) { close(); editing = rule },
                    TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_deleteRule), TvDialogActionStyle.Destructive) {
                        close()
                        scope.launch { runCatching { rules.delete(rule.id) }; viewModel.reload() }
                    },
                    TvIptvAction(stringResource(CommonR.string.fork_iptv_player_close), onClick = close),
                ),
                onDismiss = close,
            )
        }
        else -> Unit
    }
}

@Composable
private fun ruleSummary(rule: IptvRecordingRule): String = buildList {
    add(if (rule.anyChannel) stringResource(CommonR.string.fork_iptv_tv_anyChannel) else rule.channelName.orEmpty())
    if (rule.newOnly) add(stringResource(CommonR.string.fork_iptv_tv_newOnly))
    if (rule.keepLast > 0) add(stringResource(CommonR.string.fork_iptv_tv_keepLastN, rule.keepLast))
}.filter { it.isNotBlank() }.joinToString(" · ")
