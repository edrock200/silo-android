package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.components.SiloTopBar
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.android.ui.theme.SiloSettingsBackground
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvChannel
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvGroupKind
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.store.IptvChannelOverride
import org.siloserver.silo.common.iptv.store.IptvEpgChannels

// ---------------------------------------------------------------------------
// Group editor
// ---------------------------------------------------------------------------

/** Live groups (and movie/series categories as tabs): hide, reorder, lock. */
@Composable
internal fun IptvGroupEditorScreen(sourceId: String, onBack: () -> Unit) {
    val repository: IptvRepository = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by repository.dataRevision.collectAsState()
    var kind by rememberSaveable { mutableStateOf(IptvGroupKind.LIVE) }
    val counts by produceState(0 to 0, sourceId, revision) { value = repository.vodCounts(sourceId) }
    val hasPin by produceState(false, revision) { value = repository.hasParentalPin() }
    var groups by remember(sourceId, kind) { mutableStateOf<List<IptvGroup>?>(null) }
    LaunchedEffect(sourceId, kind, revision) { groups = repository.allGroups(sourceId, kind) }

    // Taking a lock off a group needs the PIN.
    var unlocking by remember(sourceId, kind) { mutableStateOf<IptvGroup?>(null) }
    unlocking?.let { g ->
        IptvPinDialog(
            title = stringResource(CommonR.string.fork_iptv_phone_unlockGroup),
            message = g.name,
            onDismiss = { unlocking = null },
            onPin = { pin ->
                scope.launch {
                    if (repository.unlockGroupWithPin(sourceId, g.name, pin)) unlocking = null
                    else toast(context, CommonR.string.fork_iptv_phone_wrongPin)
                }
            },
        )
    }

    fun reorder(index: Int, delta: Int) {
        val list = groups ?: return
        val next = GroupBarModel.move(list, index, delta)
        if (next === list) return
        groups = next
        scope.launch { repository.setGroupOrder(sourceId, kind, next.map { it.id }) }
    }

    Scaffold(
        topBar = { SiloTopBar(title = stringResource(CommonR.string.fork_iptv_phone_groupEditor), onBackClick = onBack, containerColor = SiloSettingsBackground, centerTitle = true) },
        containerColor = SiloSettingsBackground,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val kinds = buildList {
                add(IptvGroupKind.LIVE to CommonR.string.fork_iptv_player_channels)
                if (counts.first > 0) add(IptvGroupKind.MOVIE to CommonR.string.fork_iptv_phone_movies)
                if (counts.second > 0) add(IptvGroupKind.SERIES to CommonR.string.fork_iptv_phone_series)
            }
            if (kinds.size > 1) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(kinds, key = { it.first.id }) { (k, label) -> IptvPill(stringResource(label), k == kind, { kind = k }) }
                }
            }
            if (kind == IptvGroupKind.LIVE) {
                Text(
                    stringResource(if (hasPin) CommonR.string.fork_iptv_phone_lockHint else CommonR.string.fork_iptv_phone_lockNeedsPin),
                    fontSize = 12.sp,
                    color = IptvDim,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            val list = groups
            when {
                list == null -> CircularProgressIndicator(modifier = Modifier.padding(24.dp).align(Alignment.CenterHorizontally))
                list.isEmpty() -> LiveTvEmptyText(stringResource(CommonR.string.fork_iptv_phone_noGroups))
                else -> LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                    itemsIndexed(list, key = { _, g -> g.id }) { index, g ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    g.name,
                                    color = if (g.hidden) IptvDim else SiloOnSurface,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(stringResource(CommonR.string.fork_iptv_phone_countChannelsShort, g.count), color = IptvDim, fontSize = 12.sp)
                            }
                            if (kind == IptvGroupKind.LIVE) {
                                IconButton(
                                    onClick = {
                                        if (!hasPin && !g.locked) {
                                            toast(context, CommonR.string.fork_iptv_phone_lockNeedsPin)
                                        } else {
                                            scope.launch {
                                                if (repository.setGroupLocked(sourceId, g.name, !g.locked)) {
                                                    groups = groups?.map { if (it.id == g.id) it.copy(locked = !g.locked) else it }
                                                } else {
                                                    unlocking = g
                                                }
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        if (g.locked) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                                        stringResource(if (g.locked) CommonR.string.fork_iptv_phone_unlockGroup else CommonR.string.fork_iptv_phone_lockGroup),
                                        tint = if (g.locked) SiloOnSurface else IptvDim,
                                    )
                                }
                            }
                            IconButton(onClick = {
                                groups = list.map { if (it.id == g.id) it.copy(hidden = !g.hidden) else it }
                                scope.launch { repository.setGroupHidden(sourceId, kind, g.id, !g.hidden) }
                            }) {
                                Icon(
                                    if (g.hidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    stringResource(if (g.hidden) CommonR.string.fork_iptv_phone_showGroup else CommonR.string.fork_iptv_phone_hideGroup),
                                    tint = if (g.hidden) IptvDim else SiloOnSurface,
                                )
                            }
                            IconButton(onClick = { reorder(index, -1) }, enabled = index > 0) {
                                Icon(Icons.Filled.KeyboardArrowUp, stringResource(CommonR.string.fork_iptv_phone_moveUp))
                            }
                            IconButton(onClick = { reorder(index, 1) }, enabled = index < list.lastIndex) {
                                Icon(Icons.Filled.KeyboardArrowDown, stringResource(CommonR.string.fork_iptv_phone_moveDown))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Channel editor
// ---------------------------------------------------------------------------

/** Every channel of a source: search; hide, rename, number, guide channel, time shift. */
@Composable
internal fun IptvChannelEditorScreen(sourceId: String, onBack: () -> Unit) {
    val repository: IptvRepository = koinInject()
    val scope = rememberCoroutineScope()
    val revision by repository.dataRevision.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val channels by produceState<List<IptvChannel>?>(null, sourceId, revision) { value = repository.editorChannels(sourceId) }
    var editing by remember { mutableStateOf<IptvChannel?>(null) }
    val shown = remember(channels, query) {
        val q = query.trim().lowercase()
        channels.orEmpty().filter { q.isEmpty() || it.name.lowercase().contains(q) || (it.originalName?.lowercase()?.contains(q) == true) || it.group?.lowercase()?.contains(q) == true }
    }
    Scaffold(
        topBar = { SiloTopBar(title = stringResource(CommonR.string.fork_iptv_phone_channelEditor), onBackClick = onBack, containerColor = SiloSettingsBackground, centerTitle = true) },
        containerColor = SiloSettingsBackground,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                placeholder = { Text(stringResource(CommonR.string.fork_iptv_player_multiviewSearch)) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (channels == null) {
                CircularProgressIndicator(modifier = Modifier.padding(24.dp).align(Alignment.CenterHorizontally))
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                    items(shown, key = { it.id }) { ch ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { editing = ch }.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IptvLogo(ch.logo, ch.name, Modifier.size(width = 48.dp, height = 32.dp).iptvLogoTile())
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(
                                    listOfNotNull(ch.number ?: ch.playlistNumber, ch.name).joinToString("  "),
                                    color = if (ch.hidden) IptvDim else SiloOnSurface,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val detail = listOfNotNull(
                                    ch.group,
                                    ch.originalName?.takeIf { it != ch.name }?.let { stringResource(CommonR.string.fork_iptv_phone_originally, it) },
                                    stringResource(CommonR.string.fork_iptv_phone_noGuideMatch).takeIf { ch.epgChannelId == null && ch.xtreamId == null },
                                ).joinToString(" · ")
                                if (detail.isNotEmpty()) Text(detail, color = IptvDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = {
                                scope.launch {
                                    val o = repository.channelOverride(sourceId, ch.id) ?: IptvChannelOverride()
                                    repository.setChannelOverride(sourceId, ch.id, o.copy(hidden = !ch.hidden))
                                }
                            }) {
                                Icon(
                                    if (ch.hidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    stringResource(if (ch.hidden) CommonR.string.fork_iptv_phone_showChannel else CommonR.string.fork_iptv_phone_hideChannel),
                                    tint = if (ch.hidden) IptvDim else SiloOnSurface,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    editing?.let { ch ->
        ChannelEditDialog(
            sourceId = sourceId,
            channel = ch,
            repository = repository,
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun ChannelEditDialog(sourceId: String, channel: IptvChannel, repository: IptvRepository, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val override by produceState<IptvChannelOverride?>(null, channel.id) {
        value = repository.channelOverride(sourceId, channel.id) ?: IptvChannelOverride()
    }
    val o = override ?: return
    var name by remember(o) { mutableStateOf(o.name.orEmpty()) }
    var number by remember(o) { mutableStateOf(o.number.orEmpty()) }
    var shift by remember(o) { mutableStateOf(if (o.shiftMinutes == 0) "" else o.shiftMinutes.toString()) }
    var epgId by remember(o) { mutableStateOf(o.epgId) }
    var picking by remember { mutableStateOf(false) }
    val guide by produceState<IptvEpgChannels?>(null, sourceId) { value = repository.guideChannels(sourceId) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(channel.originalName ?: channel.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(CommonR.string.fork_iptv_phone_channelName)) },
                    placeholder = { Text(channel.originalName ?: channel.name) },
                )
                OutlinedTextField(
                    value = number,
                    onValueChange = { v -> number = v.filter { it.isDigit() || it == '.' }.take(6) },
                    singleLine = true,
                    label = { Text(stringResource(CommonR.string.fork_iptv_phone_channelNumber)) },
                    placeholder = { channel.playlistNumber?.let { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                OutlinedTextField(
                    value = shift,
                    onValueChange = { v -> shift = v.filterIndexed { i, c -> c.isDigit() || (i == 0 && c == '-') }.take(5) },
                    singleLine = true,
                    label = { Text(stringResource(CommonR.string.fork_iptv_phone_channelShift)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                val names = guide?.names.orEmpty()
                val current = epgId ?: channel.epgChannelId
                Text(stringResource(CommonR.string.fork_iptv_phone_channelGuide), fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        epgId != null -> names[epgId] ?: epgId.orEmpty()
                        current != null -> stringResource(CommonR.string.fork_iptv_phone_guideAuto, names[current] ?: current)
                        else -> stringResource(CommonR.string.fork_iptv_phone_noGuideMatch)
                    },
                    color = IptvDim,
                )
                Row {
                    TextButton(onClick = { picking = true }, enabled = names.isNotEmpty()) {
                        Text(stringResource(CommonR.string.fork_iptv_phone_chooseGuide))
                    }
                    if (epgId != null) {
                        TextButton(onClick = { epgId = null }) { Text(stringResource(CommonR.string.fork_iptv_phone_guideUseAuto)) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val next = o.copy(
                    name = name.trim().ifEmpty { null },
                    number = number.trim().ifEmpty { null },
                    shiftMinutes = shift.toIntOrNull() ?: 0,
                    epgId = epgId,
                )
                scope.launch {
                    repository.setChannelOverride(sourceId, channel.id, next)
                    onDismiss()
                }
            }) { Text(stringResource(CommonR.string.fork_iptv_phone_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(CommonR.string.common_cancel)) } },
    )
    if (picking) {
        GuidePickerDialog(
            names = guide?.names.orEmpty(),
            initialQuery = channel.originalName ?: channel.name,
            onDismiss = { picking = false },
            onPick = {
                epgId = it
                picking = false
            },
        )
    }
}

@Composable
private fun GuidePickerDialog(names: Map<String, String>, initialQuery: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf(initialQuery.take(4)) }
    val sorted = remember(names) { names.entries.sortedBy { it.value.lowercase() } }
    val shown = remember(sorted, query) {
        val q = query.trim().lowercase()
        sorted.filter { q.isEmpty() || it.value.lowercase().contains(q) || it.key.lowercase().contains(q) }.take(300)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CommonR.string.fork_iptv_phone_chooseGuide)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                )
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(shown, key = { it.key }) { e ->
                        Column(Modifier.fillMaxWidth().clickable { onPick(e.key) }.padding(vertical = 8.dp)) {
                            Text(e.value, fontSize = 15.sp)
                            Text(e.key, fontSize = 11.sp, color = IptvDim)
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(CommonR.string.common_cancel)) } },
    )
}
