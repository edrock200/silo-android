package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import android.widget.Toast
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.screens.settings.SettingsNavigationRow
import org.siloserver.silo.android.ui.screens.settings.SettingsPageScaffold
import org.siloserver.silo.android.ui.screens.settings.SettingsRow
import org.siloserver.silo.android.ui.screens.settings.SettingsSection
import org.siloserver.silo.android.ui.screens.settings.SettingsSwitchRow
import org.siloserver.silo.android.ui.screens.settings.settingsSwitchColors
import org.siloserver.silo.android.ui.theme.SiloDestructive
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvRefreshStatus
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvSource

/** Keywords of the Settings overview's Live TV row (English, like the fork's strings). */
internal fun liveTvSettingsSearchTerms(): Array<String> =
    arrayOf("live tv", "iptv", "tv", "channels", "guide", "epg", "m3u", "xtream", "playlist", "recordings", "parental", "pin")

/** The Settings overview's "Live TV" section (one row opening [IptvRoutes.SETTINGS]). */
@Composable
fun LiveTvSettingsOverviewSection(onOpen: () -> Unit) {
    val repository: IptvRepository = koinInject()
    val sources by repository.sources.collectAsState()
    SettingsSection(title = null) {
        SettingsNavigationRow(
            label = stringResource(CommonR.string.fork_iptv_phone_tabLabel),
            icon = Icons.Filled.LiveTv,
            value = sources.size.takeIf { it > 0 }?.let { stringResource(CommonR.string.fork_iptv_phone_sourcesCount, it) },
            onClick = onOpen,
        )
    }
}

/** Settings → Live TV: the profile's sources, Add source, reorder, IPTV PIN and "Show locked groups". */
@Composable
internal fun IptvSettingsScreen(onBack: () -> Unit, onNavigate: (String) -> Unit) {
    val repository: IptvRepository = koinInject()
    val sources by repository.sources.collectAsState()
    val unlocked by repository.parentalUnlocked.collectAsState()
    val revision by repository.dataRevision.collectAsState()
    // Null until it is known, so that a stored PIN is never offered as new.
    val storedPin by produceState<Boolean?>(null, revision) { value = repository.hasParentalPin() }
    val hasPin = storedPin == true
    var currentPin by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var reorder by rememberSaveable { mutableStateOf(false) }
    var pinFlow by remember { mutableStateOf<PinFlow?>(null) }
    var unlockDialog by remember { mutableStateOf(false) }

    SettingsPageScaffold(title = stringResource(CommonR.string.fork_iptv_phone_tabLabel), onBackClick = onBack) {
        item(key = "sources") {
            SettingsSection(
                title = stringResource(CommonR.string.fork_iptv_phone_sources),
                footer = stringResource(CommonR.string.fork_iptv_phone_sourcesFooter),
            ) {
                sources.forEachIndexed { index, source ->
                    SourceRow(
                        source = source,
                        status = repository.status(source.id).collectAsState().value,
                        reorder = reorder,
                        canUp = index > 0,
                        canDown = index < sources.lastIndex,
                        onMove = { delta ->
                            val ids = GroupBarModel.move(sources.map { it.id }, index, delta)
                            scope.launch { repository.reorderSources(ids) }
                        },
                        onEnabled = { on -> scope.launch { repository.setEnabled(source.id, on) } },
                        onClick = { onNavigate(IptvRoutes.sourceSettings(source.id)) },
                    )
                }
                SettingsNavigationRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_addSource),
                    onClick = { onNavigate(IptvRoutes.addSource()) },
                )
                if (sources.size > 1) {
                    SettingsNavigationRow(
                        label = stringResource(if (reorder) CommonR.string.fork_iptv_phone_done else CommonR.string.fork_iptv_phone_reorderSources),
                        onClick = { reorder = !reorder },
                        showChevron = false,
                    )
                }
            }
        }
        item(key = "parental") {
            SettingsSection(
                title = stringResource(CommonR.string.fork_iptv_phone_parental),
                footer = stringResource(CommonR.string.fork_iptv_phone_parentalFooter),
            ) {
                SettingsNavigationRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_pinTitle),
                    value = stringResource(if (hasPin) CommonR.string.fork_iptv_phone_pinSet else CommonR.string.fork_iptv_phone_pinNotSet),
                    onClick = {
                        currentPin = null
                        pinFlow = when (storedPin) {
                            true -> PinFlow.VerifyForChange
                            false -> PinFlow.New
                            null -> null
                        }
                    },
                )
                if (hasPin) {
                    SettingsNavigationRow(
                        label = stringResource(CommonR.string.fork_iptv_phone_pinRemove),
                        labelColor = SiloDestructive,
                        onClick = { pinFlow = PinFlow.VerifyForRemove },
                        showChevron = false,
                    )
                }
                SettingsSwitchRow(
                    label = stringResource(CommonR.string.fork_iptv_phone_showLockedGroups),
                    checked = unlocked,
                    enabled = hasPin,
                    onCheckedChange = { on -> if (on) unlockDialog = true else repository.lockParental() },
                )
            }
        }
    }

    if (unlockDialog) {
        IptvPinDialog(
            title = stringResource(CommonR.string.fork_iptv_phone_showLocked),
            onDismiss = { unlockDialog = false },
            onPin = { pin ->
                scope.launch {
                    if (repository.unlockParental(pin)) unlockDialog = false else toast(context, CommonR.string.fork_iptv_phone_wrongPin)
                }
            },
        )
    }
    when (val flow = pinFlow) {
        null -> Unit
        PinFlow.New -> IptvPinDialog(
            title = stringResource(CommonR.string.fork_iptv_phone_pinNew),
            message = stringResource(CommonR.string.fork_iptv_phone_pinNewBody),
            onDismiss = { pinFlow = null },
            onPin = { pin ->
                scope.launch {
                    if (!repository.setParentalPin(pin, currentPin)) {
                        toast(context, CommonR.string.fork_iptv_ui_error_pinNotSaved)
                        return@launch
                    }
                    pinFlow = null
                    toast(context, CommonR.string.fork_iptv_phone_pinSaved)
                }
            },
        )
        PinFlow.VerifyForChange, PinFlow.VerifyForRemove -> IptvPinDialog(
            title = stringResource(CommonR.string.fork_iptv_phone_pinCurrent),
            onDismiss = { pinFlow = null },
            onPin = { pin ->
                scope.launch {
                    if (!repository.isParentalPin(pin)) {
                        toast(context, CommonR.string.fork_iptv_phone_wrongPin)
                        return@launch
                    }
                    if (flow == PinFlow.VerifyForRemove) {
                        if (!repository.setParentalPin(null, pin)) {
                            toast(context, CommonR.string.fork_iptv_ui_error_pinNotSaved)
                            return@launch
                        }
                        pinFlow = null
                        toast(context, CommonR.string.fork_iptv_phone_pinRemoved)
                    } else {
                        currentPin = pin
                        pinFlow = PinFlow.New
                    }
                }
            },
        )
    }
}

