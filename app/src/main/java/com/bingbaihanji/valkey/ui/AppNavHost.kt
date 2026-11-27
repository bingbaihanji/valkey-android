package com.bingbaihanji.valkey.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.ui.about.AboutScreen
import com.bingbaihanji.valkey.ui.config.ConfigScreen
import com.bingbaihanji.valkey.ui.data.DataScreen
import com.bingbaihanji.valkey.ui.detail.KeyDetailScreen
import com.bingbaihanji.valkey.ui.logs.LogScreen
import com.bingbaihanji.valkey.ui.server.ServerScreen
import com.bingbaihanji.valkey.util.KeyRouteCodec

object Routes {
    const val SERVER = "server"
    const val DATA = "data"
    const val LOGS = "logs"
    const val CONFIG = "config"
    const val ABOUT = "about"
    const val KEY_DETAIL = "key/{db}/{key}"
}

fun keyDetailRoute(db: Int, key: String): String =
    "key/$db/${KeyRouteCodec.encode(key)}"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ValkeyApp(container: AppContainer) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showTabs = currentRoute == Routes.SERVER ||
        currentRoute == Routes.DATA ||
        currentRoute == Routes.LOGS

    val factory = remember(container) { AppViewModelFactory(container) }
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = Routes.SERVER,
            modifier = Modifier.weight(1f),
        ) {
            composable(Routes.SERVER) {
                ServerScreen(
                    container = container,
                    factory = factory,
                    onOpenConfig = { navController.navigate(Routes.CONFIG) },
                    onOpenLogs = { navController.navigate(Routes.LOGS) },
                )
            }
            composable(Routes.DATA) {
                DataScreen(
                    container = container,
                    factory = factory,
                    onOpenServer = { navController.navigateToTab(Routes.SERVER) },
                    onOpenKey = { db, key ->
                        navController.navigate(keyDetailRoute(db, key))
                    },
                )
            }
            composable(
                route = Routes.KEY_DETAIL,
                arguments = listOf(
                    navArgument("db") { type = NavType.IntType },
                    navArgument("key") { type = NavType.StringType },
                ),
            ) { entry ->
                val db = entry.arguments?.getInt("db") ?: 0
                val encoded = entry.arguments?.getString("key") ?: ""
                KeyDetailScreen(
                    container = container,
                    db = db,
                    key = KeyRouteCodec.decode(encoded),
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.CONFIG) {
                ConfigScreen(
                    factory = factory,
                    onBack = { navController.popBackStack() },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                )
            }
            composable(Routes.ABOUT) {
                AboutScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.LOGS) {
                LogScreen(container = container)
            }
        }

        if (showTabs) {
            NavigationBar {
                NavigationBarItem(
                    selected = currentRoute == Routes.SERVER,
                    onClick = { navController.navigateToTab(Routes.SERVER) },
                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                    label = { Text("服务") },
                )
                NavigationBarItem(
                    selected = currentRoute == Routes.DATA,
                    onClick = { navController.navigateToTab(Routes.DATA) },
                    icon = { Icon(Icons.Default.List, contentDescription = null) },
                    label = { Text("数据") },
                )
                NavigationBarItem(
                    selected = currentRoute == Routes.LOGS,
                    onClick = { navController.navigateToTab(Routes.LOGS) },
                    icon = { Icon(Icons.Default.Info, contentDescription = null) },
                    label = { Text("日志") },
                )
            }
        }
    }
}

private fun NavHostController.navigateToTab(route: String) {
    navigate(route) {
        popUpTo(Routes.SERVER) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
