package com.clash.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.clash.android.ui.MainViewModel
import com.clash.android.ui.screens.DashboardScreen
import com.clash.android.ui.screens.PerAppProxyScreen
import com.clash.android.ui.screens.ProfilesScreen
import com.clash.android.ui.screens.ProxiesScreen
import com.clash.android.ui.screens.SettingsScreen
import com.clash.android.ui.theme.ClashTheme

private enum class TopTab(val route: String, val label: String, val icon: ImageVector) {
    DASHBOARD("dashboard", "首页", Icons.Rounded.Home),
    PROXIES("proxies", "节点", Icons.Rounded.Public),
    PROFILES("profiles", "配置", Icons.Rounded.Description),
    SETTINGS("settings", "设置", Icons.Rounded.Settings)
}

private const val ROUTE_PER_APP_PROXY = "per_app_proxy"

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()

        setContent {
            ClashRoot()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun ClashRoot(vm: MainViewModel = viewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val vpnState by vm.vpnState.collectAsStateWithLifecycle()
    val traffic by vm.traffic.collectAsStateWithLifecycle()
    val proxyGroups by vm.proxyGroups.collectAsStateWithLifecycle()
    val previewGroups by vm.previewGroups.collectAsStateWithLifecycle()
    val connectedSinceMs by vm.connectedSinceMs.collectAsStateWithLifecycle()
    val lastError by vm.lastError.collectAsStateWithLifecycle()
    val testingGroup by vm.testingGroup.collectAsStateWithLifecycle()
    val isBusy by vm.isBusy.collectAsStateWithLifecycle()
    val snackbarMessage by vm.snackbarMessage.collectAsStateWithLifecycle()
    val installedApps by vm.installedApps.collectAsStateWithLifecycle()
    val isLoadingApps by vm.isLoadingApps.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            vm.consumeSnackbar()
        }
    }

    val activeProfile = profiles.firstOrNull { it.id == settings.activeProfileId }
        ?: profiles.firstOrNull()

    ClashTheme(themeMode = settings.themeMode) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (currentRoute != ROUTE_PER_APP_PROXY) {
                    NavigationBar {
                        TopTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = currentRoute == tab.route,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = TopTab.DASHBOARD.route,
                modifier = Modifier.padding(innerPadding)
            ) {
                composable(TopTab.DASHBOARD.route) {
                    DashboardScreen(
                        vpnState = vpnState,
                        traffic = traffic,
                        connectedSinceMs = connectedSinceMs,
                        settings = settings,
                        activeProfile = activeProfile,
                        lastError = lastError,
                        onToggleVpn = vm::toggleVpn,
                        onSelectMode = vm::setProxyMode,
                        onOpenProfiles = { navController.navigate(TopTab.PROFILES.route) },
                        onOpenPerAppProxy = { navController.navigate(ROUTE_PER_APP_PROXY) },
                        onDismissError = vm::clearError
                    )
                }

                composable(TopTab.PROXIES.route) {
                    ProxiesScreen(
                        vpnState = vpnState,
                        proxyGroups = proxyGroups,
                        previewGroups = previewGroups,
                        testingGroup = testingGroup,
                        onRefresh = vm::refreshProxies,
                        onSelectProxy = vm::selectProxy,
                        onTestLatency = vm::testGroupLatency,
                        onImportSingleNodes = vm::importSingleNodes,
                        onShowMessage = vm::showMessage
                    )
                }

                composable(TopTab.PROFILES.route) {
                    ProfilesScreen(
                        profiles = profiles,
                        activeProfileId = activeProfile?.id,
                        isBusy = isBusy,
                        onSelectProfile = vm::setActiveProfile,
                        onImportUrl = vm::importProfileUrl,
                        onImportLocalYaml = vm::importLocalYaml,
                        onUpdateProfile = vm::updateProfile,
                        onDeleteProfile = vm::deleteProfile,
                        onReadYaml = vm::readProfileYaml,
                        onSaveYaml = vm::saveProfileYaml
                    )
                }

                composable(TopTab.SETTINGS.route) {
                    SettingsScreen(
                        settings = settings,
                        onOpenPerAppProxy = { navController.navigate(ROUTE_PER_APP_PROXY) },
                        onThemeChange = vm::setThemeMode,
                        onBypassPrivateChange = vm::setBypassPrivateNetworks,
                        onIpv6Change = vm::setIpv6Enabled,
                        onAutoStartOnBootChange = vm::setAutoStartOnBoot,
                        onAllowLanChange = vm::setAllowLan,
                        onRootGatewayShareChange = vm::setRootGatewayShare
                    )
                }

                composable(ROUTE_PER_APP_PROXY) {
                    PerAppProxyScreen(
                        settings = settings,
                        vpnState = vpnState,
                        installedApps = installedApps,
                        isLoadingApps = isLoadingApps,
                        onLoadApps = { vm.loadInstalledApps() },
                        onLoadIcon = vm::getAppIcon,
                        onBack = { navController.popBackStack() },
                        onEnabledChange = vm::setPerAppEnabled,
                        onModeChange = vm::setPerAppMode,
                        onHideSystemChange = vm::setHideSystemApps,
                        onTogglePackage = vm::togglePackageSelection,
                        onBatchSetPackages = vm::setSelectedPackages
                    )
                }
            }
        }
    }
}
