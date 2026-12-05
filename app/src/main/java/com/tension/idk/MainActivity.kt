package com.tension.idk

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tension.idk.data.AuthState
import com.tension.idk.service.AppVpnService
import com.tension.idk.service.FloatingButtonService
import com.tension.idk.ui.dialogs.UpdateDialog
import com.tension.idk.ui.screens.AppSelectionScreen
import com.tension.idk.ui.screens.ArchitectureExplanationScreen
import com.tension.idk.ui.screens.HomeScreen
import com.tension.idk.ui.screens.LoginScreen
import com.tension.idk.ui.screens.SettingsScreen
import com.tension.idk.ui.theme.AppTunnelTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.tension.idk.ui.theme.CyanPrimary
import com.tension.idk.ui.theme.DarkSurface
import com.tension.idk.ui.theme.TextMuted
import com.tension.idk.ui.theme.CrimsonDisconnected
import com.tension.idk.ui.theme.TextPrimary
import com.tension.idk.ui.theme.TextSecondary
import com.tension.idk.ui.viewmodel.MainViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (com.google.firebase.FirebaseApp.getApps(this).isEmpty()) {
            com.google.firebase.FirebaseApp.initializeApp(this)
        }
        enableEdgeToEdge()

        setContent {
            AppTunnelTheme {
                val authState by viewModel.authState.collectAsStateWithLifecycle()
                val updateInfo by viewModel.updateInfo.collectAsStateWithLifecycle()
                val updateDownloadState by viewModel.updateDownloadState.collectAsStateWithLifecycle()
                val isUpdateDialogDismissed by viewModel.isUpdateDialogDismissed.collectAsStateWithLifecycle()

                val isTrialActivating by viewModel.isTrialActivating.collectAsStateWithLifecycle()
                val trialExpiredDialogMessage by viewModel.trialExpiredDialogMessage.collectAsStateWithLifecycle()
                val trialToastMessage by viewModel.trialToastMessage.collectAsStateWithLifecycle()

                val isTrialUser by viewModel.isTrialUser.collectAsStateWithLifecycle()
                val trialCountdownText by viewModel.trialCountdownText.collectAsStateWithLifecycle()
                val showTrialExpiredDialog by viewModel.showTrialExpiredDialog.collectAsStateWithLifecycle()

                // Display brief trial toast indicating remaining trial time
                androidx.compose.runtime.LaunchedEffect(trialToastMessage) {
                    trialToastMessage?.let { msg ->
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        viewModel.clearTrialToast()
                    }
                }

                // Automatically turn OFF active toggle and dismiss floating overlays when trial expires
                androidx.compose.runtime.LaunchedEffect(showTrialExpiredDialog) {
                    if (showTrialExpiredDialog) {
                        stopVpnService()
                        stopService(Intent(this@MainActivity, FloatingButtonService::class.java))
                    }
                }

                when (val state = authState) {
                    is AuthState.Authenticated, is AuthState.TrialActive -> {
                        MainAppScreen(
                            viewModel = viewModel,
                            isTrialUser = isTrialUser,
                            trialCountdownText = trialCountdownText,
                            showTrialExpiredDialog = showTrialExpiredDialog,
                            onStartVpnRequested = { targetPkg ->
                                prepareAndStartVpn(targetPkg)
                            },
                            onStopVpnRequested = {
                                stopVpnService()
                            }
                        )
                    }
                    else -> {
                        val isLoading = state is AuthState.Loading
                        val errorMessage = (state as? AuthState.Error)?.message
                        val mismatchMessage = (state as? AuthState.DeviceMismatchError)?.message

                        LoginScreen(
                            isLoading = isLoading,
                            errorMessage = errorMessage,
                            deviceMismatchDialogMessage = mismatchMessage,
                            trialExpiredDialogMessage = trialExpiredDialogMessage,
                            isTrialActivating = isTrialActivating,
                            initialEmail = viewModel.savedEmail,
                            initialPassword = viewModel.savedPassword,
                            initialRememberMe = viewModel.isRememberMe,
                            onSignIn = { email, password, rememberMe ->
                                viewModel.signInWithEmailAndPassword(email, password, rememberMe)
                            },
                            onActivateTrial = { email ->
                                viewModel.activateFreeTrial(email)
                            },
                            onDismissDeviceMismatchDialog = {
                                viewModel.dismissDeviceMismatchDialog()
                            },
                            onDismissTrialExpiredDialog = {
                                viewModel.dismissTrialExpiredDialog()
                            },
                            onDismissError = {
                                viewModel.dismissAuthError()
                            }
                        )
                    }
                }

                // In-App Updater Dialog
                updateInfo?.let { info ->
                    if (!isUpdateDialogDismissed || info.isForced) {
                        UpdateDialog(
                            updateInfo = info,
                            downloadState = updateDownloadState,
                            onUpdateNow = {
                                viewModel.startUpdateDownload()
                            },
                            onInstall = {
                                viewModel.installDownloadedApk()
                            },
                            onDismiss = {
                                viewModel.dismissUpdateDialog()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.resumeTrialCountdown()
    }

    override fun onStop() {
        super.onStop()
        viewModel.stopTrialCountdown()
    }

    override fun onDestroy() {
        super.onDestroy()
        viewModel.stopTrialCountdown()
    }

    private var pendingTargetPackage: String? = null

    private val vpnPrepareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val pkg = pendingTargetPackage ?: viewModel.selectedAppInfo.value?.packageName
            if (!pkg.isNullOrEmpty()) {
                startVpnService(pkg)
            }
        } else {
            Toast.makeText(this, "VPN permission is required to create virtual tunnel", Toast.LENGTH_LONG).show()
        }
    }

    private fun prepareAndStartVpn(targetPackage: String) {
        pendingTargetPackage = targetPackage
        val intent = VpnService.prepare(this)
        if (intent != null) {
            vpnPrepareLauncher.launch(intent)
        } else {
            // Already authorized
            startVpnService(targetPackage)
        }
    }

    private fun startVpnService(targetPackage: String) {
        val intent = Intent(this, AppVpnService::class.java).apply {
            action = AppVpnService.ACTION_START
            putExtra(AppVpnService.EXTRA_TARGET_PACKAGE, targetPackage)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopVpnService() {
        val intent = Intent(this, AppVpnService::class.java).apply {
            action = AppVpnService.ACTION_STOP
        }
        startService(intent)
    }
}

@Composable
fun MainAppScreen(
    viewModel: MainViewModel,
    isTrialUser: Boolean = false,
    trialCountdownText: String? = null,
    showTrialExpiredDialog: Boolean = false,
    onStartVpnRequested: (String) -> Unit,
    onStopVpnRequested: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var showingArchitectureScreen by remember { androidx.compose.runtime.mutableStateOf(false) }

    val isOverlayActive by viewModel.isOverlayActive.collectAsStateWithLifecycle()

    val isFreezeEnabled by viewModel.isFreezeEnabled.collectAsStateWithLifecycle()
    val freezeSizeDp by viewModel.freezeSizeDp.collectAsStateWithLifecycle()
    val freezeAlpha by viewModel.freezeAlpha.collectAsStateWithLifecycle()
    val isFreezeTimerEnabled by viewModel.isFreezeTimerEnabled.collectAsStateWithLifecycle()
    val freezeTimerDuration by viewModel.freezeTimerDuration.collectAsStateWithLifecycle()

    val isSigningOut by viewModel.isSigningOut.collectAsStateWithLifecycle()
    val signOutError by viewModel.signOutError.collectAsStateWithLifecycle()
    val installedApps by viewModel.filteredApps.collectAsStateWithLifecycle(initialValue = emptyList())
    val selectedApp by viewModel.selectedAppInfo.collectAsStateWithLifecycle()
    val isLoadingApps by viewModel.isLoadingApps.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val filterMode by viewModel.filterMode.collectAsStateWithLifecycle()

    val context = androidx.compose.ui.platform.LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    androidx.compose.runtime.LaunchedEffect(isOverlayActive, isFreezeEnabled) {
        val intent = Intent(context, FloatingButtonService::class.java)
        if (isOverlayActive && isFreezeEnabled) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || android.provider.Settings.canDrawOverlays(context)) {
                ContextCompat.startForegroundService(context, intent)
            }
        } else {
            context.stopService(intent)
            if (isOverlayActive && !isFreezeEnabled) {
                viewModel.setOverlayActive(false)
            }
        }
    }

    // Pop back to tab 0 if back is pressed on sub-screens
    if (showingArchitectureScreen) {
        BackHandler { showingArchitectureScreen = false }
    } else if (selectedTab != 0) {
        BackHandler { selectedTab = 0 }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (!showingArchitectureScreen) {
                NavigationBar(
                    containerColor = DarkSurface,
                    tonalElevation = 8.dp
                ) {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.Dashboard, contentDescription = "Dashboard") },
                        label = { Text("Dashboard") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = CyanPrimary,
                            selectedTextColor = CyanPrimary,
                            unselectedIconColor = TextMuted,
                            unselectedTextColor = TextMuted,
                            indicatorColor = CyanPrimary.copy(alpha = 0.15f)
                        ),
                        modifier = Modifier.testTag("nav_dashboard")
                    )

                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Apps, contentDescription = "Select App") },
                        label = { Text("Select App") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = CyanPrimary,
                            selectedTextColor = CyanPrimary,
                            unselectedIconColor = TextMuted,
                            unselectedTextColor = TextMuted,
                            indicatorColor = CyanPrimary.copy(alpha = 0.15f)
                        ),
                        modifier = Modifier.testTag("nav_select_app")
                    )

                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                        label = { Text("Settings") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = CyanPrimary,
                            selectedTextColor = CyanPrimary,
                            unselectedIconColor = TextMuted,
                            unselectedTextColor = TextMuted,
                            indicatorColor = CyanPrimary.copy(alpha = 0.15f)
                        ),
                        modifier = Modifier.testTag("nav_settings")
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            if (showingArchitectureScreen) {
                ArchitectureExplanationScreen(
                    onBack = { showingArchitectureScreen = false }
                )
            } else {
                when (selectedTab) {
                    0 -> HomeScreen(
                        isOverlayActive = isOverlayActive,
                        isFreezeEnabled = isFreezeEnabled,
                        isTrialUser = isTrialUser,
                        trialCountdownText = trialCountdownText,
                        onToggleOverlayActive = viewModel::setOverlayActive
                    )

                    1 -> AppSelectionScreen(
                        apps = installedApps,
                        selectedApp = selectedApp,
                        isLoading = isLoadingApps,
                        searchQuery = searchQuery,
                        filterMode = filterMode,
                        onSearchQueryChange = viewModel::setSearchQuery,
                        onFilterModeChange = viewModel::setFilterMode,
                        onSelectApp = { app ->
                            viewModel.selectApp(app)
                            scope.launch {
                                snackbarHostState.showSnackbar("Target set to ${app.appName}")
                            }
                        }
                    )

                    2 -> SettingsScreen(
                        isFreezeEnabled = isFreezeEnabled,
                        freezeSizeDp = freezeSizeDp,
                        freezeAlpha = freezeAlpha,
                        isFreezeTimerEnabled = isFreezeTimerEnabled,
                        freezeTimerDuration = freezeTimerDuration,
                        onToggleFreeze = viewModel::setFreezeEnabled,
                        onChangeFreezeSizeDp = viewModel::setFreezeSizeDp,
                        onChangeFreezeAlpha = viewModel::setFreezeAlpha,
                        onToggleFreezeTimer = viewModel::setFreezeTimerEnabled,
                        onChangeFreezeTimerDuration = viewModel::setFreezeTimerDuration,

                        isSigningOut = isSigningOut,
                        signOutErrorMessage = signOutError,
                        onDismissSignOutError = viewModel::dismissSignOutError,
                        onSignOut = { viewModel.signOut() }
                    )
                }
            }
        }
    }

    // Non-cancelable Trial Expired Alert Dialog
    if (showTrialExpiredDialog) {
        AlertDialog(
            onDismissRequest = {}, // Non-cancelable
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false
            ),
            icon = {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = CrimsonDisconnected,
                    modifier = Modifier.size(36.dp)
                )
            },
            title = {
                Text(
                    text = "Trial Expired",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    textAlign = TextAlign.Center
                )
            },
            text = {
                Text(
                    text = "Your trial period has expired. Please contact the developer to purchase full access.",
                    fontSize = 14.sp,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.expireTrialAndReturnToLogin() },
                    colors = ButtonDefaults.buttonColors(containerColor = CyanPrimary),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("trial_expired_redirect_button")
                ) {
                    Text(
                        text = "OK",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            },
            containerColor = DarkSurface,
            shape = RoundedCornerShape(20.dp)
        )
    }
}
