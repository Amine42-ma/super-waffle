package com.amine.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.service.AppState
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.amine.app.di.AppContainer
import com.amine.app.ui.common.simpleFactory
import com.amine.app.ui.home.HomeScreen
import com.amine.app.ui.home.HomeViewModel
import com.amine.app.ui.monitor.MonitorScreen
import com.amine.app.ui.monitor.MonitorViewModel
import com.amine.app.ui.preview.PreviewScreen
import com.amine.app.ui.projects.ProjectsScreen
import com.amine.app.ui.settings.SettingsScreen
import com.amine.app.ui.settings.SettingsViewModel

private const val ROUTE_HOME = "home"
private const val ROUTE_SETTINGS = "settings"
private const val ROUTE_MONITOR = "monitor"
private const val ARG_PROJECT_ID = "projectId"

@Composable
fun AmineNavHost(container: AppContainer) {
    val nav = rememberNavController()

    NavHost(navController = nav, startDestination = ROUTE_HOME) {

        composable(ROUTE_HOME) {
            val vm: HomeViewModel = viewModel(factory = simpleFactory { HomeViewModel(container) })
            HomeScreen(
                viewModel = vm,
                onOpenSettings = { nav.navigate(ROUTE_SETTINGS) },
                onOpenProjects = { nav.navigate("projects") },
                onOpenProject = { id -> nav.navigate("$ROUTE_MONITOR/$id") }
            )
        }

        composable("projects") {
            ProjectsScreen(
                container = container,
                onBack = { nav.popBackStack() },
                onOpenProject = { id -> nav.navigate("$ROUTE_MONITOR/$id") }
            )
        }

        composable(ROUTE_SETTINGS) {
            val vm: SettingsViewModel = viewModel(
                factory = simpleFactory { SettingsViewModel(container.settingsRepository) }
            )
            SettingsScreen(viewModel = vm, onBack = { nav.popBackStack() })
        }

        composable(
            route = "$ROUTE_MONITOR/{$ARG_PROJECT_ID}",
            arguments = listOf(navArgument(ARG_PROJECT_ID) { type = NavType.StringType })
        ) { entry ->
            val id = entry.arguments?.getString(ARG_PROJECT_ID).orEmpty()
            val vm: MonitorViewModel = viewModel(
                key = "monitor_$id",
                factory = simpleFactory { MonitorViewModel(container, id) }
            )
            MonitorScreen(
                viewModel = vm,
                onBack = { nav.popBackStack() },
                onOpenSettings = { nav.navigate(ROUTE_SETTINGS) },
                onPreview = { nav.navigate("preview/$id") }
            )
        }

        composable("preview/{$ARG_PROJECT_ID}") { entry ->
            val id = entry.arguments?.getString(ARG_PROJECT_ID).orEmpty()
            val vm: MonitorViewModel = viewModel(factory = simpleFactory { MonitorViewModel(container, id) })
            PreviewScreen(viewModel = vm, onBack = { nav.popBackStack() })
        }
    }

    // فتح التطبيق من الإشعار على نقطة التوقف أو المعاينة.
    val route by AppState.route.collectAsStateWithLifecycle()
    LaunchedEffect(route) {
        val target = route ?: return@LaunchedEffect
        val id = target.substringAfter('/')
        nav.navigate("$ROUTE_MONITOR/$id") { popUpTo(ROUTE_HOME) }
        if (target.startsWith("preview/")) nav.navigate(target)
        AppState.route.value = null
    }
}
