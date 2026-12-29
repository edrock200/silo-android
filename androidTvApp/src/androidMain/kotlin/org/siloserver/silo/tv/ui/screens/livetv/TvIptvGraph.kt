package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvReminder
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.remind.IptvReminderEvents
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.components.TvDialogActionStyle

/**
 * Registers the IPTV pages on TV's outer NavHost: add source, source
 * settings, group and channel editors, movie and series pages. The players
 * are registered by `tvIptvPlayerGraph`.
 */
fun NavGraphBuilder.tvIptvGraph(navController: NavHostController) {
    val back: () -> Unit = { navController.popBackStack() }
    val sourceArg = listOf(navArgument(IptvRoutes.ARG_SOURCE_ID) { type = NavType.StringType })
    val itemArgs = sourceArg + navArgument(IptvRoutes.ARG_ITEM_ID) { type = NavType.StringType }
    composable(IptvRoutes.ADD_SOURCE) { TvIptvAddSourceScreen(onClose = back) }
    composable(IptvRoutes.SOURCE_SETTINGS, arguments = sourceArg) { entry ->
        TvIptvSourceSettingsScreen(sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(), onClose = back)
    }
    composable(IptvRoutes.GROUP_EDITOR, arguments = sourceArg) { entry ->
        TvIptvGroupEditorScreen(sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(), onClose = back)
    }
    composable(IptvRoutes.CHANNEL_EDITOR, arguments = sourceArg) { entry ->
        TvIptvChannelEditorScreen(sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(), onClose = back)
    }
    composable(IptvRoutes.MOVIE_DETAIL, arguments = itemArgs) { entry ->
        TvIptvMovieDetailScreen(
            sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(),
            itemId = entry.arguments?.getString(IptvRoutes.ARG_ITEM_ID).orEmpty(),
            onClose = back,
        )
    }
    composable(IptvRoutes.SERIES_DETAIL, arguments = itemArgs) { entry ->
        TvIptvSeriesDetailScreen(
            sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(),
            itemId = entry.arguments?.getString(IptvRoutes.ARG_ITEM_ID).orEmpty(),
            onClose = back,
        )
    }
}

/** Opens an IPTV [route]. A live player already open is replaced: it plays the channel it was started with. */
private fun NavHostController.openIptv(route: String) = navigate(route) {
    launchSingleTop = true
    if (currentDestination?.route == IptvRoutes.LIVE_PLAYER) popUpTo(IptvRoutes.LIVE_PLAYER) { inclusive = true }
}

/**
 * App-root IPTV hooks (one call in `TvAppNavigation`): navigates the routes
 * the shell's IPTV screens ask for ([TvIptvNav]) and shows due reminders
 * ([IptvReminderEvents.due]) as a dialog with Watch now / Dismiss.
 */
@Composable
fun TvIptvAppHost(navController: NavHostController) {
    val repository: IptvRepository = koinInject()
    LaunchedEffect(navController) {
        TvIptvNav.requests.collect { route ->
            runCatching { navController.openIptv(route) }
        }
    }
    var due by remember { mutableStateOf<IptvReminder?>(null) }
    LaunchedEffect(Unit) {
        IptvReminderEvents.due.collect { reminder ->
            if (repository.sources.value.any { it.id == reminder.sourceId }) due = reminder
        }
    }
    due?.let { r ->
        val close = { due = null }
        TvDialog(
            title = r.title,
            message = r.channelName?.let { stringResource(CommonR.string.fork_iptv_remind_startingOn, it) }
                ?: stringResource(CommonR.string.fork_iptv_remind_starting),
            onDismissRequest = close,
            initialFocusIndex = 0,
            actions = listOf(
                TvDialogAction(stringResource(CommonR.string.fork_iptv_remind_watchNow), {
                    close()
                    runCatching { navController.openIptv(IptvRoutes.livePlayer(r.sourceId, r.channelId)) }
                }, TvDialogActionStyle.Primary),
                TvDialogAction(stringResource(CommonR.string.fork_iptv_remind_dismiss), close),
            ),
        )
    }
}
