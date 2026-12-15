package com.haris.clipai.ui

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.Icon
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
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.haris.clipai.ui.screens.AutoClipScreen
import com.haris.clipai.ui.screens.ClipEditorScreen
import com.haris.clipai.ui.screens.HistoryScreen
import com.haris.clipai.ui.screens.HomeScreen
import com.haris.clipai.ui.screens.ImportScreen
import com.haris.clipai.ui.screens.MergeScreen
import com.haris.clipai.ui.screens.OnboardingScreen
import com.haris.clipai.ui.screens.ProjectScreen
import com.haris.clipai.ui.screens.PublishScreen
import com.haris.clipai.ui.screens.SettingsScreen
import com.haris.clipai.ui.screens.SplashScreen
import com.haris.clipai.ui.screens.ShortsStudioScreen
import com.haris.clipai.ui.screens.StudioScreen
import com.haris.clipai.ui.screens.SubtitleScreen
import com.haris.clipai.ui.screens.TrendingScreen
import com.haris.clipai.ui.theme.Charcoal
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.NeonDim
import com.haris.clipai.ui.theme.TextSecondary

object Routes {
    const val SPLASH = "splash"
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val IMPORT = "import"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
    const val PROJECT = "project/{id}"
    const val CLIP = "clip/{id}"
    const val AUTO = "auto/{id}"
    const val MERGE = "merge"
    const val TRENDING = "trending"
    const val PUBLISH = "publish"
    const val STUDIO = "studio"
    const val SUBTITLES = "subtitles/{id}/{start}/{end}/{ratio}"
    fun project(id: String) = "project/$id"
    fun clip(id: String) = "clip/$id"
    fun auto(id: String) = "auto/$id"
    fun subtitles(id: String, start: Long, end: Long, ratio: String) = "subtitles/$id/$start/$end/$ratio"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.HOME, "Home", Icons.Filled.Home),
    Tab(Routes.IMPORT, "Import", Icons.Filled.AddCircle),
    Tab(Routes.TRENDING, "Trending", Icons.Filled.TrendingUp),
    Tab(Routes.HISTORY, "History", Icons.Filled.History),
    Tab(Routes.SETTINGS, "Settings", Icons.Filled.Settings)
)

private fun NavHostController.navigateTab(route: String) {
    navigate(route) {
        popUpTo(Routes.HOME) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
fun AppNav(vm: AppViewModel) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val showBar = route in tabs.map { it.route }

    // A video shared into the app: jump to the Import tab once the main UI is showing.
    LaunchedEffect(vm.openImportScreen, route) {
        if (vm.openImportScreen && route != null &&
            route != Routes.SPLASH && route != Routes.ONBOARDING
        ) {
            nav.navigateTab(Routes.IMPORT)
            vm.openImportScreen = false
        }
    }

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        bottomBar = {
            if (showBar) {
                NavigationBar(containerColor = Charcoal) {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = route == tab.route,
                            onClick = { nav.navigateTab(tab.route) },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Neon,
                                selectedTextColor = Neon,
                                indicatorColor = NeonDim,
                                unselectedIconColor = TextSecondary,
                                unselectedTextColor = TextSecondary
                            )
                        )
                    }
                }
            }
        }
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = Routes.SPLASH,
            modifier = Modifier.padding(padding),
            enterTransition = { fadeIn(tween(220)) },
            exitTransition = { fadeOut(tween(220)) },
            popEnterTransition = { fadeIn(tween(220)) },
            popExitTransition = { fadeOut(tween(220)) }
        ) {
            composable(Routes.SPLASH) {
                SplashScreen(onDone = {
                    val next = if (vm.settings.value.onboardingDone) Routes.HOME else Routes.ONBOARDING
                    nav.navigate(next) { popUpTo(Routes.SPLASH) { inclusive = true } }
                })
            }
            composable(Routes.ONBOARDING) {
                OnboardingScreen(onFinish = {
                    vm.completeOnboarding()
                    nav.navigate(Routes.HOME) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                })
            }
            composable(Routes.HOME) {
                HomeScreen(
                    vm = vm,
                    onImport = { nav.navigateTab(Routes.IMPORT) },
                    onHistory = { nav.navigateTab(Routes.HISTORY) },
                    onOpenProject = { nav.navigate(Routes.project(it)) },
                    onStudio = { nav.navigate(Routes.STUDIO) }
                )
            }
            composable(Routes.IMPORT) {
                ImportScreen(
                    vm = vm,
                    onOpenProject = { nav.navigate(Routes.project(it)) },
                    onMerge = { nav.navigate(Routes.MERGE) },
                    onAuto = { nav.navigate(Routes.auto(it)) }
                )
            }
            composable(Routes.HISTORY) {
                HistoryScreen(
                    vm = vm,
                    onImport = { nav.navigateTab(Routes.IMPORT) },
                    onOpenProject = { nav.navigate(Routes.project(it)) }
                )
            }
            composable(Routes.SETTINGS) { SettingsScreen(vm = vm) }
            composable(
                Routes.PROJECT,
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                ProjectScreen(
                    vm = vm,
                    id = backStack.arguments?.getString("id").orEmpty(),
                    onBack = { nav.popBackStack() },
                    onEdit = { nav.navigate(Routes.clip(it)) },
                    onAuto = { nav.navigate(Routes.auto(it)) },
                    onPublish = {
                        vm.uploadDraft = null
                        nav.navigate(Routes.PUBLISH)
                    }
                )
            }
            composable(Routes.TRENDING) {
                TrendingScreen(vm = vm, onSettings = { nav.navigateTab(Routes.SETTINGS) })
            }
            composable(Routes.STUDIO) {
                ShortsStudioScreen(
                    vm = vm,
                    onBack = { nav.popBackStack() },
                    onUpload = { nav.navigate(Routes.PUBLISH) },
                    onSettings = { nav.navigateTab(Routes.SETTINGS) }
                )
            }
            composable(Routes.PUBLISH) {
                PublishScreen(
                    vm = vm,
                    onBack = { nav.popBackStack() },
                    onSettings = { nav.navigateTab(Routes.SETTINGS) }
                )
            }
            composable(Routes.MERGE) { MergeScreen(vm = vm, onBack = { nav.popBackStack() }) }
            composable(
                Routes.AUTO,
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                AutoClipScreen(
                    vm = vm,
                    id = backStack.arguments?.getString("id").orEmpty(),
                    onBack = { nav.popBackStack() },
                    onPublish = { nav.navigate(Routes.PUBLISH) }
                )
            }
            composable(
                Routes.CLIP,
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                val pid = backStack.arguments?.getString("id").orEmpty()
                ClipEditorScreen(
                    vm = vm,
                    id = pid,
                    onBack = { nav.popBackStack() },
                    onSubtitles = { s, e, r -> nav.navigate(Routes.subtitles(pid, s, e, r)) }
                )
            }
            composable(
                Routes.SUBTITLES,
                arguments = listOf(
                    navArgument("id") { type = NavType.StringType },
                    navArgument("start") { type = NavType.LongType },
                    navArgument("end") { type = NavType.LongType },
                    navArgument("ratio") { type = NavType.StringType }
                )
            ) { b ->
                SubtitleScreen(
                    vm = vm,
                    id = b.arguments?.getString("id").orEmpty(),
                    startMs = b.arguments?.getLong("start") ?: 0L,
                    endMs = b.arguments?.getLong("end") ?: 0L,
                    ratioName = b.arguments?.getString("ratio").orEmpty(),
                    onBack = { nav.popBackStack() }
                )
            }
        }
    }
}
