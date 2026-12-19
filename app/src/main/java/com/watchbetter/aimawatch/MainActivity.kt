package com.watchbetter.aimawatch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController

/**
 * Aima for GW — Wear OS Compose Material3
 * 页面：garage(车辆列表) → ride(驾驶) → settings(设置) → proximity(感应设置)
 */
class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_OPEN_RIDE = "open_ride"
        const val EXTRA_OPEN_MAC = "open_mac"
    }

    private var activeAppState: AimaAppState? = null
    private val handoffHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var handoffRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ProximityService.ensureRunning(this)
        val openRide = intent?.getBooleanExtra(EXTRA_OPEN_RIDE, false) == true
        val openMac = intent?.getStringExtra(EXTRA_OPEN_MAC)
        setContent {
            MaterialTheme {
                AimaApp(
                    openRideDirectly = openRide,
                    openRideMac = openMac,
                    onBindAppState = { activeAppState = it }
                )
            }
        }
    }

    override fun onDestroy() {
        activeAppState?.detachBle()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        handoffRunnable?.let { handoffHandler.removeCallbacks(it) }
        handoffRunnable = null
    }

    override fun onStop() {
        super.onStop()
        // 共享全局单 BLE 连接池：开启感应时不主动断开，保证下车手动关车秒控不重连；未开感应时 30s 后自动断连省电
        val proxOn = getSharedPreferences(ProximityService.PREF, MODE_PRIVATE)
            .getBoolean("proximity_enabled", false)
        if (proxOn) {
            ProximityService.ensureRunning(this)
        } else {
            val r = Runnable { activeAppState?.disconnect() }
            handoffRunnable = r
            handoffHandler.postDelayed(r, 30_000L)
        }
    }
}

private object Routes {
    const val GARAGE = "garage"
    const val HOME_SETTINGS = "home_settings"
    const val ABOUT = "about"
    const val RIDE = "ride/{mac}"
    const val SETTINGS = "settings/{mac}"
    const val PROXIMITY = "proximity/{mac}"

    fun ride(mac: String) = "ride/$mac"
    fun settings(mac: String) = "settings/$mac"
    fun proximity(mac: String) = "proximity/$mac"
}

@Composable
fun AimaApp(
    openRideDirectly: Boolean = false,
    openRideMac: String? = null,
    onBindAppState: (AimaAppState) -> Unit = {}
) {
    val navController = rememberSwipeDismissableNavController()

    // 全局共享：车辆库 + BLE 客户端（跨页面单连接）
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val appState = remember { AimaAppState() }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        onBindAppState(appState)
        appState.initBle(ctx)
        appState.reload(ctx)
        if (openRideDirectly) {
            val targetMac = openRideMac?.takeIf { it.isNotBlank() }
                ?: appState.vehicles.firstOrNull()?.mac
            if (!targetMac.isNullOrBlank()) {
                navController.navigate(Routes.ride(targetMac)) {
                    launchSingleTop = true
                }
            }
        }
    }

    SwipeDismissableNavHost(
        navController = navController,
        startDestination = Routes.GARAGE
    ) {
        composable(Routes.GARAGE) {
            GarageScreen(
                appState = appState,
                onOpenVehicle = { mac -> navController.navigate(Routes.ride(mac)) },
                onOpenHomeSettings = { navController.navigate(Routes.HOME_SETTINGS) }
            )
        }
        composable(Routes.HOME_SETTINGS) {
            HomeSettingsScreen(
                appState = appState,
                onOpenAbout = { navController.navigate(Routes.ABOUT) }
            )
        }
        composable(Routes.ABOUT) {
            AboutScreen()
        }
        composable(Routes.RIDE) { backStack ->
            val mac = backStack.arguments?.getString("mac") ?: return@composable
            // 驾驶页禁用滑动返回：右滑是"上电"手势，被 SwipeDismiss 抢走会直接退回主页
            androidx.compose.foundation.layout.Box(
                modifier = androidx.compose.ui.Modifier.blockSwipeDismiss()
            ) {
                RideScreen(
                    appState = appState,
                    mac = mac,
                    onOpenSettings = { navController.navigate(Routes.settings(mac)) },
                    onBack = { navController.popBackStack() }
                )
            }
        }
        composable(Routes.SETTINGS) { backStack ->
            val mac = backStack.arguments?.getString("mac") ?: return@composable
            SettingsScreen(
                appState = appState,
                mac = mac,
                onOpenProximity = { navController.navigate(Routes.proximity(mac)) }
            )
        }
        composable(Routes.PROXIMITY) { backStack ->
            val mac = backStack.arguments?.getString("mac") ?: return@composable
            ProximityScreen(appState = appState, mac = mac)
        }
    }
}
