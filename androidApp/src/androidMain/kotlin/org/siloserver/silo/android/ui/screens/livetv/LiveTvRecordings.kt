package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.android.ui.components.SiloConfirmDialog
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.android.ui.navigation.OnTabReselected
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvRecording
import org.siloserver.silo.common.iptv.IptvRecordingRule
import org.siloserver.silo.common.iptv.IptvRecordingState
import org.siloserver.silo.common.iptv.record.IptvRecorder
import org.siloserver.silo.common.iptv.record.IptvRecorderState
import org.siloserver.silo.common.iptv.ui.IptvGuideText

/** Recordings: Scheduled (and running), Recorded, Failed, Series rules. */
@Composable
internal fun LiveTvRecordings(
    state: LiveTvState,
    recorderState: IptvRecorderState,
    viewModel: LiveTvViewModel,
    bottomPadding: Dp,
    onPlayRecording: (IptvRecording) -> Unit,
) {
    val scheduled = state.recordings.filter { it.state == IptvRecordingState.SCHEDULED || it.state == IptvRecordingState.RECORDING }
        .sortedBy { it.startSec }
    val recorded = state.recordings.filter { it.state == IptvRecordingState.COMPLETED }
    val failed = state.recordings.filter { it.state == IptvRecordingState.FAILED }
    var confirmDelete by remember { mutableStateOf<IptvRecording?>(null) }
    var editRule by remember { mutableStateOf<IptvRecordingRule?>(null) }
    var confirmRuleDelete by remember { mutableStateOf<IptvRecordingRule?>(null) }

    if (scheduled.isEmpty() && recorded.isEmpty() && failed.isEmpty() && state.rules.isEmpty()) {
        LiveTvEmptyText(stringResource(CommonR.string.fork_iptv_phone_noRecordings))
        return
    }
    val listState = rememberLazyListState()
    OnTabReselected { listState.animateScrollToItem(0) }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding)) {
        if (scheduled.isNotEmpty()) {
            item(key = "h-scheduled") { SectionTitle(stringResource(CommonR.string.fork_iptv_phone_recScheduled)) }
            items(scheduled, key = { "s" + it.id }) { r ->
                val running = recorderState.active.firstOrNull { it.id == r.id }
                RecordingRow(
                    recording = r,
                    detail = if (running != null) {
                        "${stringResource(CommonR.string.fork_iptv_rec_stateRecording)} · ${formatBytes(running.bytes)}"
                    } else {
                        stringResource(IptvRecorder.stateText(r.state))
                    },
                    detailRed = running != null,
                    onClick = null,
                ) {
                    IconButton(onClick = { viewModel.stopRecording(r.id) }) {
                        Icon(
                            Icons.Outlined.Stop,
                            stringResource(if (running != null) CommonR.string.fork_iptv_phone_stopRecording else CommonR.string.fork_iptv_phone_cancelRecording),
                            tint = SiloOnSurface,
                        )
                    }
                }
            }
        }
        if (recorded.isNotEmpty()) {
            item(key = "h-recorded") { SectionTitle(stringResource(CommonR.string.fork_iptv_phone_recRecorded)) }
            items(recorded, key = { "r" + it.id }) { r ->
                RecordingRow(
                    recording = r,
                    detail = listOfNotNull(
                        formatBytes(r.bytes).takeIf { r.bytes > 0 },
                        IptvRecorder.errorText(r.error)?.let { stringResource(it) },
                    ).joinToString(" · "),
                    onClick = { onPlayRecording(r) },
                ) {
                    IconButton(onClick = { confirmDelete = r }) {
                        Icon(Icons.Outlined.Delete, stringResource(CommonR.string.fork_iptv_phone_delete), tint = SiloOnSurface)
                    }
                }
            }
        }
        if (failed.isNotEmpty()) {
            item(key = "h-failed") { SectionTitle(stringResource(CommonR.string.fork_iptv_phone_recFailed)) }
            items(failed, key = { "f" + it.id }) { r ->
                RecordingRow(
                    recording = r,
                    detail = IptvRecorder.errorText(r.error)?.let { stringResource(it) } ?: stringResource(CommonR.string.fork_iptv_rec_stateFailed),
                    detailRed = true,
                    onClick = if (r.bytes > 0 && r.path != null) ({ onPlayRecording(r) }) else null,
                ) {
                    IconButton(onClick = { viewModel.deleteRecording(r.id) }) {
                        Icon(Icons.Outlined.Delete, stringResource(CommonR.string.fork_iptv_phone_delete), tint = SiloOnSurface)
                    }
                }
            }
        }
        if (state.rules.isNotEmpty()) {
            item(key = "h-rules") { SectionTitle(stringResource(CommonR.string.fork_iptv_phone_recRules)) }
            items(state.rules, key = { "u" + it.id }) { rule ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(rule.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = SiloOnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(ruleSummary(rule), fontSize = 12.sp, color = IptvDim, maxLines = 2)
                    }
                    IconButton(onClick = { editRule = rule }) {
                        Icon(Icons.Outlined.Edit, stringResource(CommonR.string.fork_iptv_phone_edit), tint = SiloOnSurface)
                    }
                    IconButton(onClick = { confirmRuleDelete = rule }) {
                        Icon(Icons.Outlined.Delete, stringResource(CommonR.string.fork_iptv_phone_delete), tint = SiloOnSurface)
                    }
                }
            }
        }
    }
    confirmDelete?.let { r ->
        SiloConfirmDialog(
            title = stringResource(CommonR.string.fork_iptv_phone_deleteRecordingTitle),
            body = r.title,
            confirmLabel = stringResource(CommonR.string.fork_iptv_phone_delete),
            onConfirm = {
                confirmDelete = null
                viewModel.deleteRecording(r.id)
            },
            onDismiss = { confirmDelete = null },
        )
    }
    confirmRuleDelete?.let { rule ->
        SiloConfirmDialog(
            title = stringResource(CommonR.string.fork_iptv_phone_deleteRuleTitle),
            body = stringResource(CommonR.string.fork_iptv_phone_deleteRuleBody, rule.title),
            confirmLabel = stringResource(CommonR.string.fork_iptv_phone_delete),
            onConfirm = {
                confirmRuleDelete = null
                viewModel.deleteRule(rule.id)
            },
            onDismiss = { confirmRuleDelete = null },
        )
    }
    editRule?.let { rule ->
        SeriesRuleDialog(
            title = rule.title,
            initial = rule,
            onDismiss = { editRule = null },
            onConfirm = { anyChannel, newOnly, keepLast ->
                editRule = null
                viewModel.updateRule(rule.copy(anyChannel = anyChannel, newOnly = newOnly, keepLast = keepLast))
            },
        )
    }
}

