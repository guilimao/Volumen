package dev.volumen.android.ui

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.waterfall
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
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.volumen.android.SharedUrlRequest
import dev.volumen.android.ui.common.LocalAppContentWidth
import dev.volumen.android.ui.download.DownloadScreen
import dev.volumen.android.ui.download.DownloadViewModel
import dev.volumen.android.ui.library.LibraryScreen
import dev.volumen.android.ui.library.MediaTrimEditorRoute
import dev.volumen.android.ui.settings.SettingsScreen
import dev.volumen.model.MediaKind

private const val DOWNLOAD_ROUTE = "download"
private const val EDITOR_ROUTE =
    "editor?taskId={taskId}&outputName={outputName}&outputUri={outputUri}&mediaKind={mediaKind}" +
        "&projectFile={projectFile}&projectName={projectName}"

private fun editorRoute(
    taskId: String = "",
    outputName: String = "",
    outputUri: String = "",
    kind: MediaKind = MediaKind.VIDEO,
    projectFileName: String? = null,
    projectName: String? = null,
): String = "editor?taskId=${Uri.encode(taskId)}" +
    "&outputName=${Uri.encode(outputName)}" +
    "&outputUri=${Uri.encode(outputUri)}" +
    "&mediaKind=${Uri.encode(kind.name)}" +
    "&projectFile=${Uri.encode(projectFileName.orEmpty())}" +
    "&projectName=${Uri.encode(projectName.orEmpty())}"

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
    val isEditor = currentRoute == "editor"

    val navigateTo: (Destination) -> Unit = { destination ->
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
    }
    val phoneTopBar: @Composable () -> Unit = {
        TopAppBar(title = { Text("Volumen") })
    }
    val railTopBar: @Composable () -> Unit = {
        TopAppBar(
            title = { Text("Volumen") },
            // The rail already consumes the left display cutout.
            windowInsets = WindowInsets.statusBars,
        )
    }
    val noBar: @Composable () -> Unit = {}
    val editorWindowInsets = WindowInsets(0, 0, 0, 0)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 840.dp
        if (useRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (!isEditor) {
                    NavigationRail {
                        destinations.forEach { destination ->
                            val selected = currentRoute == destination.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(destination) },
                                icon = {
                                    Icon(
                                        if (selected) destination.selectedIcon else destination.icon,
                                        contentDescription = null,
                                    )
                                },
                                label = { Text(destination.label) },
                            )
                        }
                    }
                }
                Scaffold(
                    modifier = Modifier.weight(1f),
                    topBar = if (isEditor) noBar else railTopBar,
                    contentWindowInsets = if (isEditor) {
                        editorWindowInsets
                    } else {
                        WindowInsets.systemBars
                            .union(WindowInsets.displayCutout.only(WindowInsetsSides.Right))
                            .union(WindowInsets.waterfall)
                    },
                ) { innerPadding ->
                    VolumenNavHost(
                        navController = navController,
                        sharedUrl = sharedUrl,
                        onSharedUrlConsumed = onSharedUrlConsumed,
                        modifier = Modifier
                            .padding(innerPadding)
                            .imePadding(),
                    )
                }
            }
        } else {
            Scaffold(
                topBar = if (isEditor) noBar else phoneTopBar,
                bottomBar = if (isEditor) {
                    noBar
                } else {
                    {
                        NavigationBar {
                            destinations.forEach { destination ->
                                val selected = currentRoute == destination.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTo(destination) },
                                    icon = {
                                        Icon(
                                            if (selected) destination.selectedIcon else destination.icon,
                                            contentDescription = null,
                                        )
                                    },
                                    label = { Text(destination.label) },
                                )
                            }
                        }
                    }
                },
                contentWindowInsets = if (isEditor) {
                    editorWindowInsets
                } else {
                    ScaffoldDefaults.contentWindowInsets
                },
            ) { innerPadding ->
                VolumenNavHost(
                    navController = navController,
                    sharedUrl = sharedUrl,
                    onSharedUrlConsumed = onSharedUrlConsumed,
                    modifier = Modifier
                        .padding(innerPadding)
                        .imePadding(),
                )
            }
        }
    }
}

@Composable
private fun VolumenNavHost(
    navController: NavHostController,
    sharedUrl: SharedUrlRequest?,
    onSharedUrlConsumed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        CompositionLocalProvider(LocalAppContentWidth provides maxWidth) {
            NavHost(
                navController = navController,
                startDestination = DOWNLOAD_ROUTE,
                modifier = Modifier.fillMaxSize(),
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
                    LibraryScreen(
                        initialTaskId = entry.arguments?.getString("taskId"),
                        onOpenEditor = { taskId, outputName, outputUri, kind, projectName ->
                            navController.navigate(
                                editorRoute(
                                    taskId = taskId,
                                    outputName = outputName,
                                    outputUri = outputUri,
                                    kind = kind,
                                    projectName = projectName,
                                ),
                            ) {
                                launchSingleTop = true
                            }
                        },
                        onOpenProject = { fileName ->
                            navController.navigate(
                                editorRoute(projectFileName = fileName),
                            ) {
                                launchSingleTop = true
                            }
                        },
                    )
                }
                composable(
                    route = EDITOR_ROUTE,
                    arguments = listOf(
                        navArgument("taskId") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("outputName") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("outputUri") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("mediaKind") {
                            type = NavType.StringType
                            defaultValue = MediaKind.VIDEO.name
                        },
                        navArgument("projectFile") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("projectName") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                    ),
                ) { entry ->
                    val arguments = entry.arguments
                    val taskId = arguments?.getString("taskId").orEmpty()
                    val outputName = arguments?.getString("outputName").orEmpty()
                    val outputUri = arguments?.getString("outputUri").orEmpty()
                    val kind = arguments?.getString("mediaKind")
                        ?.let { name ->
                            runCatching { MediaKind.valueOf(name) }.getOrNull()
                        }
                        ?: MediaKind.VIDEO
                    val projectFile = arguments?.getString("projectFile")
                        .orEmpty()
                        .takeIf { it.isNotBlank() }
                    val projectName = arguments?.getString("projectName")
                        .orEmpty()
                        .takeIf { it.isNotBlank() }
                    MediaTrimEditorRoute(
                        taskId = taskId,
                        outputName = outputName,
                        outputUri = outputUri,
                        mediaKind = kind,
                        projectFileName = projectFile,
                        projectName = projectName,
                        onDismiss = { navController.popBackStack() },
                    )
                }
                composable("settings") {
                    SettingsScreen()
                }
            }
        }
    }
}
