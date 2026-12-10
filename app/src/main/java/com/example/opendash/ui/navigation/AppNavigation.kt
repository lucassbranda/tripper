package com.example.opendash.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.opendash.ui.OpenDashIcons
import com.example.opendash.ui.screens.*
import com.example.opendash.ui.theme.*
import com.example.opendash.viewmodel.AppViewModel
import com.example.opendash.viewmodel.AuthViewModel
import com.example.opendash.viewmodel.ConnStage
import com.example.opendash.viewmodel.ConnectionState
import com.example.opendash.viewmodel.DashViewModel
import com.example.opendash.viewmodel.RouteViewModel

sealed class Screen(val route: String) {
    object Login    : Screen("login")
    object Home     : Screen("home")
    object Route    : Screen("route")
    object Dash     : Screen("dash")
    object Rides    : Screen("rides")
    object Settings : Screen("settings")
}

private data class NavTab(val screen: Screen, val icon: ImageVector, val label: String)

private val bottomTabs = listOf(
    NavTab(Screen.Home, OpenDashIcons.Home, "Início"),
    NavTab(Screen.Dash, OpenDashIcons.Dash, "Mapa"),
    NavTab(Screen.Settings, OpenDashIcons.Gear, "Ajustes"),
)

private val bottomRoutes = bottomTabs.map { it.screen.route }
private val homeChildRoutes = listOf(Screen.Route.route, Screen.Rides.route)
private val shellRoutes = bottomRoutes + homeChildRoutes

@Composable
fun AppNavigation(
    authViewModel: AuthViewModel = viewModel(),
    appViewModel: AppViewModel = viewModel(),
    dashViewModel: DashViewModel = viewModel(),
    routeViewModel: RouteViewModel = viewModel(),
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val showBottomNav = currentRoute in shellRoutes

    val routeState by routeViewModel.state.collectAsState()

    // Single source of truth for connection status: the real dash stage. Fixes Home
    // claiming "Connected" while the Dash screen says it isn't.
    val dashUi by dashViewModel.ui.collectAsState()
    val conn = when (dashUi.stage) {
        ConnStage.STREAMING -> ConnectionState.Connected
        ConnStage.WIFI, ConnStage.AUTH -> ConnectionState.Searching
        else -> ConnectionState.Offline
    }

    // Prefetch map tiles the moment a destination resolves (internet still reachable here)
    LaunchedEffect(routeState.destination?.lat, routeState.destination?.lng) {
        val d = routeState.destination
        if (d?.lat != null && d.lng != null) dashViewModel.prefetchTiles(d.lat, d.lng)
    }

    // One root Home entry. Do not restore a saved tab back stack: it can restore
    // a nested destination instead of the tab the rider explicitly selected.
    fun navigateHome() {
        routeViewModel.onNavigated()
        if (navController.currentDestination?.route == Screen.Home.route) return
        if (!navController.popBackStack(Screen.Home.route, inclusive = false)) {
            navController.navigate(Screen.Home.route) {
                popUpTo(navController.graph.id) { inclusive = false }
                launchSingleTop = true
            }
        }
    }

    fun navigateTopLevel(screen: Screen) {
        if (screen.route == Screen.Home.route) {
            navigateHome()
            return
        }
        routeViewModel.onNavigated()
        if (navController.currentDestination?.route == screen.route) return
        navigateHome()
        navController.navigate(screen.route) { launchSingleTop = true }
    }

    // Consume the request before navigating. A later click on Home cannot reopen it.
    LaunchedEffect(routeState.pendingNavigate) {
        if (routeState.pendingNavigate) {
            routeViewModel.onNavigated()
            if (navController.currentDestination?.route != Screen.Route.route) {
                navController.navigate(Screen.Route.route) {
                    popUpTo(Screen.Home.route) { inclusive = false }
                    launchSingleTop = true
                }
            }
        }
    }

    BackHandler(enabled = showBottomNav && currentRoute != Screen.Home.route) {
        navigateHome()
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Box(
            Modifier
                .weight(1f)

        ) {
            NavHost(
                navController = navController,
                startDestination = Screen.Home.route,
                // No sliding transition of the MapLibre AndroidView surface.
                enterTransition = { androidx.compose.animation.EnterTransition.None },
                exitTransition = { androidx.compose.animation.ExitTransition.None },
                popEnterTransition = { androidx.compose.animation.EnterTransition.None },
                popExitTransition = { androidx.compose.animation.ExitTransition.None },
            ) {
                composable(Screen.Home.route) {
                    HomeScreen(
                        conn = conn,
                        onNavigate = { dest ->
                            when (dest) {
                                "route" -> {
                                    routeViewModel.onNavigated()
                                    navController.navigate(Screen.Route.route) { launchSingleTop = true }
                                }
                                "dash" -> navigateTopLevel(Screen.Dash)
                                "rides" -> navController.navigate(Screen.Rides.route) { launchSingleTop = true }
                                "settings" -> navigateTopLevel(Screen.Settings)
                            }
                        },
                        routeViewModel = routeViewModel,
                    )
                }

                composable(Screen.Route.route) {
                    RouteScreen(
                        routeViewModel = routeViewModel,
                        onBack = { navigateHome() },
                        onSentToDash = { destName, selectedRoute ->
                            dashViewModel.setDestination(
                                name = destName,
                                lat  = routeState.destination?.lat,
                                lng  = routeState.destination?.lng,
                                selectedRoute = selectedRoute,
                            )
                            // Start navigation: open the dash view and begin the
                            // WiFi → auth → stream flow (no-op if already streaming).
                            // DashScreen gates connection on Android runtime permissions.
                            navigateTopLevel(Screen.Dash)
                        },
                    )
                }

                composable(Screen.Dash.route) {
                    DashScreen(vm = dashViewModel)
                }

                composable(Screen.Rides.route) {
                    RidesScreen()
                }

                composable(Screen.Settings.route) {
                    SettingsScreen(
                        conn = conn,
                        onConnChange = { appViewModel.setConn(it) },
                        authViewModel = authViewModel,
                        dashViewModel = dashViewModel,
                        onSignedOut = { navigateHome() },
                        onBack = { navigateHome() },
                    )
                }
            }
        }

        if (showBottomNav) {
            OpenDashBottomNav(
                currentRoute = activeBottomRoute(currentRoute),
                onNavSelect = { screen -> navigateTopLevel(screen) },
            )
        }
    }
}

private fun activeBottomRoute(route: String?): String? =
    if (route in homeChildRoutes) Screen.Home.route else route

private fun transitionDirection(fromRoute: String?, toRoute: String?): Int =
    if (navOrderIndex(toRoute) >= navOrderIndex(fromRoute)) 1 else -1

private fun navOrderIndex(route: String?): Int = when (route) {
    Screen.Home.route -> 0
    Screen.Route.route -> 1
    Screen.Dash.route -> 2
    Screen.Rides.route -> 3
    Screen.Settings.route -> 40
    else -> 0
}

@Composable
private fun OpenDashBottomNav(
    currentRoute: String?,
    onNavSelect: (Screen) -> Unit,
) {
    NavigationBar(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(28.dp))
            .navigationBarsPadding(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
    ) {
        bottomTabs.forEach { tab ->
            val active = currentRoute == tab.screen.route
            NavigationBarItem(
                selected = active,
                onClick = { onNavSelect(tab.screen) },
                icon = {
                    Icon(
                        tab.icon,
                        contentDescription = tab.label,
                        modifier = Modifier.size(23.dp),
                    )
                },
                label = {
                    Text(
                        tab.label,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = GeistFamily,
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}
