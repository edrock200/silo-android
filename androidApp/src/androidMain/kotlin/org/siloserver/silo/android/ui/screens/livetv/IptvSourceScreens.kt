package org.siloserver.silo.android.ui.screens.livetv

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.components.SiloConfirmDialog
import org.siloserver.silo.android.ui.screens.settings.SettingsDestructiveRow
import org.siloserver.silo.android.ui.screens.settings.SettingsIndexedDropdownRow
import org.siloserver.silo.android.ui.screens.settings.SettingsNavigationRow
import org.siloserver.silo.android.ui.screens.settings.SettingsPageScaffold
import org.siloserver.silo.android.ui.screens.settings.SettingsRow
import org.siloserver.silo.android.ui.screens.settings.SettingsSection
import org.siloserver.silo.android.ui.screens.settings.SettingsSwitchRow
import org.siloserver.silo.android.ui.theme.SiloDestructive
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvChannelNumbering
import org.siloserver.silo.common.iptv.IptvError
import org.siloserver.silo.common.iptv.IptvRefreshKind
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvResult
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvSourceConfig
import org.siloserver.silo.common.iptv.IptvSourceType
import org.siloserver.silo.common.iptv.IptvSyncPhase
import org.siloserver.silo.common.iptv.IptvSyncRecord
import org.siloserver.silo.common.iptv.xtream.XtreamAccount

