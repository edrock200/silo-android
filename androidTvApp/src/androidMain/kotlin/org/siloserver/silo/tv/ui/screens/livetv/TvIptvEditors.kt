package org.siloserver.silo.tv.ui.screens.livetv

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvChannel
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvGroupKind
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.store.IptvChannelOverride
import org.siloserver.silo.common.iptv.store.IptvEpgChannels
import org.siloserver.silo.tv.ui.components.TvDialogActionStyle
import org.siloserver.silo.tv.ui.components.TvFilterChip
import org.siloserver.silo.tv.ui.components.TvTextInputDialog
import org.siloserver.silo.tv.ui.screens.settings.PickerOption
import org.siloserver.silo.tv.ui.screens.settings.SettingsFooterText
import org.siloserver.silo.tv.ui.screens.settings.SettingsValueRow
import org.siloserver.silo.tv.ui.screens.settings.TvSettingsPickerSheet

/**
 * Groups of a source (live, and movie/series categories when it has VOD):
 * hide, reorder with Move up/down, lock live groups behind the IPTV PIN.
 */
@Composable
fun TvIptvGroupEditorScreen(sourceId: String, onClose: () -> Unit) {
    val repository: IptvRepository = koinInject()
    val sources by repository.sources.collectAsState()
    val revision by repository.dataRevision.collectAsState()
    val source = sources.firstOrNull { it.id == sourceId }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var kind by remember { mutableStateOf(IptvGroupKind.LIVE) }
    var groups by remember { mutableStateOf<List<IptvGroup>>(emptyList()) }
    var hasPin by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Int?>(null) }
    // Taking a lock off a group needs the PIN.
    var unlocking by remember { mutableStateOf<IptvGroup?>(null) }
    var pinError by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(kind, revision) {
        groups = repository.allGroups(sourceId, kind)
        hasPin = repository.hasParentalPin()
    }
    val kinds = buildList {
        add(IptvGroupKind.LIVE)
        if (source?.config?.hasVod == true) {
            add(IptvGroupKind.MOVIE)
            add(IptvGroupKind.SERIES)
        }
    }
    TvIptvPage(
        title = stringResource(CommonR.string.fork_iptv_tv_groupEditor),
        blurb = source?.name.orEmpty(),
        onClose = onClose,
        firstFocus = first,
        firstFocusKey = sourceId,
    ) {
        item(key = "kinds") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                kinds.forEachIndexed { i, k ->
                    TvFilterChip(
                        text = stringResource(
                            when (k) {
                                IptvGroupKind.LIVE -> CommonR.string.fork_iptv_player_channels
                                IptvGroupKind.MOVIE -> CommonR.string.fork_iptv_tv_movies
                                IptvGroupKind.SERIES -> CommonR.string.fork_iptv_tv_series
                            },
                        ),
                        selected = k == kind,
                        onClick = { kind = k },
                        modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                    )
                }
            }
        }
        if (groups.isEmpty()) {
            item(key = "empty") { SettingsFooterText(stringResource(CommonR.string.fork_iptv_tv_nothingHere)) }
        }
        items(groups.size, key = { "g-${groups[it].id}" }) { i ->
            val g = groups[i]
            val flags = buildList {
                if (g.hidden) add(stringResource(CommonR.string.fork_iptv_tv_hidden))
                if (g.locked) add(stringResource(CommonR.string.fork_iptv_tv_locked))
                add(g.count.toString())
            }.joinToString(" · ")
            SettingsValueRow(label = g.name, value = flags, onClick = { chosen = i })
        }
    }
    chosen?.let { i ->
        val g = groups.getOrNull(i) ?: return@let
        val close = { chosen = null }
        val needPin = stringResource(CommonR.string.fork_iptv_tv_lockNeedsPin)
        TvIptvActionDialog(
            title = g.name,
            actions = buildList {
                add(TvIptvAction(stringResource(if (g.hidden) CommonR.string.fork_iptv_tv_show else CommonR.string.fork_iptv_tv_hide)) {
                    close()
                    scope.launch { repository.setGroupHidden(sourceId, kind, g.id, !g.hidden) }
                })
                if (kind == IptvGroupKind.LIVE) {
                    add(TvIptvAction(stringResource(if (g.locked) CommonR.string.fork_iptv_tv_unlockGroup else CommonR.string.fork_iptv_tv_lockGroup)) {
                        close()
                        if (!g.locked && !hasPin) {
                            Toast.makeText(context, needPin, Toast.LENGTH_LONG).show()
                        } else {
                            scope.launch {
                                if (!repository.setGroupLocked(sourceId, g.name, !g.locked)) {
                                    pinError = null
                                    unlocking = g
                                }
                            }
                        }
                    })
                }
                if (i > 0) {
                    add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_moveUp)) {
                        val next = groups.moved(i, -1)
                        groups = next
                        chosen = i - 1
                        scope.launch { repository.setGroupOrder(sourceId, kind, next.map { it.id }) }
                    })
                }
                if (i < groups.lastIndex) {
                    add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_moveDown)) {
                        val next = groups.moved(i, 1)
                        groups = next
                        chosen = i + 1
                        scope.launch { repository.setGroupOrder(sourceId, kind, next.map { it.id }) }
                    })
                }
                add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_done), onClick = close))
            },
            onDismiss = close,
        )
    }
    unlocking?.let { g ->
        val wrongPin = stringResource(CommonR.string.fork_iptv_tv_pinWrong)
        TvTextInputDialog(
            title = g.name,
            label = stringResource(CommonR.string.fork_iptv_tv_pin),
            confirmLabel = stringResource(CommonR.string.fork_iptv_tv_unlock),
            keyboardType = KeyboardType.NumberPassword,
            errorMessage = pinError,
            onConfirm = { pin ->
                scope.launch {
                    if (repository.unlockGroupWithPin(sourceId, g.name, pin)) unlocking = null else pinError = wrongPin
                }
            },
            onDismiss = { unlocking = null },
        )
    }
}

