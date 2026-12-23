package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvChannelNumbering
import org.siloserver.silo.common.iptv.IptvError
import org.siloserver.silo.common.iptv.IptvRefreshKind
import org.siloserver.silo.common.iptv.IptvRefreshStatus
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvResult
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvSourceConfig
import org.siloserver.silo.common.iptv.IptvSourceType
import org.siloserver.silo.common.iptv.IptvSyncRecord
import org.siloserver.silo.common.iptv.xtream.XtreamAccount
import org.siloserver.silo.tv.ui.components.TvDialogActionStyle
import org.siloserver.silo.tv.ui.components.TvTextInputDialog
import org.siloserver.silo.tv.ui.screens.settings.SettingsActionRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsFooterText
import org.siloserver.silo.tv.ui.screens.settings.SettingsGroup
import org.siloserver.silo.tv.ui.screens.settings.SettingsInfoRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsToggleRow
import org.siloserver.silo.tv.ui.screens.settings.TvSettingsConfirmDialog

/** Add source: type, name, address or Xtream login, guides, advanced; Test login; Save reads the channels. */
@Composable
fun TvIptvAddSourceScreen(onClose: () -> Unit) {
    val repository: IptvRepository = koinInject()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(IptvSourceConfig(type = IptvSourceType.M3U_URL, name = "")) }
    var reveal by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var account by remember { mutableStateOf<XtreamAccount?>(null) }
    var testError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var addedId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }

    val canSave = config.name.isNotBlank() && when (config.type) {
        IptvSourceType.XTREAM -> config.xtreamServer.isNotBlank() && config.xtreamUsername.isNotBlank() && config.xtreamPassword.isNotEmpty()
        else -> config.m3uUrl.isNotBlank()
    }
    val status = addedId?.let { repository.status(it).collectAsState().value }

    LaunchedEffect(addedId) {
        val id = addedId ?: return@LaunchedEffect
        val flow = repository.status(id)
        withTimeoutOrNull(8_000) { flow.first { it.running } }
        val done = flow.first { !it.running }
        if (done.playlist.lastSuccessMs != null && done.playlist.error == null) {
            onClose()
        } else {
            saving = false
            error = iptvErrorText(context, IptvError.fromMessage(done.playlist.error ?: done.message))
                ?: resources.getString(CommonR.string.fork_iptv_tv_errorUnknown)
        }
    }

    TvIptvPage(
        title = stringResource(CommonR.string.fork_iptv_tv_addSource),
        blurb = stringResource(CommonR.string.fork_iptv_tv_addSourceBlurb),
        onClose = onClose,
        firstFocus = first,
        firstFocusKey = "type",
    ) {
        item(key = "connection") {
            TvIptvConnectionGroup(
                config = config,
                onChange = { config = it; account = null; testError = null },
                reveal = reveal,
                onReveal = { reveal = it },
                isNew = true,
                firstFocus = first,
            )
        }
        if (config.isXtream) {
            item(key = "test") {
                SettingsGroup(title = stringResource(CommonR.string.fork_iptv_tv_testLogin)) {
                    SettingsActionRow(
                        label = stringResource(if (testing) CommonR.string.fork_iptv_tv_testing else CommonR.string.fork_iptv_tv_testLogin),
                        enabled = !testing && config.xtreamServer.isNotBlank() && config.xtreamUsername.isNotBlank(),
                        onClick = {
                            testing = true
                            testError = null
                            account = null
                            scope.launch {
                                when (val r = repository.testXtreamLogin(config.xtreamServer, config.xtreamUsername, config.xtreamPassword, config.userAgent)) {
                                    is IptvResult.Ok -> account = r.value
                                    is IptvResult.Failed -> testError = iptvErrorText(context, r.error)
                                }
                                testing = false
                            }
                        },
                    )
                    account?.let { TvIptvAccountRows(it) }
                    testError?.let { SettingsFooterText(it) }
                }
            }
        }
        item(key = "guide") { TvIptvGuideGroup(config) { config = it } }
        item(key = "advanced") { TvIptvAdvancedGroup(config) { config = it } }
        item(key = "save") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsActionRow(
                    label = stringResource(CommonR.string.fork_iptv_tv_save),
                    enabled = canSave && !saving,
                    onClick = {
                        saving = true
                        error = null
                        scope.launch {
                            when (val r = repository.addSource(config)) {
                                is IptvResult.Ok -> addedId = r.value.id
                                is IptvResult.Failed -> {
                                    saving = false
                                    error = iptvErrorText(context, r.error)
                                }
                            }
                        }
                    },
                )
                if (saving) {
                    CircularProgressIndicator(color = Color.White)
                    SettingsFooterText(
                        if ((status?.count ?: 0) > 0) resources.getString(CommonR.string.fork_iptv_tv_readingCount, status!!.count)
                        else resources.getString(CommonR.string.fork_iptv_tv_reading),
                    )
                }
                error?.let { SettingsFooterText(it) }
                if (addedId != null && !saving) {
                    SettingsActionRow(label = stringResource(CommonR.string.fork_iptv_tv_done), onClick = onClose)
                }
            }
        }
    }
}

