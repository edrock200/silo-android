package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvError
import org.siloserver.silo.common.iptv.IptvRefreshStatus
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvSource
import org.siloserver.silo.tv.ui.components.TvDialogActionStyle
import org.siloserver.silo.tv.ui.components.TvTextInputDialog
import org.siloserver.silo.tv.ui.screens.settings.SettingsActionRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsFooterText
import org.siloserver.silo.tv.ui.screens.settings.SettingsGroup
import org.siloserver.silo.tv.ui.screens.settings.SettingsToggleRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsValueRow
import org.siloserver.silo.tv.ui.theme.Spacing

/**
 * Settings → Live TV: the profile's IPTV sources (status, on/off, order,
 * refresh, their settings), Add source, the IPTV PIN and showing locked
 * groups. The forms open as full-screen pages on the outer NavHost.
 */
@Composable
internal fun TvIptvSettingsPane(firstFocusRequester: FocusRequester) {
    val repository: IptvRepository = koinInject()
    val sources by repository.sources.collectAsState()
    val unlocked by repository.parentalUnlocked.collectAsState()
    val revision by repository.dataRevision.collectAsState()
    val scope = rememberCoroutineScope()
    // Null until it is known, so that a stored PIN is never offered as new.
    var storedPin by remember { mutableStateOf<Boolean?>(null) }
    val hasPin = storedPin == true
    var currentPin by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(revision) { storedPin = repository.hasParentalPin() }
    var chosen by remember { mutableStateOf<IptvSource?>(null) }
    var pinDialog by remember { mutableStateOf<PinStep?>(null) }
    var pinError by remember { mutableStateOf<String?>(null) }
    var pinMenu by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = Spacing.xxxl),
    ) {
        item(key = "sources") {
            SettingsGroup(title = stringResource(CommonR.string.fork_iptv_tv_sources)) {
                sources.forEachIndexed { index, source ->
                    val status by repository.status(source.id).collectAsState()
                    SettingsValueRow(
                        label = source.name,
                        value = sourceValue(source, status),
                        onClick = { chosen = source },
                        focusRequester = firstFocusRequester.takeIf { index == 0 },
                    )
                    SettingsFooterText(sourceFooter(source, status))
                }
                SettingsActionRow(
                    label = stringResource(CommonR.string.fork_iptv_tv_addSource),
                    onClick = { TvIptvNav.open(IptvRoutes.addSource()) },
                    focusRequester = firstFocusRequester.takeIf { sources.isEmpty() },
                )
                SettingsFooterText(stringResource(CommonR.string.fork_iptv_tv_sourcesFooter))
            }
        }
        item(key = "parental") {
            SettingsGroup(title = stringResource(CommonR.string.fork_iptv_tv_parental)) {
                SettingsValueRow(
                    label = stringResource(CommonR.string.fork_iptv_tv_pin),
                    value = stringResource(if (hasPin) CommonR.string.fork_iptv_tv_pinSet else CommonR.string.fork_iptv_tv_pinNotSet),
                    onClick = {
                        pinError = null
                        currentPin = null
                        when (storedPin) {
                            true -> pinMenu = true
                            false -> pinDialog = PinStep.New
                            null -> Unit
                        }
                    },
                )
                SettingsToggleRow(
                    label = stringResource(CommonR.string.fork_iptv_tv_showLockedGroups),
                    checked = unlocked,
                    enabled = hasPin,
                    onCheckedChange = { on ->
                        pinError = null
                        if (on) pinDialog = PinStep.Unlock else repository.lockParental()
                    },
                )
                SettingsFooterText(stringResource(CommonR.string.fork_iptv_tv_parentalFooter))
            }
        }
    }

    chosen?.let { source ->
        val close = { chosen = null }
        val index = sources.indexOfFirst { it.id == source.id }
        TvIptvActionDialog(
            title = source.name,
            message = source.config.displaySubtitle,
            actions = buildList {
                add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_sourceSettings), TvDialogActionStyle.Primary) {
                    close()
                    TvIptvNav.open(IptvRoutes.sourceSettings(source.id))
                })
                add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_refreshNow)) {
                    close()
                    repository.refresh(source.id)
                })
                add(TvIptvAction(stringResource(if (source.enabled) CommonR.string.fork_iptv_tv_turnOff else CommonR.string.fork_iptv_tv_turnOn)) {
                    close()
                    scope.launch { repository.setEnabled(source.id, !source.enabled) }
                })
                if (index > 0) {
                    add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_moveUp)) {
                        close()
                        scope.launch { repository.reorderSources(sources.moved(index, -1).map { it.id }) }
                    })
                }
                if (index in 0 until sources.lastIndex) {
                    add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_moveDown)) {
                        close()
                        scope.launch { repository.reorderSources(sources.moved(index, 1).map { it.id }) }
                    })
                }
                add(TvIptvAction(stringResource(CommonR.string.common_cancel), onClick = close))
            },
            onDismiss = close,
        )
    }

    if (pinMenu) {
        val close = { pinMenu = false }
        TvIptvActionDialog(
            title = stringResource(CommonR.string.fork_iptv_tv_pin),
            actions = listOf(
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_changePin)) { close(); pinDialog = PinStep.CheckForChange },
                TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_removePin), TvDialogActionStyle.Destructive) { close(); pinDialog = PinStep.CheckForRemove },
                TvIptvAction(stringResource(CommonR.string.common_cancel), onClick = close),
            ),
            onDismiss = close,
        )
    }

    pinDialog?.let { step ->
        val close = { pinDialog = null }
        val wrong = stringResource(CommonR.string.fork_iptv_tv_pinWrong)
        val tooShort = stringResource(CommonR.string.fork_iptv_tv_pinTooShort)
        val notSaved = stringResource(CommonR.string.fork_iptv_ui_error_pinNotSaved)
        TvTextInputDialog(
            title = stringResource(
                when (step) {
                    PinStep.New -> CommonR.string.fork_iptv_tv_newPin
                    PinStep.Unlock -> CommonR.string.fork_iptv_tv_showLockedGroups
                    PinStep.CheckForChange, PinStep.CheckForRemove -> CommonR.string.fork_iptv_tv_currentPin
                },
            ),
            label = stringResource(CommonR.string.fork_iptv_tv_pin),
            confirmLabel = stringResource(CommonR.string.fork_iptv_tv_ok),
            keyboardType = KeyboardType.NumberPassword,
            errorMessage = pinError,
            onConfirm = { pin ->
                scope.launch {
                    when (step) {
                        PinStep.New -> if (pin.length < 4) {
                            pinError = tooShort
                        } else if (repository.setParentalPin(pin, currentPin)) {
                            storedPin = true
                            close()
                        } else {
                            pinError = notSaved
                        }
                        PinStep.Unlock -> if (repository.unlockParental(pin)) close() else pinError = wrong
                        PinStep.CheckForChange -> if (repository.isParentalPin(pin)) {
                            currentPin = pin
                            pinError = null
                            pinDialog = PinStep.New
                        } else {
                            pinError = wrong
                        }
                        PinStep.CheckForRemove -> if (repository.isParentalPin(pin)) {
                            if (repository.setParentalPin(null, pin)) {
                                storedPin = false
                                close()
                            } else {
                                pinError = notSaved
                            }
                        } else {
                            pinError = wrong
                        }
                    }
                }
            },
            onDismiss = close,
        )
    }
}

private enum class PinStep { New, Unlock, CheckForChange, CheckForRemove }

@Composable
private fun sourceValue(source: IptvSource, status: IptvRefreshStatus): String = when {
    !source.enabled -> stringResource(CommonR.string.fork_iptv_tv_off)
    status.running -> stringResource(CommonR.string.fork_iptv_tv_refreshing)
    status.playlist.error != null -> stringResource(CommonR.string.fork_iptv_tv_failed)
    else -> pluralStringResource(CommonR.plurals.fork_iptv_tv_channelCount, status.playlist.count, status.playlist.count)
}

@Composable
private fun sourceFooter(source: IptvSource, status: IptvRefreshStatus): String {
    val parts = mutableListOf(source.config.displaySubtitle)
    iptvWhen(status.playlist.lastSuccessMs)?.let { parts += stringResource(CommonR.string.fork_iptv_tv_updated, it) }
    rememberIptvErrorText(IptvError.fromMessage(status.playlist.error))?.let { parts += it }
    return parts.joinToString(" · ")
}