// ---------------------------------------------------------------------------
// Shared fields
// ---------------------------------------------------------------------------

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    trailing: (@Composable () -> Unit)? = null,
) {
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret && !shown) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, autoCorrectEnabled = false),
        trailingIcon = when {
            trailing != null -> trailing
            secret -> {
                {
                    IconButton(onClick = { shown = !shown }) {
                        Icon(
                            if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            stringResource(if (shown) CommonR.string.fork_iptv_phone_hidePassword else CommonR.string.fork_iptv_phone_showPassword),
                        )
                    }
                }
            }
            else -> null
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

/** Name, address/file/login fields of a source type. */
@Composable
private fun ConnectionFields(
    config: IptvSourceConfig,
    onChange: (IptvSourceConfig) -> Unit,
    onPickFile: () -> Unit,
    fileBusy: Boolean,
) {
    Field(stringResource(CommonR.string.fork_iptv_phone_fieldName), config.name, { onChange(config.copy(name = it)) })
    when (config.type) {
        IptvSourceType.M3U_URL -> Field(
            stringResource(CommonR.string.fork_iptv_phone_fieldPlaylist),
            config.m3uUrl,
            { onChange(config.copy(m3uUrl = it)) },
            keyboard = KeyboardType.Uri,
        )
        IptvSourceType.M3U_FILE -> SettingsRow(
            label = stringResource(CommonR.string.fork_iptv_phone_fieldFile),
            value = config.m3uFileName ?: stringResource(CommonR.string.fork_iptv_phone_chooseFile),
            onClick = onPickFile,
            trailing = { if (fileBusy) CircularProgressIndicator(modifier = Modifier.padding(4.dp)) },
        )
        IptvSourceType.XTREAM -> {
            Field(stringResource(CommonR.string.fork_iptv_phone_fieldServer), config.xtreamServer, { onChange(config.copy(xtreamServer = it)) }, keyboard = KeyboardType.Uri)
            Field(stringResource(CommonR.string.fork_iptv_phone_fieldUsername), config.xtreamUsername, { onChange(config.copy(xtreamUsername = it)) })
            Field(stringResource(CommonR.string.fork_iptv_phone_fieldPassword), config.xtreamPassword, { onChange(config.copy(xtreamPassword = it)) }, secret = true)
        }
    }
}

/** The guide address list: one field per address, plus an empty one to add. */
@Composable
private fun GuideUrlFields(urls: List<String>, onChange: (List<String>) -> Unit) {
    val list = urls + ""
    list.forEachIndexed { i, url ->
        Field(
            label = stringResource(CommonR.string.fork_iptv_phone_fieldGuide, i + 1),
            value = url,
            onChange = { v ->
                if (i < urls.size) onChange(urls.toMutableList().also { it[i] = v }) else if (v.isNotEmpty()) onChange(urls + v)
            },
            keyboard = KeyboardType.Uri,
            trailing = if (i < urls.size) {
                {
                    IconButton(onClick = { onChange(urls.filterIndexed { j, _ -> j != i }) }) {
                        Icon(Icons.Outlined.Close, stringResource(CommonR.string.fork_iptv_phone_remove))
                    }
                }
            } else null,
        )
    }
}

@Composable
private fun AdvancedFields(config: IptvSourceConfig, onChange: (IptvSourceConfig) -> Unit) {
    Field(stringResource(CommonR.string.fork_iptv_phone_fieldUserAgent), config.userAgent.orEmpty(), { onChange(config.copy(userAgent = it)) })
    Field(stringResource(CommonR.string.fork_iptv_phone_fieldReferrer), config.referrer.orEmpty(), { onChange(config.copy(referrer = it)) }, keyboard = KeyboardType.Uri)
}

/** The picked file's display name. */
private fun displayName(context: android.content.Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull()

@Composable
private fun rememberPlaylistPicker(
    repository: IptvRepository,
    onBusy: (Boolean) -> Unit,
    onPicked: (path: String, name: String?) -> Unit,
    onError: (IptvError) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        onBusy(true)
        scope.launch {
            val name = displayName(context, uri)
            when (val r = repository.importPlaylistFile(uri)) {
                is IptvResult.Ok -> onPicked(r.value, name)
                is IptvResult.Failed -> onError(r.error)
            }
            onBusy(false)
        }
    }
    return { launcher.launch(arrayOf("*/*")) }
}

@Composable
private fun AccountInfo(account: XtreamAccount) {
    val df = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    val parts = listOfNotNull(
        account.status?.let { stringResource(CommonR.string.fork_iptv_phone_accountStatus, it) },
        account.expiresAtMs?.let { stringResource(CommonR.string.fork_iptv_phone_accountExpires, df.format(Date(it))) },
        account.maxConnections?.let { stringResource(CommonR.string.fork_iptv_phone_accountConnections, account.activeConnections ?: 0, it) },
        stringResource(CommonR.string.fork_iptv_phone_accountTrial).takeIf { account.isTrial },
    )
    SettingsRow(
        label = stringResource(if (account.isActive) CommonR.string.fork_iptv_phone_accountActive else CommonR.string.fork_iptv_phone_accountInactive),
        description = parts.joinToString("\n"),
        labelColor = if (account.isActive) SiloOnSurface else SiloDestructive,
    )
}

// ---------------------------------------------------------------------------
// Add source
// ---------------------------------------------------------------------------

/** Settings → Live TV → Add source. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IptvAddSourceScreen(onBack: () -> Unit) {
    val repository: IptvRepository = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(IptvSourceConfig(type = IptvSourceType.M3U_URL, name = "")) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var fileBusy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var account by remember { mutableStateOf<XtreamAccount?>(null) }
    var saving by remember { mutableStateOf(false) }
    var addedId by rememberSaveable { mutableStateOf<String?>(null) }
    val pick = rememberPlaylistPicker(
        repository,
        onBusy = { fileBusy = it },
        onPicked = { path, name ->
            config = config.copy(m3uFilePath = path, m3uFileName = name, name = config.name.ifBlank { name?.substringBeforeLast('.') ?: "" })
            error = null
        },
        onError = { error = iptvErrorText(context, it) },
    )

    addedId?.let { id ->
        AddProgress(repository, id, onDone = onBack)
        return
    }

    SettingsPageScaffold(title = stringResource(CommonR.string.fork_iptv_phone_addSource), onBackClick = onBack) {
        item(key = "type") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    IptvSourceType.M3U_URL to CommonR.string.fork_iptv_phone_typeM3uUrl,
                    IptvSourceType.M3U_FILE to CommonR.string.fork_iptv_phone_typeM3uFile,
                    IptvSourceType.XTREAM to CommonR.string.fork_iptv_phone_typeXtream,
                ).forEach { (t, label) ->
                    IptvPill(stringResource(label), selected = config.type == t, onClick = {
                        config = config.copy(type = t)
                        error = null
                        account = null
                    })
                }
            }
        }
        item(key = "connection") {
            SettingsSection(title = stringResource(CommonR.string.fork_iptv_phone_sectionSource)) {
                ConnectionFields(config, { config = it; error = null }, onPickFile = pick, fileBusy = fileBusy)
                if (config.isXtream) {
                    SettingsRow(
                        label = stringResource(CommonR.string.fork_iptv_phone_testLogin),
                        labelColor = SiloOnSurface,
                        enabled = !testing,
                        onClick = {
                            testing = true
                            error = null
                            account = null
                            scope.launch {
                                when (val r = repository.testXtreamLogin(config.xtreamServer, config.xtreamUsername, config.xtreamPassword, config.userAgent)) {
                                    is IptvResult.Ok -> account = r.value
                                    is IptvResult.Failed -> error = iptvErrorText(context, r.error)
                                }
                                testing = false
                            }
                        },
                        trailing = { if (testing) CircularProgressIndicator(modifier = Modifier.padding(4.dp)) },
                    )
                    account?.let { AccountInfo(it) }
                }
            }
        }
        item(key = "guide") {
            SettingsSection(
                title = stringResource(CommonR.string.fork_iptv_phone_sectionGuide),
                footer = stringResource(CommonR.string.fork_iptv_phone_guideFooter),
            ) {
                GuideUrlFields(config.epgUrls) { config = config.copy(epgUrls = it) }
            }
        }
        item(key = "advanced") {
            SettingsSection(title = null) {
                SettingsSwitchRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_advanced),
                    checked = advanced,
                    onCheckedChange = { advanced = it },
                )
                if (advanced) AdvancedFields(config) { config = it }
            }
        }
        error?.let { e ->
            item(key = "error") { Text(e, color = SiloDestructive, modifier = Modifier.padding(horizontal = 16.dp)) }
        }
        item(key = "save") {
            SettingsSection(title = null) {
                SettingsRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_addAndRead),
                    enabled = !saving && !fileBusy,
                    onClick = {
                        saving = true
                        error = null
                        scope.launch {
                            when (val r = repository.addSource(config)) {
                                is IptvResult.Ok -> addedId = r.value.id
                                is IptvResult.Failed -> error = iptvErrorText(context, r.error)
                            }
                            saving = false
                        }
                    },
                )
            }
        }
    }
}

/** After adding: the first read's progress, then back to the list. */
@Composable
private fun AddProgress(repository: IptvRepository, sourceId: String, onDone: () -> Unit) {
    val status by repository.status(sourceId).collectAsState()
    val context = LocalContext.current
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(status.running) {
        if (status.running) started = true
    }
    val finished = started && !status.running
    val failed = status.playlist.error ?: status.message?.takeIf { status.phase == IptvSyncPhase.FAILED }
    LaunchedEffect(finished, failed) {
        if (finished && failed == null) onDone()
    }
    SettingsPageScaffold(title = stringResource(CommonR.string.fork_iptv_phone_addSource), onBackClick = onDone) {
        item(key = "progress") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(16.dp)) {
                if (finished && failed != null) {
                    Text(iptvSyncErrorText(context, failed) ?: failed, color = SiloDestructive)
                    Text(stringResource(CommonR.string.fork_iptv_phone_addFailedHint), color = IptvDim)
                } else {
                    Text(phaseText(status.phase, status.count), color = SiloOnSurface)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(stringResource(CommonR.string.fork_iptv_phone_addBackgroundHint), color = IptvDim)
                }
            }
        }
        item(key = "done") {
            SettingsSection(title = null) {
                SettingsNavigationRow(label = stringResource(CommonR.string.fork_iptv_phone_done), onClick = onDone, showChevron = false)
            }
        }
    }
}