/** Every setting of a source, its status, refresh, editors and Remove. Changes are kept until Save. */
@Composable
fun TvIptvSourceSettingsScreen(sourceId: String, onClose: () -> Unit) {
    val repository: IptvRepository = koinInject()
    val sources by repository.sources.collectAsState()
    val source = sources.firstOrNull { it.id == sourceId }
    val status by repository.status(sourceId).collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember(source?.config) { mutableStateOf(source?.config) }
    var reveal by remember { mutableStateOf(false) }
    var account by remember { mutableStateOf<XtreamAccount?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(sourceId, status.playlist.lastSuccessMs) {
        if (source?.config?.isXtream == true) account = repository.xtreamAccount(sourceId)
    }
    LaunchedEffect(source == null) {
        // Removed (here or elsewhere): nothing left to show.
        if (source == null && sources.isNotEmpty()) onClose()
    }
    val config = draft ?: return
    val changed = config != source?.config

    TvIptvPage(
        title = config.name.ifBlank { stringResource(CommonR.string.fork_iptv_tv_sourceSettings) },
        blurb = config.displaySubtitle,
        onClose = onClose,
        firstFocus = first,
        firstFocusKey = sourceId,
    ) {
        item(key = "status") {
            SettingsGroup(title = stringResource(CommonR.string.fork_iptv_tv_status)) {
                SettingsActionRow(
                    label = stringResource(CommonR.string.fork_iptv_tv_save),
                    enabled = changed,
                    focusRequester = first,
                    onClick = {
                        scope.launch {
                            when (val r = repository.updateSource(sourceId, config)) {
                                is IptvResult.Ok -> saveError = null
                                is IptvResult.Failed -> saveError = iptvErrorText(context, r.error)
                            }
                        }
                    },
                )
                saveError?.let { SettingsFooterText(it) }
                TvIptvStatusRows(status)
                SettingsActionRow(
                    label = stringResource(if (status.running) CommonR.string.fork_iptv_tv_refreshing else CommonR.string.fork_iptv_tv_refreshNow),
                    enabled = !status.running,
                    onClick = { repository.refresh(sourceId, IptvRefreshKind.ALL) },
                )
                SettingsActionRow(
                    label = stringResource(CommonR.string.fork_iptv_tv_refreshGuide),
                    enabled = !status.running,
                    onClick = { repository.refresh(sourceId, IptvRefreshKind.GUIDE) },
                )
                account?.let { TvIptvAccountRows(it) }
            }
        }
        item(key = "edit") {
            SettingsGroup(title = stringResource(CommonR.string.fork_iptv_tv_channelsAndGroups)) {
                SettingsActionRow(label = stringResource(CommonR.string.fork_iptv_tv_groupEditor), onClick = { TvIptvNav.open(IptvRoutes.groupEditor(sourceId)) })
                SettingsActionRow(label = stringResource(CommonR.string.fork_iptv_tv_channelEditor), onClick = { TvIptvNav.open(IptvRoutes.channelEditor(sourceId)) })
            }
        }
        item(key = "connection") {
            TvIptvConnectionGroup(config, { draft = it }, reveal, { reveal = it }, isNew = false, firstFocus = null)
        }
        item(key = "schedule") { TvIptvRefreshGroup(config) { draft = it } }
        item(key = "guide") { TvIptvGuideGroup(config) { draft = it } }
        item(key = "advanced") { TvIptvAdvancedGroup(config) { draft = it } }
        item(key = "remove") {
            SettingsGroup(title = stringResource(CommonR.string.fork_iptv_tv_removeSource)) {
                SettingsActionRow(label = stringResource(CommonR.string.fork_iptv_tv_removeSource), destructive = true, onClick = { confirmRemove = true })
                SettingsFooterText(stringResource(CommonR.string.fork_iptv_tv_removeFooter))
            }
        }
    }

    if (confirmRemove) {
        TvSettingsConfirmDialog(
            title = stringResource(CommonR.string.fork_iptv_tv_removeSourceTitle, config.name),
            message = stringResource(CommonR.string.fork_iptv_tv_removeFooter),
            confirmLabel = stringResource(CommonR.string.fork_iptv_tv_removeSource),
            onConfirm = {
                confirmRemove = false
                scope.launch {
                    repository.removeSource(sourceId)
                    onClose()
                }
            },
            onDismiss = { confirmRemove = false },
        )
    }
}

@Composable
private fun TvIptvStatusRows(status: IptvRefreshStatus) {
    @Composable
    fun record(label: Int, rec: IptvSyncRecord, count: Int) {
        val parts = mutableListOf<String>()
        if (rec.lastSuccessMs != null) parts += pluralStringResource(CommonR.plurals.fork_iptv_tv_itemCount, count, count)
        iptvWhen(rec.lastSuccessMs)?.let { parts += stringResource(CommonR.string.fork_iptv_tv_updated, it) }
        rememberIptvErrorText(IptvError.fromMessage(rec.error))?.let { parts += it }
        if (parts.isEmpty()) parts += stringResource(CommonR.string.fork_iptv_tv_never)
        SettingsInfoRow(stringResource(label), parts.joinToString(" · "), singleLine = false)
    }
    record(CommonR.string.fork_iptv_tv_statusPlaylist, status.playlist, status.playlist.count)
    record(CommonR.string.fork_iptv_tv_statusGuide, status.guide, status.guide.count)
    if (status.vod.lastSuccessMs != null || status.vod.error != null) record(CommonR.string.fork_iptv_tv_statusVod, status.vod, status.vod.count)
    if (status.running) {
        SettingsFooterText(stringResource(CommonR.string.fork_iptv_tv_readingCount, status.count))
    }
}

@Composable
private fun TvIptvAccountRows(account: XtreamAccount) {
    SettingsInfoRow(stringResource(CommonR.string.fork_iptv_tv_accountStatus), account.status ?: "—")
    account.expiresAtMs?.let {
        SettingsInfoRow(stringResource(CommonR.string.fork_iptv_tv_accountExpires), java.text.DateFormat.getDateInstance().format(java.util.Date(it)))
    }
    if (account.maxConnections != null) {
        SettingsInfoRow(
            stringResource(CommonR.string.fork_iptv_tv_accountConnections),
            "${account.activeConnections ?: 0} / ${account.maxConnections}",
        )
    }
}

/** Type (new sources only), name, and the address or Xtream login. */
@Composable
private fun TvIptvConnectionGroup(
    config: IptvSourceConfig,
    onChange: (IptvSourceConfig) -> Unit,
    reveal: Boolean,
    onReveal: (Boolean) -> Unit,
    isNew: Boolean,
    firstFocus: FocusRequester?,
) {
    SettingsGroup(title = stringResource(CommonR.string.fork_iptv_tv_connection)) {
        if (isNew) {
            TvIptvPickerRow(
                label = stringResource(CommonR.string.fork_iptv_tv_type),
                options = listOf(
                    IptvSourceType.M3U_URL to stringResource(CommonR.string.fork_iptv_tv_typeM3u),
                    IptvSourceType.XTREAM to stringResource(CommonR.string.fork_iptv_tv_typeXtream),
                ),
                selected = config.type,
                onSelect = { onChange(config.copy(type = it)) },
                focusRequester = firstFocus,
            )
        }
        TvIptvTextRow(stringResource(CommonR.string.fork_iptv_tv_name), config.name, { onChange(config.copy(name = it)) })
        when (config.type) {
            IptvSourceType.M3U_URL -> TvIptvTextRow(
                stringResource(CommonR.string.fork_iptv_tv_address),
                config.m3uUrl,
                { onChange(config.copy(m3uUrl = it.trim())) },
                keyboardType = KeyboardType.Uri,
            )
            IptvSourceType.M3U_FILE -> SettingsInfoRow(stringResource(CommonR.string.fork_iptv_tv_file), config.m3uFileName.orEmpty())
            IptvSourceType.XTREAM -> {
                TvIptvTextRow(stringResource(CommonR.string.fork_iptv_tv_server), config.xtreamServer, { onChange(config.copy(xtreamServer = it.trim())) }, keyboardType = KeyboardType.Uri)
                TvIptvTextRow(stringResource(CommonR.string.fork_iptv_tv_username), config.xtreamUsername, { onChange(config.copy(xtreamUsername = it.trim())) })
                TvIptvTextRow(
                    stringResource(CommonR.string.fork_iptv_tv_password),
                    config.xtreamPassword,
                    { onChange(config.copy(xtreamPassword = it)) },
                    masked = true,
                    reveal = reveal,
                )
                SettingsToggleRow(label = stringResource(CommonR.string.fork_iptv_tv_showPassword), checked = reveal, onCheckedChange = onReveal)
            }
        }
    }
}

/** Use the source's guide, the guide addresses (add, edit, remove). */
@Composable
private fun TvIptvGuideGroup(config: IptvSourceConfig, onChange: (IptvSourceConfig) -> Unit) {
    var editing by remember { mutableStateOf<Int?>(null) }
    var menu by remember { mutableStateOf<Int?>(null) }
    SettingsGroup(title = stringResource(CommonR.string.fork_iptv_tv_guide)) {
        SettingsToggleRow(
            label = stringResource(CommonR.string.fork_iptv_tv_useSourceGuide),
            checked = config.useSourceEpg,
            onCheckedChange = { onChange(config.copy(useSourceEpg = it)) },
        )
        config.epgUrls.forEachIndexed { i, url ->
            androidx.compose.runtime.key(i) {
                org.siloserver.silo.tv.ui.screens.settings.SettingsValueRow(
                    label = stringResource(CommonR.string.fork_iptv_tv_guideAddressN, i + 1),
                    value = url,
                    onClick = { menu = i },
                )
            }
        }
        SettingsActionRow(label = stringResource(CommonR.string.fork_iptv_tv_addGuide), onClick = { editing = -1 })
    }
    menu?.let { i ->
        val close = { menu = null }
        TvIptvActionDialog(
            title = stringResource(CommonR.string.fork_iptv_tv_guideAddressN, i + 1),
            actions = listOf(
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_edit)) { close(); editing = i },
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_delete), TvDialogActionStyle.Destructive) {
                    close()
                    onChange(config.copy(epgUrls = config.epgUrls.filterIndexed { j, _ -> j != i }))
                },
                TvIptvAction(stringResource(CommonR.string.common_cancel), onClick = close),
            ),
            onDismiss = close,
        )
    }
    editing?.let { i ->
        TvTextInputDialog(
            title = stringResource(CommonR.string.fork_iptv_tv_addGuide),
            label = stringResource(CommonR.string.fork_iptv_tv_address),
            confirmLabel = stringResource(CommonR.string.fork_iptv_tv_ok),
            initialValue = config.epgUrls.getOrNull(i).orEmpty(),
            keyboardType = KeyboardType.Uri,
            onConfirm = { text ->
                editing = null
                val t = text.trim()
                val list = config.epgUrls.toMutableList()
                if (i in list.indices) list[i] = t else list += t
                onChange(config.copy(epgUrls = list.filter { it.isNotEmpty() }))
            },
            onDismiss = { editing = null },
        )
    }
}

