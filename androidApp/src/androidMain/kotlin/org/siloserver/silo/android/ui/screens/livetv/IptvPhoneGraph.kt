package org.siloserver.silo.android.ui.screens.livetv

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import org.siloserver.silo.android.ui.navigation.Tab
import org.siloserver.silo.android.ui.screens.MainScreen
import org.siloserver.silo.common.iptv.IptvRoutes

/**
 * Registers the phone's IPTV screens on AppNavigation's NavHost: the Live TV
 * tab ([IptvRoutes.LIVE_TV] = [Tab.Iptv]'s route), Settings → Live TV and
 * its sub-pages, and the movie/series detail pages. The players are
 * registered separately by `phoneIptvPlayerGraph`.
 */
fun NavGraphBuilder.phoneIptvGraph(
    navController: NavHostController,
    livePlayback: kotlinx.coroutines.flow.MutableStateFlow<org.siloserver.silo.common.livetv.LiveViewer?>,
) {
    val back: () -> Unit = { navController.popBackStack() }
    val go: (String) -> Unit = { navController.navigate(it) }
    val sourceArg = listOf(navArgument(IptvRoutes.ARG_SOURCE_ID) { type = NavType.StringType })
    val itemArgs = sourceArg + navArgument(IptvRoutes.ARG_ITEM_ID) { type = NavType.StringType }

    composable(IptvRoutes.LIVE_TV) {
        MainScreen(navController, Tab.Iptv, livePlayback)
    }
    composable(IptvRoutes.SETTINGS) {
        IptvSettingsScreen(onBack = back, onNavigate = go)
    }
    composable(IptvRoutes.ADD_SOURCE) {
        IptvAddSourceScreen(onBack = back)
    }
    composable(IptvRoutes.SOURCE_SETTINGS, arguments = sourceArg) { entry ->
        IptvSourceSettingsScreen(
            sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(),
            onBack = back,
            onNavigate = go,
        )
    }
    composable(IptvRoutes.GROUP_EDITOR, arguments = sourceArg) { entry ->
        IptvGroupEditorScreen(sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(), onBack = back)
    }
    composable(IptvRoutes.CHANNEL_EDITOR, arguments = sourceArg) { entry ->
        IptvChannelEditorScreen(sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(), onBack = back)
    }
    composable(IptvRoutes.MOVIE_DETAIL, arguments = itemArgs) { entry ->
        IptvMovieDetailScreen(
            sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(),
            itemId = entry.arguments?.getString(IptvRoutes.ARG_ITEM_ID).orEmpty(),
            onBack = back,
            onNavigate = go,
        )
    }
    composable(IptvRoutes.SERIES_DETAIL, arguments = itemArgs) { entry ->
        IptvSeriesDetailScreen(
            sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(),
            itemId = entry.arguments?.getString(IptvRoutes.ARG_ITEM_ID).orEmpty(),
            onBack = back,
            onNavigate = go,
        )
    }
}
