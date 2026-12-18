package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.android.ui.theme.SiloSurfaceContainer
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvRecordingRule
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.ui.IptvGuideText

/** What the programme sheet shows. */
internal data class ProgrammeTarget(val channel: IptvShownChannel, val programme: IptvProgramme)

/**
 * Programme details: title, time, channel, episode, description; Watch /
 * Watch from start / Record / Record series / Remind / Cancel recording.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ProgrammeSheet(
    target: ProgrammeTarget,
    state: LiveTvState,
    viewModel: LiveTvViewModel,
    onDismiss: () -> Unit,
    onWatch: (IptvShownChannel, startAtEpochMs: Long?) -> Unit,
) {
    val nowSec = rememberNowSec()
    val p = target.programme
    val ch = target.channel
    val sourceId = ch.channel.sourceId
    val onAir = nowSec in p.startSec until p.stopSec
    val past = p.stopSec <= nowSec
    val future = p.startSec > nowSec
    val catchup = ch.channel.hasCatchup
    val booked = state.recordingFor(sourceId, ch.channel.id, p.startSec)
    val reminder = state.hasReminder(sourceId, ch.channel.id, p.startSec)
    val rule = state.ruleFor(sourceId, p.title)
    var seriesDialog by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SiloSurfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(p.title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = SiloOnSurface)
            p.subTitle?.takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 15.sp, color = SiloOnSurface) }
            val meta = listOfNotNull(
                "${dayLabel(dayOffsetOf(p.startSec, nowSec), nowSec)} ${IptvGuideText.span(p)}",
                "${ch.number} ${ch.channel.name}",
                IptvGuideText.episodeLabel(p),
                p.category,
            ).joinToString(" · ")
            Text(meta, fontSize = 13.sp, color = IptvDim)
            if (onAir) {
                Text(
                    stringResource(CommonR.string.fork_iptv_player_minutesLeft, IptvGuideText.minutesLeft(p, nowSec).toInt()),
                    fontSize = 13.sp,
                    color = LiveRed,
                )
            }
            p.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, fontSize = 14.sp, color = SiloOnSurface.copy(alpha = 0.85f), modifier = Modifier.padding(top = 4.dp))
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    onAir -> {
                        SheetButton(stringResource(CommonR.string.fork_iptv_phone_watch), Icons.Filled.PlayArrow) {
                            onWatch(ch, null)
                        }
                        if (catchup) {
                            SheetButton(stringResource(CommonR.string.fork_iptv_player_watchFromStart), Icons.Filled.Replay) {
                                onWatch(ch, p.startSec * 1000)
                            }
                        }
                    }
                    past && catchup -> SheetButton(stringResource(CommonR.string.fork_iptv_phone_watch), Icons.Filled.PlayArrow) {
                        onWatch(ch, p.startSec * 1000)
                    }
                    else -> Unit
                }
                if (!past) {
                    if (booked != null) {
                        SheetButton(stringResource(CommonR.string.fork_iptv_phone_cancelRecording), Icons.Outlined.Close) {
                            viewModel.stopRecording(booked.id)
                            onDismiss()
                        }
                    } else {
                        SheetButton(stringResource(CommonR.string.fork_iptv_player_record), Icons.Filled.FiberManualRecord) {
                            viewModel.record(ch, p)
                            onDismiss()
                        }
                    }
                    if (rule == null) {
                        SheetButton(stringResource(CommonR.string.fork_iptv_phone_recordSeries), Icons.Outlined.Repeat) {
                            seriesDialog = true
                        }
                    }
                }
                if (future) {
                    SheetButton(
                        stringResource(if (reminder) CommonR.string.fork_iptv_phone_remindOff else CommonR.string.fork_iptv_player_remind),
                        if (reminder) Icons.Outlined.NotificationsActive else Icons.Outlined.NotificationsNone,
                    ) {
                        viewModel.toggleReminder(ch, p)
                        onDismiss()
                    }
                }
            }
            if (rule != null) {
                Text(stringResource(CommonR.string.fork_iptv_phone_seriesRuleExists), fontSize = 12.sp, color = IptvDim)
            }
        }
    }
    if (seriesDialog) {
        SeriesRuleDialog(
            title = p.title,
            initial = null,
            onDismiss = { seriesDialog = false },
            onConfirm = { anyChannel, newOnly, keepLast ->
                seriesDialog = false
                viewModel.recordSeries(ch, p, anyChannel, newOnly, keepLast)
                onDismiss()
            },
        )
    }
}

private fun dayOffsetOf(sec: Long, nowSec: Long): Int {
    val today = GuideLayout.dayStartSec(nowSec, 0)
    return Math.floorDiv(sec - today, 86_400L).toInt()
}

@Composable
private fun SheetButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick) {
        Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
        Text(label)
    }
}

internal val KeepLastChoices = listOf(0, 1, 3, 5, 10)

/** Record series options: any channel, new only, keep last N. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SeriesRuleDialog(
    title: String,
    initial: IptvRecordingRule?,
    onDismiss: () -> Unit,
    onConfirm: (anyChannel: Boolean, newOnly: Boolean, keepLast: Int) -> Unit,
) {
    var anyChannel by remember { mutableStateOf(initial?.anyChannel ?: false) }
    var newOnly by remember { mutableStateOf(initial?.newOnly ?: false) }
    var keepIndex by remember { mutableIntStateOf(KeepLastChoices.indexOf(initial?.keepLast ?: 0).coerceAtLeast(0)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CommonR.string.fork_iptv_phone_recordSeriesTitle, title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SwitchLine(stringResource(CommonR.string.fork_iptv_phone_ruleNewOnly), newOnly) { newOnly = it }
                SwitchLine(stringResource(CommonR.string.fork_iptv_phone_ruleAnyChannel), anyChannel) { anyChannel = it }
                Text(stringResource(CommonR.string.fork_iptv_phone_ruleKeep), fontSize = 14.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    KeepLastChoices.forEachIndexed { i, n ->
                        IptvPill(
                            title = if (n == 0) stringResource(CommonR.string.fork_iptv_phone_ruleKeepAll) else n.toString(),
                            selected = keepIndex == i,
                            onClick = { keepIndex = i },
                            height = 32.dp,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(anyChannel, newOnly, KeepLastChoices[keepIndex]) }) {
                Text(stringResource(CommonR.string.fork_iptv_phone_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(CommonR.string.common_cancel)) }
        },
    )
}

@Composable
internal fun SwitchLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f), fontSize = 14.sp)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