/** User agent and referrer sent with the source's requests. */
@Composable
private fun TvIptvAdvancedGroup(config: IptvSourceConfig, onChange: (IptvSourceConfig) -> Unit) {
    SettingsGroup(title = stringResource(CommonR.string.fork_iptv_tv_advanced)) {
        TvIptvTextRow(
            stringResource(CommonR.string.fork_iptv_tv_userAgent),
            config.userAgent.orEmpty(),
            { onChange(config.copy(userAgent = it.trim().ifEmpty { null })) },
            placeholder = IptvSourceConfig.DEFAULT_USER_AGENT,
        )
        TvIptvTextRow(
            stringResource(CommonR.string.fork_iptv_tv_referrer),
            config.referrer.orEmpty(),
            { onChange(config.copy(referrer = it.trim().ifEmpty { null })) },
            keyboardType = KeyboardType.Uri,
        )
    }
}

/** Refresh intervals, guide shift and window, numbering, VOD and Xtream stream options. */
@Composable
private fun TvIptvRefreshGroup(config: IptvSourceConfig, onChange: (IptvSourceConfig) -> Unit) {
    SettingsGroup(title = stringResource(CommonR.string.fork_iptv_tv_refreshAndNumbers)) {
        TvIptvPickerRow(
            stringResource(CommonR.string.fork_iptv_tv_playlistRefresh),
            listOf(6, 12, 24, 48, 72, 168).map { it to hoursLabel(it) },
            config.playlistRefreshHours,
            { onChange(config.copy(playlistRefreshHours = it)) },
        )
        TvIptvPickerRow(
            stringResource(CommonR.string.fork_iptv_tv_guideRefresh),
            listOf(3, 6, 12, 24, 48).map { it to hoursLabel(it) },
            config.epgRefreshHours,
            { onChange(config.copy(epgRefreshHours = it)) },
        )
        TvIptvPickerRow(
            stringResource(CommonR.string.fork_iptv_tv_guideShift),
            (-24..24).map { it * 30 }.map { it to shiftLabel(it) },
            config.epgShiftMinutes,
            { onChange(config.copy(epgShiftMinutes = it)) },
        )
        TvIptvPickerRow(
            stringResource(CommonR.string.fork_iptv_tv_guidePast),
            (0..7).map { it to pluralDays(it) },
            config.epgPastDays,
            { onChange(config.copy(epgPastDays = it)) },
        )
        TvIptvPickerRow(
            stringResource(CommonR.string.fork_iptv_tv_guideFuture),
            (1..14).map { it to pluralDays(it) },
            config.epgFutureDays,
            { onChange(config.copy(epgFutureDays = it)) },
        )
        TvIptvPickerRow(
            stringResource(CommonR.string.fork_iptv_tv_numbering),
            listOf(
                IptvChannelNumbering.PLAYLIST to stringResource(CommonR.string.fork_iptv_tv_numberingPlaylist),
                IptvChannelNumbering.AUTOMATIC to stringResource(CommonR.string.fork_iptv_tv_numberingAuto),
            ),
            config.numbering,
            { onChange(config.copy(numbering = it)) },
        )
        if (config.isXtream) {
            SettingsToggleRow(
                label = stringResource(CommonR.string.fork_iptv_tv_includeVod),
                checked = config.includeVod,
                onCheckedChange = { onChange(config.copy(includeVod = it)) },
            )
            TvIptvPickerRow(
                stringResource(CommonR.string.fork_iptv_tv_streamFormat),
                listOf("ts" to "MPEG-TS", "m3u8" to "HLS"),
                config.xtreamOutput,
                { onChange(config.copy(xtreamOutput = it)) },
            )
            SettingsToggleRow(
                label = stringResource(CommonR.string.fork_iptv_tv_timeshiftPhp),
                checked = config.xtreamTimeshiftPhp,
                onCheckedChange = { onChange(config.copy(xtreamTimeshiftPhp = it)) },
            )
        } else {
            SettingsToggleRow(
                label = stringResource(CommonR.string.fork_iptv_tv_moviesAsVod),
                checked = config.m3uMoviesAsVod,
                onCheckedChange = { onChange(config.copy(m3uMoviesAsVod = it)) },
            )
        }
    }
}

@Composable
private fun pluralDays(n: Int): String = pluralStringResource(CommonR.plurals.fork_iptv_tv_days, n, n)
