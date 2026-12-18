package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.tv.ui.components.TvTextInputDialog
import org.siloserver.silo.tv.ui.focus.rememberTvContentInitialFocus
import org.siloserver.silo.tv.ui.screens.settings.PickerOption
import org.siloserver.silo.tv.ui.screens.settings.SettingsBackground
import org.siloserver.silo.tv.ui.screens.settings.SettingsGroupRowSpacing
import org.siloserver.silo.tv.ui.screens.settings.SettingsPaneHeader
import org.siloserver.silo.tv.ui.screens.settings.SettingsValueRow
import org.siloserver.silo.tv.ui.screens.settings.TvSettingsPickerSheet
import org.siloserver.silo.tv.ui.theme.Spacing

/**
 * A full-screen IPTV settings page in the look of Settings › Accounts: the
 * pane header, then settings rows in a lazy column. Back closes it; focus
 * starts on [firstFocus] (attach it to the first row).
 */
@Composable
internal fun TvIptvPage(
    title: String,
    blurb: String,
    onClose: () -> Unit,
    firstFocus: FocusRequester,
    firstFocusKey: Any?,
    listState: LazyListState = rememberLazyListState(),
    icon: ImageVector = Icons.Outlined.LiveTv,
    content: LazyListScope.() -> Unit,
) {
    BackHandler(onBack = onClose)
    val initial = rememberTvContentInitialFocus(target = firstFocus, contentKey = firstFocusKey)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(initial)
            .background(SettingsBackground)
            .padding(start = 64.dp, top = Spacing.safeArea, end = 44.dp),
    ) {
        SettingsPaneHeader(icon = icon, title = title, blurb = blurb)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(SettingsGroupRowSpacing + 6.dp),
            contentPadding = PaddingValues(bottom = Spacing.xxxl),
            content = content,
        )
    }
}

/**
 * A text setting: the row shows the value (dots when [masked] and not
 * [reveal]); OK opens the platform keyboard in a dialog.
 */
@Composable
internal fun TvIptvTextRow(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    masked: Boolean = false,
    reveal: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    allowBlank: Boolean = true,
    focusRequester: FocusRequester? = null,
    placeholder: String? = null,
) {
    var editing by remember { mutableStateOf(false) }
    val shown = when {
        value.isEmpty() -> placeholder ?: stringResource(CommonR.string.fork_iptv_tv_notSet)
        masked && !reveal -> "•".repeat(value.length.coerceAtMost(12))
        else -> value
    }
    SettingsValueRow(label = label, value = shown, onClick = { editing = true }, focusRequester = focusRequester, modifier = modifier)
    if (editing) {
        TvTextInputDialog(
            title = label,
            label = label,
            confirmLabel = stringResource(CommonR.string.fork_iptv_tv_ok),
            initialValue = value,
            allowBlank = allowBlank,
            keyboardType = if (masked && !reveal) KeyboardType.Password else keyboardType,
            onConfirm = {
                editing = false
                onChange(it)
            },
            onDismiss = { editing = false },
        )
    }
}

/** A choice setting: the row shows the chosen option's label; OK opens Settings' picker sheet. */
@Composable
internal fun <T> TvIptvPickerRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.first == selected }?.second ?: selected.toString()
    SettingsValueRow(label = label, value = current, onClick = { open = true }, focusRequester = focusRequester, modifier = modifier)
    if (open) {
        TvSettingsPickerSheet(
            title = label,
            options = options.mapIndexed { i, (_, text) -> PickerOption(id = i.toString(), label = text) },
            selectedId = options.indexOfFirst { it.first == selected }.coerceAtLeast(0).toString(),
            onSelect = { id ->
                open = false
                id.toIntOrNull()?.let { options.getOrNull(it) }?.let { onSelect(it.first) }
            },
            onDismiss = { open = false },
        )
    }
}

/** Hours as "6 h"; minutes shift as "+1:30" / "−0:30" / "0". */
internal fun hoursLabel(h: Int) = "$h h"

internal fun shiftLabel(minutes: Int): String {
    if (minutes == 0) return "0"
    val sign = if (minutes > 0) "+" else "−"
    val m = kotlin.math.abs(minutes)
    return "%s%d:%02d".format(sign, m / 60, m % 60)
}