/** Every channel of a source: search, hide, rename, number, guide channel, time shift. */
@Composable
fun TvIptvChannelEditorScreen(sourceId: String, onClose: () -> Unit) {
    val repository: IptvRepository = koinInject()
    val sources by repository.sources.collectAsState()
    val revision by repository.dataRevision.collectAsState()
    val source = sources.firstOrNull { it.id == sourceId }
    val scope = rememberCoroutineScope()
    var channels by remember { mutableStateOf<List<IptvChannel>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<IptvChannel?>(null) }
    var edit by remember { mutableStateOf<ChannelEdit?>(null) }
    var epg by remember { mutableStateOf<IptvEpgChannels?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(revision) { channels = repository.editorChannels(sourceId) }
    val shown = remember(channels, query) {
        val q = query.trim()
        if (q.isEmpty()) channels else channels.filter { it.name.contains(q, ignoreCase = true) || it.originalName?.contains(q, ignoreCase = true) == true }
    }
    TvIptvPage(
        title = stringResource(CommonR.string.fork_iptv_tv_channelEditor),
        blurb = source?.name.orEmpty(),
        onClose = onClose,
        firstFocus = first,
        firstFocusKey = sourceId,
    ) {
        item(key = "search") {
            SettingsValueRow(
                label = stringResource(CommonR.string.fork_iptv_tv_search),
                value = query,
                onClick = { searching = true },
                focusRequester = first,
            )
        }
        items(shown, key = { "c-${it.id}" }) { ch ->
            val flags = buildList {
                ch.number?.let { add("#$it") }
                if (ch.hidden) add(stringResource(CommonR.string.fork_iptv_tv_hidden))
                if (ch.manualEpgId != null) add(stringResource(CommonR.string.fork_iptv_tv_guideSet))
                if (ch.shiftMinutes != 0) add(shiftLabel(ch.shiftMinutes))
                ch.group?.let { add(it) }
            }.joinToString(" · ")
            SettingsValueRow(label = ch.name, value = flags, onClick = { chosen = ch })
        }
    }
    if (searching) {
        TvTextInputDialog(
            title = stringResource(CommonR.string.fork_iptv_tv_search),
            label = stringResource(CommonR.string.fork_iptv_tv_search),
            confirmLabel = stringResource(CommonR.string.fork_iptv_tv_ok),
            initialValue = query,
            allowBlank = true,
            onConfirm = { query = it; searching = false },
            onDismiss = { searching = false },
        )
    }
    fun save(ch: IptvChannel, change: (IptvChannelOverride) -> IptvChannelOverride) {
        scope.launch {
            val current = repository.channelOverride(sourceId, ch.id) ?: IptvChannelOverride()
            repository.setChannelOverride(sourceId, ch.id, change(current))
        }
    }
    chosen?.let { ch ->
        val close = { chosen = null }
        TvIptvActionDialog(
            title = ch.name,
            message = ch.originalName?.takeIf { it != ch.name },
            actions = listOf(
                TvIptvAction(stringResource(if (ch.hidden) CommonR.string.fork_iptv_tv_show else CommonR.string.fork_iptv_tv_hide)) {
                    close(); save(ch) { it.copy(hidden = !ch.hidden) }
                },
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_rename)) { close(); edit = ChannelEdit.Rename(ch) },
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_number)) { close(); edit = ChannelEdit.Number(ch) },
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_guideChannel)) {
                    close()
                    edit = ChannelEdit.Guide(ch)
                    scope.launch { epg = repository.guideChannels(sourceId) }
                },
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_timeShift)) { close(); edit = ChannelEdit.Shift(ch) },
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_reset), TvDialogActionStyle.Destructive) {
                    close(); scope.launch { repository.setChannelOverride(sourceId, ch.id, IptvChannelOverride()) }
                },
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_done), onClick = close),
            ),
            onDismiss = close,
        )
    }
    when (val e = edit) {
        is ChannelEdit.Rename -> TvTextInputDialog(
            title = stringResource(CommonR.string.fork_iptv_tv_rename),
            label = stringResource(CommonR.string.fork_iptv_tv_name),
            confirmLabel = stringResource(CommonR.string.fork_iptv_tv_ok),
            initialValue = e.channel.name,
            allowBlank = true,
            onConfirm = { text -> edit = null; save(e.channel) { it.copy(name = text.trim().ifEmpty { null }) } },
            onDismiss = { edit = null },
        )
        is ChannelEdit.Number -> TvTextInputDialog(
            title = stringResource(CommonR.string.fork_iptv_tv_number),
            label = stringResource(CommonR.string.fork_iptv_tv_number),
            confirmLabel = stringResource(CommonR.string.fork_iptv_tv_ok),
            initialValue = e.channel.number.orEmpty(),
            allowBlank = true,
            keyboardType = KeyboardType.Number,
            onConfirm = { text -> edit = null; save(e.channel) { it.copy(number = text.trim().ifEmpty { null }) } },
            onDismiss = { edit = null },
        )
        is ChannelEdit.Guide -> {
            val names = epg
            if (names != null) {
                val auto = stringResource(CommonR.string.fork_iptv_tv_automatic)
                val options = remember(names) {
                    listOf(PickerOption("", auto)) + names.names.map { (id, name) -> PickerOption(id, name, detail = id.takeIf { it != name }) }
                }
                TvSettingsPickerSheet(
                    title = stringResource(CommonR.string.fork_iptv_tv_guideChannel),
                    options = options,
                    selectedId = e.channel.manualEpgId.orEmpty(),
                    onSelect = { id -> edit = null; save(e.channel) { it.copy(epgId = id.ifEmpty { null }) } },
                    onDismiss = { edit = null },
                )
            }
        }
        is ChannelEdit.Shift -> {
            val options = (-24..24).map { it * 30 }
            TvSettingsPickerSheet(
                title = stringResource(CommonR.string.fork_iptv_tv_timeShift),
                options = options.map { PickerOption(it.toString(), shiftLabel(it)) },
                selectedId = e.channel.shiftMinutes.toString(),
                onSelect = { id -> edit = null; save(e.channel) { it.copy(shiftMinutes = id.toIntOrNull() ?: 0) } },
                onDismiss = { edit = null },
            )
        }
        null -> Unit
    }
}

private sealed class ChannelEdit {
    abstract val channel: IptvChannel
    data class Rename(override val channel: IptvChannel) : ChannelEdit()
    data class Number(override val channel: IptvChannel) : ChannelEdit()
    data class Guide(override val channel: IptvChannel) : ChannelEdit()
    data class Shift(override val channel: IptvChannel) : ChannelEdit()
}