@Composable
private fun phaseText(phase: IptvSyncPhase, count: Int): String = when (phase) {
    IptvSyncPhase.PLAYLIST -> stringResource(CommonR.string.fork_iptv_phone_phasePlaylist, count)
    IptvSyncPhase.MOVIES -> stringResource(CommonR.string.fork_iptv_phone_phaseMovies, count)
    IptvSyncPhase.SERIES -> stringResource(CommonR.string.fork_iptv_phone_phaseSeries, count)
    IptvSyncPhase.GUIDE -> stringResource(CommonR.string.fork_iptv_phone_phaseGuide, count)
    IptvSyncPhase.MATCHING -> stringResource(CommonR.string.fork_iptv_phone_phaseMatching)
    else -> stringResource(CommonR.string.fork_iptv_phone_refreshing)
}

// ---------------------------------------------------------------------------
// Source settings
// ---------------------------------------------------------------------------

private val RefreshHourChoices = listOf(6, 12, 24, 48, 72, 168)
private val DayChoices = (0..7).toList()
private val ShiftChoices = (-12..12).map { it * 60 }

/** Settings → Live TV → a source: every setting, status, account, editors, refresh, remove. */
@Composable
internal fun IptvSourceSettingsScreen(sourceId: String, onBack: () -> Unit, onNavigate: (String) -> Unit) {
    val repository: IptvRepository = koinInject()
    val sources by repository.sources.collectAsState()
    val source = sources.firstOrNull { it.id == sourceId }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (source == null) {
        // Removed (or another profile): leave.
        LaunchedEffect(Unit) { if (repository.scope.value != null) onBack() }
        return
    }
    var draft by remember(source.id, source.config) { mutableStateOf(source.config) }
    var fileBusy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    val status by repository.status(sourceId).collectAsState()
    val revision by repository.dataRevision.collectAsState()
    val account by produceState<XtreamAccount?>(null, sourceId, revision) {
        value = if (source.config.isXtream) runCatching { repository.xtreamAccount(sourceId) }.getOrNull() else null
    }
    val pick = rememberPlaylistPicker(
        repository,
        onBusy = { fileBusy = it },
        onPicked = { path, name -> draft = draft.copy(m3uFilePath = path, m3uFileName = name) },
        onError = { error = iptvErrorText(context, it) },
    )
    val dirty = draft != source.config

    SettingsPageScaffold(title = source.name, onBackClick = onBack) {
        if (dirty) {
            item(key = "save") {
                SettingsSection(title = null, footer = error) {
                    SettingsRow(
                        label = stringResource(CommonR.string.fork_iptv_phone_saveChanges),
                        onClick = {
                            scope.launch {
                                when (val r = repository.updateSource(sourceId, draft)) {
                                    is IptvResult.Ok -> error = null
                                    is IptvResult.Failed -> error = iptvErrorText(context, r.error)
                                }
                            }
                        },
                    )
                    SettingsRow(label = stringResource(CommonR.string.fork_iptv_phone_discardChanges), onClick = { draft = source.config })
                }
            }
        }
        item(key = "status") {
            SettingsSection(title = stringResource(CommonR.string.fork_iptv_phone_sectionStatus)) {
                if (status.running) {
                    SettingsRow(label = phaseText(status.phase, status.count), trailing = { CircularProgressIndicator(modifier = Modifier.padding(4.dp)) })
                }
                StatusRow(stringResource(CommonR.string.fork_iptv_phone_statusPlaylist), status.playlist, CommonR.string.fork_iptv_phone_countChannels)
                StatusRow(stringResource(CommonR.string.fork_iptv_phone_statusGuide), status.guide, CommonR.string.fork_iptv_phone_countProgrammes)
                if (source.config.hasVod) {
                    StatusRow(stringResource(CommonR.string.fork_iptv_phone_statusVod), status.vod, CommonR.string.fork_iptv_phone_countItems)
                }
                SettingsRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_refreshNow),
                    enabled = !status.running,
                    onClick = { repository.refresh(sourceId, IptvRefreshKind.ALL) },
                )
                SettingsRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_refreshGuide),
                    enabled = !status.running,
                    onClick = { repository.refresh(sourceId, IptvRefreshKind.GUIDE) },
                )
            }
        }
        account?.let { a ->
            item(key = "account") {
                SettingsSection(title = stringResource(CommonR.string.fork_iptv_phone_sectionAccount)) { AccountInfo(a) }
            }
        }
        item(key = "editors") {
            SettingsSection(title = stringResource(CommonR.string.fork_iptv_phone_sectionChannels)) {
                SettingsNavigationRow(label = stringResource(CommonR.string.fork_iptv_phone_groupEditor), onClick = { onNavigate(IptvRoutes.groupEditor(sourceId)) })
                SettingsNavigationRow(label = stringResource(CommonR.string.fork_iptv_phone_channelEditor), onClick = { onNavigate(IptvRoutes.channelEditor(sourceId)) })
                SettingsIndexedDropdownRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_numbering),
                    value = stringResource(numberingLabel(draft.numbering)),
                    options = IptvChannelNumbering.entries.map { stringResource(numberingLabel(it)) },
                    selectedIndex = draft.numbering.ordinal,
                    onIndexSelected = { draft = draft.copy(numbering = IptvChannelNumbering.entries[it]) },
                )
            }
        }
        item(key = "connection") {
            SettingsSection(title = stringResource(CommonR.string.fork_iptv_phone_sectionSource)) {
                ConnectionFields(draft, { draft = it }, onPickFile = pick, fileBusy = fileBusy)
                if (draft.isXtream) {
                    SettingsIndexedDropdownRow(
                        label = stringResource(CommonR.string.fork_iptv_phone_xtreamOutput),
                        value = draft.xtreamOutput.uppercase(),
                        options = listOf("TS", "M3U8"),
                        selectedIndex = if (draft.xtreamOutput == "m3u8") 1 else 0,
                        onIndexSelected = { draft = draft.copy(xtreamOutput = if (it == 1) "m3u8" else "ts") },
                    )
                    SettingsSwitchRow(
                        label = stringResource(CommonR.string.fork_iptv_phone_xtreamTimeshiftPhp),
                        description = stringResource(CommonR.string.fork_iptv_phone_xtreamTimeshiftPhpHint),
                        checked = draft.xtreamTimeshiftPhp,
                        onCheckedChange = { draft = draft.copy(xtreamTimeshiftPhp = it) },
                    )
                }
            }
        }
        item(key = "guide") {
            SettingsSection(title = stringResource(CommonR.string.fork_iptv_phone_sectionGuide), footer = stringResource(CommonR.string.fork_iptv_phone_guideFooter)) {
                SettingsSwitchRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_useSourceGuide),
                    checked = draft.useSourceEpg,
                    onCheckedChange = { draft = draft.copy(useSourceEpg = it) },
                )
                GuideUrlFields(draft.epgUrls) { draft = draft.copy(epgUrls = it) }
                val shiftIndex = ShiftChoices.indexOf(draft.epgShiftMinutes).let { if (it < 0) ShiftChoices.indexOf(0) else it }
                SettingsIndexedDropdownRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_guideShift),
                    value = shiftLabel(draft.epgShiftMinutes),
                    options = ShiftChoices.map { shiftLabel(it) },
                    selectedIndex = shiftIndex,
                    onIndexSelected = { draft = draft.copy(epgShiftMinutes = ShiftChoices[it]) },
                )
                SettingsIndexedDropdownRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_guidePast),
                    value = draft.epgPastDays.toString(),
                    options = DayChoices.map { it.toString() },
                    selectedIndex = DayChoices.indexOf(draft.epgPastDays).coerceAtLeast(0),
                    onIndexSelected = { draft = draft.copy(epgPastDays = DayChoices[it]) },
                )
                SettingsIndexedDropdownRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_guideFuture),
                    value = draft.epgFutureDays.toString(),
                    options = DayChoices.drop(1).map { it.toString() },
                    selectedIndex = (DayChoices.indexOf(draft.epgFutureDays) - 1).coerceAtLeast(0),
                    onIndexSelected = { draft = draft.copy(epgFutureDays = DayChoices[it + 1]) },
                )
            }
        }
        item(key = "refresh") {
            SettingsSection(title = stringResource(CommonR.string.fork_iptv_phone_sectionRefresh)) {
                SettingsIndexedDropdownRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_refreshPlaylist),
                    value = hoursLabel(draft.playlistRefreshHours),
                    options = RefreshHourChoices.map { hoursLabel(it) },
                    selectedIndex = RefreshHourChoices.indexOf(draft.playlistRefreshHours).coerceAtLeast(0),
                    onIndexSelected = { draft = draft.copy(playlistRefreshHours = RefreshHourChoices[it]) },
                )
                SettingsIndexedDropdownRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_refreshGuideEvery),
                    value = hoursLabel(draft.epgRefreshHours),
                    options = RefreshHourChoices.map { hoursLabel(it) },
                    selectedIndex = RefreshHourChoices.indexOf(draft.epgRefreshHours).coerceAtLeast(0),
                    onIndexSelected = { draft = draft.copy(epgRefreshHours = RefreshHourChoices[it]) },
                )
            }
        }
        item(key = "vod") {
            SettingsSection(title = stringResource(CommonR.string.fork_iptv_phone_sectionVod)) {
                if (draft.isXtream) {
                    SettingsSwitchRow(
                        label = stringResource(CommonR.string.fork_iptv_phone_includeVod),
                        checked = draft.includeVod,
                        onCheckedChange = { draft = draft.copy(includeVod = it) },
                    )
                } else {
                    SettingsSwitchRow(
                        label = stringResource(CommonR.string.fork_iptv_phone_m3uMovies),
                        description = stringResource(CommonR.string.fork_iptv_phone_m3uMoviesHint),
                        checked = draft.m3uMoviesAsVod,
                        onCheckedChange = { draft = draft.copy(m3uMoviesAsVod = it) },
                    )
                }
            }
        }
        item(key = "advanced") {
            SettingsSection(title = stringResource(CommonR.string.fork_iptv_phone_advanced)) { AdvancedFields(draft) { draft = it } }
        }
        item(key = "remove") {
            SettingsSection(title = null) {
                SettingsDestructiveRow(label = stringResource(CommonR.string.fork_iptv_phone_removeSource), onClick = { confirmRemove = true })
            }
        }
    }
    if (confirmRemove) {
        SiloConfirmDialog(
            title = stringResource(CommonR.string.fork_iptv_phone_removeSourceTitle),
            body = stringResource(CommonR.string.fork_iptv_phone_removeSourceBody, source.name),
            confirmLabel = stringResource(CommonR.string.fork_iptv_phone_remove),
            onConfirm = {
                confirmRemove = false
                scope.launch {
                    repository.removeSource(sourceId)
                    onBack()
                }
            },
            onDismiss = { confirmRemove = false },
        )
    }
}

