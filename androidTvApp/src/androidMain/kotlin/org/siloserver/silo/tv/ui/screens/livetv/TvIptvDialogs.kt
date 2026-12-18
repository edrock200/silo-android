package org.siloserver.silo.tv.ui.screens.livetv

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvRecordingState
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.record.IptvRecorder
import org.siloserver.silo.common.iptv.record.IptvSeriesRules
import org.siloserver.silo.common.iptv.ui.IptvGuideText
import org.siloserver.silo.tv.ui.components.TvDialogActionStyle
import org.siloserver.silo.tv.ui.components.TvDialogButton
import org.siloserver.silo.tv.ui.components.TvDialogDefaults
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.focus.TvContentInitialFocusMaxAttempts
import org.siloserver.silo.tv.ui.focus.requestFocusUntilObserved
import org.siloserver.silo.tv.ui.focus.tvModalFocusBoundary

/** One action of a [TvIptvActionDialog]. */
data class TvIptvAction(
    val label: String,
    val style: TvDialogActionStyle = TvDialogActionStyle.Default,
    val onClick: () -> Unit,
)

/**
 * The IPTV screens' modal: a title, optional lines and body, then the actions
 * as full-width buttons one under another (a TV row of six buttons does not
 * fit). Focus starts on the first action; Back dismisses.
 */
@Composable
internal fun TvIptvActionDialog(
    title: String,
    actions: List<TvIptvAction>,
    onDismiss: () -> Unit,
    message: String? = null,
    width: Dp = TvDialogDefaults.Width,
    body: (@Composable ColumnScope.() -> Unit)? = null,
) {
    BackHandler(onBack = onDismiss)
    val first = remember { FocusRequester() }
    var focusedIndex by remember { mutableIntStateOf(-1) }
    LaunchedEffect(actions.size) {
        if (actions.isEmpty()) return@LaunchedEffect
        requestFocusUntilObserved(
            maxAttempts = TvContentInitialFocusMaxAttempts,
            awaitAttempt = { withFrameNanos { } },
            requestFocus = first::requestFocus,
            isFocused = { focusedIndex >= 0 },
        )
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier
                    .width(width)
                    .tvDialogSurface()
                    .tvModalFocusBoundary()
                    .padding(horizontal = 28.dp, vertical = 24.dp),
            ) {
                Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                if (!message.isNullOrBlank()) {
                    Text(message, color = IptvMuted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                }
                if (body != null) {
                    Column(
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        content = body,
                    )
                }
                Column(
                    modifier = Modifier.padding(top = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    actions.forEachIndexed { index, action ->
                        TvDialogButton(
                            label = action.label,
                            onClick = action.onClick,
                            style = action.style,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (index == 0) Modifier.focusRequester(first) else Modifier)
                                .onFocusChanged {
                                    if (it.isFocused) focusedIndex = index else if (focusedIndex == index) focusedIndex = -1
                                },
                        )
                    }
                }
            }
        }
    }
}

/**
 * A programme's details with what can be done with it: watch (live, from the
 * start, or from the archive), record once or as a series, remind, cancel a
 * recording. Talks to the repository itself and closes after an action.
 */
