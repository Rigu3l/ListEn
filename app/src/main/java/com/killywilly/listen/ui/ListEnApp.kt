package com.killywilly.listen.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.killywilly.listen.ui.components.AudioPermissionGate
import com.killywilly.listen.ui.components.NotificationPermissionGate
import com.killywilly.listen.ui.downloader.DownloaderRoute
import com.killywilly.listen.ui.downloader.DownloaderViewModel
import com.killywilly.listen.ui.player.FullPlayerRoute
import com.killywilly.listen.ui.player.MiniPlayer
import com.killywilly.listen.ui.player.PlayerRoute
import com.killywilly.listen.ui.player.PlayerViewModel

object Routes {
    const val PLAYER = "player"
    const val DOWNLOAD = "download"
    const val FULL_PLAYER = "player/full"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab(Routes.PLAYER, "Player", Icons.Rounded.LibraryMusic),
    Tab(Routes.DOWNLOAD, "Download", Icons.Rounded.Download)
)

/**
 * App shell.
 *
 * The PlayerViewModel is hoisted to this level on purpose: the mini player and
 * the full player are two views of one MediaController, so they must share one
 * ViewModel scope or the mini bar would show stale state.
 */
@Composable
fun ListEnApp(startDestination: String = Routes.PLAYER) {
    val playerViewModel: PlayerViewModel = viewModel()
    val navController = rememberNavController()
    val playerState by playerViewModel.uiState.collectAsStateWithLifecycle()

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val chromeVisible = currentRoute != Routes.FULL_PLAYER

    // A re-delivered intent (notification tap) carries a new start destination.
    // currentRoute is null until the NavHost composes, so the guard prevents a
    // duplicate push on the very first frame.
    LaunchedEffect(startDestination) {
        if (currentRoute != null && currentRoute != startDestination) {
            navController.navigate(startDestination) {
                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (chromeVisible) {
                Column {
                    if (playerState.currentSong != null) {
                        MiniPlayer(
                            state = playerState,
                            onPlayPause = playerViewModel::togglePlayPause,
                            onNext = playerViewModel::next,
                            onExpand = { navController.navigate(Routes.FULL_PLAYER) }
                        )
                    }
                    BottomBar(currentRoute = currentRoute, navController = navController)
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            composable(Routes.PLAYER) {
                AudioPermissionGate {
                    PlayerRoute(viewModel = playerViewModel)
                }
            }
            composable(Routes.DOWNLOAD) {
                NotificationPermissionGate {
                    val downloaderViewModel: DownloaderViewModel = viewModel()
                    DownloaderRoute(viewModel = downloaderViewModel)
                }
            }
            composable(Routes.FULL_PLAYER) {
                FullPlayerRoute(
                    viewModel = playerViewModel,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}

@Composable
private fun BottomBar(currentRoute: String?, navController: NavHostController) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        TABS.forEach { tab ->
            NavigationBarItem(
                selected = currentRoute == tab.route,
                onClick = {
                    if (currentRoute == tab.route) return@NavigationBarItem
                    navController.navigate(tab.route) {
                        popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                icon = { Icon(tab.icon, contentDescription = tab.label) },
                label = { Text(tab.label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimary,
                    indicatorColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
        }
    }
}