@Composable
private fun StatusRow(label: String, record: IptvSyncRecord, countRes: Int) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lines = buildList {
        record.lastSuccessMs?.let {
            add(resources.getString(CommonR.string.fork_iptv_phone_lastSuccess, relativeTime(it)) + " · " + resources.getString(countRes, record.count))
        }
        if (record.lastSuccessMs == null && record.lastAttemptMs == null) add(resources.getString(CommonR.string.fork_iptv_phone_neverRead))
        iptvSyncErrorText(context, record.error)?.let { add(it) }
    }
    SettingsRow(
        label = label,
        description = lines.joinToString("\n"),
        labelColor = if (record.error != null) SiloDestructive else SiloOnSurface,
    )
}

private fun numberingLabel(n: IptvChannelNumbering): Int = when (n) {
    IptvChannelNumbering.PLAYLIST -> CommonR.string.fork_iptv_phone_numberingPlaylist
    IptvChannelNumbering.AUTOMATIC -> CommonR.string.fork_iptv_phone_numberingAutomatic
}

@Composable
private fun hoursLabel(h: Int): String =
    if (h % 24 == 0) stringResource(CommonR.string.fork_iptv_phone_everyDays, h / 24) else stringResource(CommonR.string.fork_iptv_phone_everyHours, h)

@Composable
private fun shiftLabel(minutes: Int): String = when {
    minutes == 0 -> stringResource(CommonR.string.fork_iptv_phone_shiftNone)
    else -> stringResource(CommonR.string.fork_iptv_phone_shiftHours, (if (minutes > 0) "+" else "") + (minutes / 60))
}
