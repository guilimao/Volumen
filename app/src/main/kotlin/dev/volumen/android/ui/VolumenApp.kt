package dev.volumen.android.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.volumen.android.SharedUrlRequest
import dev.volumen.android.ui.download.DownloadScreen
import dev.volumen.android.ui.download.DownloadViewModel
import dev.volumen.android.ui.library.LibraryScreen
import dev.volumen.android.ui.settings.SettingsScreen

private const val DOWNLOAD_ROUTE = "download"

private data class Destination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val icon: ImageVector,
)

private val destinations = listOf(
    Destination(DOWNLOAD_ROUTE, "下载", Icons.Filled.Download, Icons.Outlined.Download),
    Destination("library", "媒体库", Icons.Filled.VideoLibrary, Icons.Outlined.VideoLibrary),
    Destination("settings", "设置", Icons.Filled.Settings, Icons.Outlined.Settings),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VolumenApp(
    sharedUrl: SharedUrlRequest? = null,
    onSharedUrlConsumed: () -> Unit = {},
) {
    val navController: NavHostController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route?.substringBefore('?') ?: "download"

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Volumen") })
        },
        bottomBar = {
            NavigationBar {
                destinations.forEach { destination ->
                    val selected = currentRoute == destination.route
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            if (destination.route == DOWNLOAD_ROUTE) {
                                // Pop back to the original entry so its ViewModel state is retained.
                                // Restoring the start destination can instead restore the tab we left.
                                navController.popBackStack(
                                    DOWNLOAD_ROUTE,
                                    inclusive = false,
                                    saveState = true,
                                )
                            } else {
                                navController.navigate(destination.route) {
                                    popUpTo(navController.graph.startDestinationId) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        },
                        icon = {
                            Icon(if (selected) destination.selectedIcon else destination.icon, contentDescription = null)
                        },
                        label = { Text(destination.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = DOWNLOAD_ROUTE,
            modifier = Modifier
                .padding(innerPadding)
                .imePadding(),
        ) {
            composable("download") {
                val viewModel: DownloadViewModel = hiltViewModel()
                DownloadScreen(
                    viewModel = viewModel,
                    sharedUrl = sharedUrl,
                    onSharedUrlConsumed = onSharedUrlConsumed,
                    onOpenTask = { taskId ->
                        navController.navigate("library?taskId=$taskId") {
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(
                route = "library?taskId={taskId}",
                arguments = listOf(navArgument("taskId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }),
            ) { entry ->
                LibraryScreen(initialTaskId = entry.arguments?.getString("taskId"))
            }
            composable("settings") {
                SettingsScreen()
            }
        }
    }
}