@Composable
private fun ruleSummary(rule: IptvRecordingRule): String = listOfNotNull(
    if (rule.anyChannel) stringResource(CommonR.string.fork_iptv_phone_ruleAnyChannel) else rule.channelName,
    stringResource(CommonR.string.fork_iptv_phone_ruleNewOnly).takeIf { rule.newOnly },
    if (rule.keepLast > 0) stringResource(CommonR.string.fork_iptv_phone_ruleKeepN, rule.keepLast) else null,
).joinToString(" · ")

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        color = SiloOnSurface,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun RecordingRow(
    recording: IptvRecording,
    detail: String,
    detailRed: Boolean = false,
    onClick: (() -> Unit)?,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(recording.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = SiloOnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val p = IptvProgramme("", recording.startSec, recording.stopSec, recording.title)
            Text(
                listOfNotNull(
                    "${dayLabel(dayOffsetFromToday(recording.startSec), System.currentTimeMillis() / 1000)} ${IptvGuideText.span(p)}",
                    recording.channelName,
                ).joinToString(" · "),
                fontSize = 12.sp,
                color = IptvDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail.isNotEmpty()) {
                Text(detail, fontSize = 12.sp, color = if (detailRed) LiveRed else IptvDim, maxLines = 2)
            }
        }
        trailing()
    }
}

private fun dayOffsetFromToday(sec: Long): Int {
    val nowSec = System.currentTimeMillis() / 1000
    return Math.floorDiv(sec - GuideLayout.dayStartSec(nowSec, 0), 86_400L).toInt()
}