private enum class PinFlow { New, VerifyForChange, VerifyForRemove }

internal fun toast(context: android.content.Context, res: Int) {
    Toast.makeText(context, res, Toast.LENGTH_SHORT).show()
}

@Composable
private fun SourceRow(
    source: IptvSource,
    status: IptvRefreshStatus,
    reorder: Boolean,
    canUp: Boolean,
    canDown: Boolean,
    onMove: (Int) -> Unit,
    onEnabled: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lines = buildList {
        add(source.config.displaySubtitle)
        val count = status.playlist.count
        val updated = status.playlist.lastSuccessMs
        when {
            status.running -> add(resources.getString(CommonR.string.fork_iptv_phone_refreshing))
            updated != null -> add(resources.getString(CommonR.string.fork_iptv_phone_channelsUpdated, count, relativeTime(updated)))
        }
    }
    val error = if (status.running) null else iptvSyncErrorText(context, status.playlist.error)
    SettingsRow(
        label = source.name,
        description = (lines + listOfNotNull(error)).joinToString("\n"),
        onClick = onClick,
        trailing = {
            if (reorder) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onMove(-1) }, enabled = canUp) {
                        Icon(Icons.Filled.KeyboardArrowUp, stringResource(CommonR.string.fork_iptv_phone_moveUp), tint = SiloOnSurface)
                    }
                    IconButton(onClick = { onMove(1) }, enabled = canDown) {
                        Icon(Icons.Filled.KeyboardArrowDown, stringResource(CommonR.string.fork_iptv_phone_moveDown), tint = SiloOnSurface)
                    }
                }
            } else {
                Switch(checked = source.enabled, onCheckedChange = onEnabled, colors = settingsSwitchColors())
            }
        },
    )
}

/** A text field dialog (rename, number, minutes…). */
@Composable
internal fun IptvTextDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    numeric: Boolean = false,
    secret: Boolean = false,
    label: String? = null,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = label?.let { { Text(it) } },
                    visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text(stringResource(CommonR.string.fork_iptv_phone_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(CommonR.string.common_cancel)) } },
    )
}