@Composable
internal fun TvIptvProgrammeDialog(
    channel: IptvShownChannel,
    programme: IptvProgramme,
    onDismiss: () -> Unit,
    onChanged: () -> Unit = {},
) {
    val repository: IptvRepository = koinInject()
    val recorder: IptvRecorder = koinInject()
    val rules: IptvSeriesRules = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ref = channel.ref
    val nowSec = remember { System.currentTimeMillis() / 1000 }
    val isNow = programme.startSec <= nowSec && nowSec < programme.stopSec
    val isPast = programme.stopSec <= nowSec
    val isFuture = programme.startSec > nowSec
    val catchup = channel.channel.hasCatchup
    var reminderOn by remember { mutableStateOf<Boolean?>(null) }
    var recordingId by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var seriesOptions by remember { mutableStateOf(false) }
    LaunchedEffect(programme) {
        reminderOn = repository.reminders().any { it.sourceId == ref.sourceId && it.channelId == ref.channelId && it.startSec == programme.startSec }
        recordingId = repository.recordings().firstOrNull {
            it.sourceId == ref.sourceId && it.channelId == ref.channelId && it.startSec == programme.startSec &&
                (it.state == IptvRecordingState.SCHEDULED || it.state == IptvRecordingState.RECORDING)
        }?.id
        loaded = true
    }
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun play(route: String) {
        onDismiss()
        TvIptvNav.open(route)
    }

    if (seriesOptions) {
        TvIptvSeriesRuleDialog(
            title = programme.title,
            initialAnyChannel = false,
            initialNewOnly = false,
            initialKeepLast = 0,
            onSave = { anyChannel, newOnly, keepLast ->
                seriesOptions = false
                scope.launch {
                    val rule = repository.newRule(ref.sourceId, programme.title, ref.channelId, channel.channel.name, anyChannel, newOnly, keepLast)
                    val booked = runCatching { rules.create(rule) }.getOrDefault(0)
                    toast(context.resources.getQuantityString(CommonR.plurals.fork_iptv_tv_seriesBooked, booked, booked))
                    onChanged()
                    onDismiss()
                }
            },
            onDismiss = { seriesOptions = false },
        )
        return
    }

    val actions = buildList {
        when {
            isNow -> {
                add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_watch), TvDialogActionStyle.Primary) {
                    play(IptvRoutes.livePlayer(ref.sourceId, ref.channelId))
                })
                if (catchup) {
                    add(TvIptvAction(stringResource(CommonR.string.fork_iptv_player_watchFromStart)) {
                        play(IptvRoutes.livePlayer(ref.sourceId, ref.channelId, programme.startSec * 1000))
                    })
                }
            }
            isPast && catchup -> add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_watch), TvDialogActionStyle.Primary) {
                play(IptvRoutes.livePlayer(ref.sourceId, ref.channelId, programme.startSec * 1000))
            })
            else -> add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_watchChannel)) {
                play(IptvRoutes.livePlayer(ref.sourceId, ref.channelId))
            })
        }
        if (loaded && !isPast) {
            val recId = recordingId
            if (recId != null) {
                add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_cancelRecording), TvDialogActionStyle.Destructive) {
                    scope.launch {
                        recorder.stop(recId)
                        onChanged()
                        onDismiss()
                    }
                })
            } else {
                val scheduledText = stringResource(CommonR.string.fork_iptv_player_recordingScheduled, programme.title)
                val hint = stringResource(CommonR.string.fork_iptv_rec_closedHint)
                add(TvIptvAction(stringResource(CommonR.string.fork_iptv_player_record)) {
                    scope.launch {
                        repository.scheduleRecording(ref.sourceId, ref.channelId, programme, channel.channel.name)
                        toast(scheduledText)
                        if (!TvIptvHints.closedHintShown) {
                            TvIptvHints.closedHintShown = true
                            Toast.makeText(context, hint, Toast.LENGTH_LONG).show()
                        }
                        onChanged()
                        onDismiss()
                    }
                })
            }
            add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_recordSeries)) { seriesOptions = true })
        }
        if (loaded && isFuture) {
            val on = reminderOn == true
            val setText = stringResource(CommonR.string.fork_iptv_player_reminderSet, programme.title)
            val removedText = stringResource(CommonR.string.fork_iptv_player_reminderRemoved, programme.title)
            add(
                TvIptvAction(
                    stringResource(if (on) CommonR.string.fork_iptv_tv_reminderOff else CommonR.string.fork_iptv_player_remind),
                ) {
                    scope.launch {
                        val now = repository.toggleReminder(ref.sourceId, ref.channelId, programme, channel.channel.name)
                        toast(if (now) setText else removedText)
                        onChanged()
                        onDismiss()
                    }
                },
            )
        }
        add(TvIptvAction(stringResource(CommonR.string.fork_iptv_player_close), onClick = onDismiss))
    }

    TvIptvActionDialog(
        title = programme.title,
        message = buildString {
            append(IptvGuideText.span(programme))
            append(" · ")
            append(channel.number)
            append(' ')
            append(channel.channel.name)
        },
        actions = actions,
        onDismiss = onDismiss,
        width = 520.dp,
        body = {
            val episode = listOfNotNull(IptvGuideText.episodeLabel(programme), programme.subTitle?.takeIf { it.isNotBlank() })
                .joinToString(" · ")
            if (episode.isNotBlank()) Text(episode, color = Color.White, fontSize = 15.sp)
            val facts = listOfNotNull(programme.category, programme.year?.toString(), programme.rating).joinToString(" · ")
            if (facts.isNotBlank()) Text(facts, color = IptvMuted, style = IptvSmallText)
            programme.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp, lineHeight = 19.sp)
            }
        },
    )
}

/** Hints shown once per process. */
internal object TvIptvHints {
    var closedHintShown = false
}

/** "Record series" options: any channel, new episodes only, keep the last N. */
@Composable
internal fun TvIptvSeriesRuleDialog(
    title: String,
    initialAnyChannel: Boolean,
    initialNewOnly: Boolean,
    initialKeepLast: Int,
    onSave: (anyChannel: Boolean, newOnly: Boolean, keepLast: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var anyChannel by remember { mutableStateOf(initialAnyChannel) }
    var newOnly by remember { mutableStateOf(initialNewOnly) }
    var keepLast by remember { mutableIntStateOf(initialKeepLast) }
    val on = stringResource(CommonR.string.settings_on)
    val off = stringResource(CommonR.string.settings_off)
    val keepLabel = if (keepLast == 0) stringResource(CommonR.string.fork_iptv_tv_keepAll) else keepLast.toString()
    TvIptvActionDialog(
        title = stringResource(CommonR.string.fork_iptv_tv_recordSeriesTitle, title),
        message = stringResource(CommonR.string.fork_iptv_tv_recordSeriesHint),
        actions = listOf(
            TvIptvAction("${stringResource(CommonR.string.fork_iptv_tv_anyChannel)}: ${if (anyChannel) on else off}") { anyChannel = !anyChannel },
            TvIptvAction("${stringResource(CommonR.string.fork_iptv_tv_newOnly)}: ${if (newOnly) on else off}") { newOnly = !newOnly },
            TvIptvAction("${stringResource(CommonR.string.fork_iptv_tv_keepLast)}: $keepLabel") {
                keepLast = KEEP_LAST_CHOICES[(KEEP_LAST_CHOICES.indexOf(keepLast) + 1) % KEEP_LAST_CHOICES.size]
            },
            TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_saveRule), TvDialogActionStyle.Primary) { onSave(anyChannel, newOnly, keepLast) },
            TvIptvAction(stringResource(CommonR.string.common_cancel), onClick = onDismiss),
        ),
        onDismiss = onDismiss,
    )
}

private val KEEP_LAST_CHOICES = listOf(0, 1, 2, 3, 5, 10, 20)

/** Keys of reminders (`sourceId|channelId|startSec`). */
internal fun reminderKey(ref: IptvChannelRef, startSec: Long) = "${ref.sourceId}|${ref.channelId}|$startSec"
