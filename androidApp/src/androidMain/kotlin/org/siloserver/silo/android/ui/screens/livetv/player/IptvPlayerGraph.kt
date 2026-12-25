package org.siloserver.silo.android.ui.screens.livetv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.navigation.SoloPlayer
import org.siloserver.silo.android.ui.navigation.closed
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.player.IptvVodTarget

/**
 * Registers the IPTV players on the phone app's outer NavHost: live
 * ([IptvRoutes.LIVE_PLAYER]), movies/episodes ([IptvRoutes.VOD_PLAYER]),
 * recordings ([IptvRoutes.RECORDING_PLAYER]) and the multiview
 * ([IptvRoutes.MULTIVIEW]). Navigate with the `IptvRoutes` builders.
 */
fun NavGraphBuilder.phoneIptvPlayerGraph(navController: NavHostController) {
    composable(
        route = IptvRoutes.LIVE_PLAYER,
        arguments = listOf(
            navArgument(IptvRoutes.ARG_SOURCE_ID) { type = NavType.StringType },
            navArgument(IptvRoutes.ARG_CHANNEL_ID) { type = NavType.StringType },
            navArgument(IptvRoutes.ARG_START_AT) {
                type = NavType.LongType
                defaultValue = IptvRoutes.NONE
            },
        ),
    ) { entry ->
        if (!soloVideoClosed()) return@composable
        val args = entry.arguments
        IptvLivePlayerScreen(
            sourceId = args?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(),
            channelId = args?.getString(IptvRoutes.ARG_CHANNEL_ID).orEmpty(),
            startAtEpochMs = args?.getLong(IptvRoutes.ARG_START_AT)?.takeIf { it != IptvRoutes.NONE },
            onExit = { navController.popBackStack() },
            onOpenMultiview = { route ->
                navController.navigate(route) {
                    popUpTo(IptvRoutes.LIVE_PLAYER) { inclusive = true }
                }
            },
        )
    }
    composable(
        route = IptvRoutes.VOD_PLAYER,
        arguments = listOf(
            navArgument(IptvRoutes.ARG_SOURCE_ID) { type = NavType.StringType },
            navArgument(IptvRoutes.ARG_ITEM_ID) { type = NavType.StringType },
            navArgument(IptvRoutes.ARG_RESUME_MS) {
                type = NavType.LongType
                defaultValue = IptvRoutes.NONE
            },
        ),
    ) { entry ->
        if (!soloVideoClosed()) return@composable
        val args = entry.arguments
        IptvVodPlayerScreen(
            target = IptvVodTarget.Item(
                sourceId = args?.getString(IptvRoutes.ARG_SOURCE_ID).orEmpty(),
                itemId = args?.getString(IptvRoutes.ARG_ITEM_ID).orEmpty(),
                resumeMs = args?.getLong(IptvRoutes.ARG_RESUME_MS)?.takeIf { it != IptvRoutes.NONE },
            ),
            onExit = { navController.popBackStack() },
        )
    }
    composable(
        route = IptvRoutes.RECORDING_PLAYER,
        arguments = listOf(navArgument(IptvRoutes.ARG_RECORDING_ID) { type = NavType.StringType }),
    ) { entry ->
        if (!soloVideoClosed()) return@composable
        IptvVodPlayerScreen(
            target = IptvVodTarget.Recording(entry.arguments?.getString(IptvRoutes.ARG_RECORDING_ID).orEmpty()),
            onExit = { navController.popBackStack() },
        )
    }
    composable(
        route = IptvRoutes.MULTIVIEW,
        arguments = listOf(
            navArgument(IptvRoutes.ARG_SOURCE_ID) {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
            navArgument(IptvRoutes.ARG_CHANNEL_ID) {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
        ),
    ) { entry ->
        if (!soloVideoClosed()) return@composable
        MultiviewScreen(
            sourceId = entry.arguments?.getString(IptvRoutes.ARG_SOURCE_ID),
            channelId = entry.arguments?.getString(IptvRoutes.ARG_CHANNEL_ID),
            onExit = { navController.popBackStack() },
        )
    }
}

/**
 * Ends a Silo video still playing in its small window, as Watch Party's player
 * does, so it never plays along with Live TV. Black until it is gone.
 */
@Composable
private fun soloVideoClosed(): Boolean {
    val closed = koinInject<SoloPlayer>().closed()
    if (!closed) Box(Modifier.fillMaxSize().background(Color.Black))
    return closed
}
