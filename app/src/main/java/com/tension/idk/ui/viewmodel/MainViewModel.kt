package com.tension.idk.ui.viewmodel

import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tension.idk.data.AppInfo
import com.tension.idk.data.AppSelectionRepository
import com.tension.idk.data.AppUpdateInfo
import com.tension.idk.data.AuthRepository
import com.tension.idk.data.AuthState
import com.tension.idk.data.FloatingButtonRepository
import com.tension.idk.data.PacketHoldingRules
import com.tension.idk.data.PacketLog
import com.tension.idk.data.SignOutResult
import com.tension.idk.data.TunnelStats
import com.tension.idk.data.TunnelStatsRepository
import com.tension.idk.data.UpdateDownloadState
import com.tension.idk.data.UpdateRepository
import com.tension.idk.data.VpnTimerRepository
import android.os.CountDownTimer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class AppFilterMode {
    ALL,
    USER,
    SYSTEM
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appRepo = AppSelectionRepository(application)
    private val floatingRepo = FloatingButtonRepository.getInstance(application)
    private val timerRepo = VpnTimerRepository.getInstance(application)
    private val authRepo = AuthRepository(application)
    private val updateRepo = UpdateRepository(application)

    val updateInfo: StateFlow<AppUpdateInfo?> = updateRepo.updateInfo
    val updateDownloadState: StateFlow<UpdateDownloadState> = updateRepo.downloadState

    private val _isUpdateDialogDismissed = MutableStateFlow(false)
    val isUpdateDialogDismissed: StateFlow<Boolean> = _isUpdateDialogDismissed.asStateFlow()

    private val _authState = MutableStateFlow<AuthState>(AuthState.Initial)
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    val isTrialUser: StateFlow<Boolean> = _authState.map { it is AuthState.TrialActive }
        .stateIn(viewModelScope, SharingStarted.Eagerly, authRepo.isTrialActive)

    private val _trialCountdownText = MutableStateFlow<String?>(null)
    val trialCountdownText: StateFlow<String?> = _trialCountdownText.asStateFlow()

    private val _showTrialExpiredDialog = MutableStateFlow(false)
    val showTrialExpiredDialog: StateFlow<Boolean> = _showTrialExpiredDialog.asStateFlow()

    private var trialCountDownTimer: CountDownTimer? = null

    private val _isSigningOut = MutableStateFlow(false)
    val isSigningOut: StateFlow<Boolean> = _isSigningOut.asStateFlow()

    private val _isTrialActivating = MutableStateFlow(false)
    val isTrialActivating: StateFlow<Boolean> = _isTrialActivating.asStateFlow()

    private val _trialExpiredDialogMessage = MutableStateFlow<String?>(null)
    val trialExpiredDialogMessage: StateFlow<String?> = _trialExpiredDialogMessage.asStateFlow()

    private val _trialToastMessage = MutableStateFlow<String?>(null)
    val trialToastMessage: StateFlow<String?> = _trialToastMessage.asStateFlow()

    private val _signOutError = MutableStateFlow<String?>(null)
    val signOutError: StateFlow<String?> = _signOutError.asStateFlow()

    val savedEmail: String
        get() = authRepo.savedEmail

    val savedPassword: String
        get() = authRepo.savedPassword

    val isRememberMe: Boolean
        get() = authRepo.isRememberMe

    val stats: StateFlow<TunnelStats> = TunnelStatsRepository.stats
    val holdingRules: StateFlow<PacketHoldingRules> = TunnelStatsRepository.holdingRules
    val isLoggingEnabled: StateFlow<Boolean> = TunnelStatsRepository.isLoggingEnabled
    val packetLogs: StateFlow<List<PacketLog>> = TunnelStatsRepository.packetLogs

    // Master overlay active toggle
    val isOverlayActive: StateFlow<Boolean> = floatingRepo.isOverlayActive
    val isFloatingEnabled: StateFlow<Boolean> = floatingRepo.isFloatingEnabled

    // Freeze Mode Properties
    val isFreezeEnabled: StateFlow<Boolean> = floatingRepo.isFreezeEnabled
    val freezeSizeDp: StateFlow<Int> = floatingRepo.freezeSizeDp
    val freezeAlpha: StateFlow<Float> = floatingRepo.freezeAlpha
    val isFreezeTimerEnabled: StateFlow<Boolean> = floatingRepo.isFreezeTimerEnabled
    val freezeTimerDuration: StateFlow<Float> = floatingRepo.freezeTimerDuration

    // App List & Filter
    private val _installedApps = MutableStateFlow<List<AppInfo>>(emptyList())
    val installedApps: StateFlow<List<AppInfo>> = _installedApps.asStateFlow()

    private val _isLoadingApps = MutableStateFlow(false)
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _filterMode = MutableStateFlow(AppFilterMode.USER)
    val filterMode: StateFlow<AppFilterMode> = _filterMode.asStateFlow()

    val filteredApps = combine(_installedApps, _searchQuery, _filterMode) { apps, query, filter ->
        apps.filter { app ->
            val matchesSearch = query.isEmpty() ||
                    app.appName.contains(query, ignoreCase = true) ||
                    app.packageName.contains(query, ignoreCase = true)

            val matchesFilter = when (filter) {
                AppFilterMode.ALL -> true
                AppFilterMode.USER -> !app.isSystemApp
                AppFilterMode.SYSTEM -> app.isSystemApp
            }

            matchesSearch && matchesFilter
        }
    }

    private val _selectedAppInfo = MutableStateFlow<AppInfo?>(null)
    val selectedAppInfo: StateFlow<AppInfo?> = _selectedAppInfo.asStateFlow()

    init {
        loadInstalledApps()
        loadSelectedApp()
        checkTrialOnStartup()
        checkForUpdates()
    }

    fun checkTrialOnStartup() {
        if (authRepo.isTrialActive || _authState.value is AuthState.TrialActive) {
            viewModelScope.launch {
                when (val result = authRepo.verifyCurrentTrial()) {
                    is com.tension.idk.data.TrialResult.Success -> {
                        val remainingText = formatRemainingTime(result.remainingMillis)
                        _authState.value = AuthState.TrialActive(
                            email = result.email,
                            trialEndMillis = result.trialEndMillis,
                            remainingMillis = result.remainingMillis,
                            deviceId = authRepo.currentDeviceId
                        )
                        _trialToastMessage.value = "Free Trial Active: $remainingText remaining"
                        startTrialCountdown(result.trialEndMillis)
                    }
                    is com.tension.idk.data.TrialResult.Expired -> {
                        stopTrialCountdown()
                        setOverlayActive(false)
                        _authState.value = AuthState.Initial
                        _trialExpiredDialogMessage.value = result.message
                    }
                    is com.tension.idk.data.TrialResult.Error -> {
                        if (!authRepo.isTrialActive) {
                            stopTrialCountdown()
                            setOverlayActive(false)
                            _authState.value = AuthState.Initial
                            _trialExpiredDialogMessage.value = result.message
                        }
                    }
                }
            }
        }
    }

    fun activateFreeTrial(email: String) {
        viewModelScope.launch {
            _isTrialActivating.value = true
            when (val result = authRepo.activateOrVerifyTrial(email)) {
                is com.tension.idk.data.TrialResult.Success -> {
                    _isTrialActivating.value = false
                    val remainingText = formatRemainingTime(result.remainingMillis)
                    _authState.value = AuthState.TrialActive(
                        email = result.email,
                        trialEndMillis = result.trialEndMillis,
                        remainingMillis = result.remainingMillis,
                        deviceId = authRepo.currentDeviceId
                    )
                    startTrialCountdown(result.trialEndMillis)
                    _trialToastMessage.value = "Free Trial Active: $remainingText remaining"
                }
                is com.tension.idk.data.TrialResult.Expired -> {
                    _isTrialActivating.value = false
                    _trialExpiredDialogMessage.value = result.message
                }
                is com.tension.idk.data.TrialResult.Error -> {
                    _isTrialActivating.value = false
                    _signOutError.value = result.message
                }
            }
        }
    }

    fun startTrialCountdown(trialEndMillis: Long) {
        stopTrialCountdown()
        val millisRemaining = trialEndMillis - System.currentTimeMillis()
        if (millisRemaining <= 0) {
            onTrialExpired()
            return
        }

        _trialCountdownText.value = formatCountdownTime(millisRemaining)

        trialCountDownTimer = object : CountDownTimer(millisRemaining, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                _trialCountdownText.value = formatCountdownTime(millisUntilFinished)
            }

            override fun onFinish() {
                _trialCountdownText.value = "00:00"
                onTrialExpired()
            }
        }.start()
    }

    fun stopTrialCountdown() {
        trialCountDownTimer?.cancel()
        trialCountDownTimer = null
    }

    private fun onTrialExpired() {
        stopTrialCountdown()
        setOverlayActive(false)
        _showTrialExpiredDialog.value = true
        _trialCountdownText.value = null
    }

    fun expireTrialAndReturnToLogin() {
        stopTrialCountdown()
        setOverlayActive(false)
        authRepo.setTrialActive(false)
        _showTrialExpiredDialog.value = false
        _trialCountdownText.value = null
        _authState.value = AuthState.Initial
    }

    fun resumeTrialCountdown() {
        val current = _authState.value
        val endMillis = when (current) {
            is AuthState.TrialActive -> current.trialEndMillis
            else -> if (authRepo.isTrialActive) authRepo.trialEndMillis else 0L
        }

        if (endMillis > 0L) {
            startTrialCountdown(endMillis)
            checkTrialOnStartup()
        } else {
            stopTrialCountdown()
        }
    }

    fun formatCountdownTime(millisRemaining: Long): String {
        if (millisRemaining <= 0) return "00:00"
        val totalSeconds = (millisRemaining + 999) / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60

        return if (hours > 0) {
            String.format(java.util.Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun dismissTrialExpiredDialog() {
        _trialExpiredDialogMessage.value = null
    }

    fun clearTrialToast() {
        _trialToastMessage.value = null
    }

    fun formatRemainingTime(remainingMillis: Long): String {
        if (remainingMillis <= 0) return "0s"
        val totalSeconds = remainingMillis / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60

        return when {
            hours > 0 -> "${hours}h ${minutes}m"
            minutes > 0 -> "${minutes}m ${seconds}s"
            else -> "${seconds}s"
        }
    }

    fun signInWithEmailAndPassword(email: String, pass: String, rememberMe: Boolean) {
        viewModelScope.launch {
            _authState.value = AuthState.Loading
            val result = authRepo.signInWithDeviceBinding(email, pass, rememberMe)
            _authState.value = result
        }
    }

    fun dismissDeviceMismatchDialog() {
        _authState.value = AuthState.Initial
    }

    fun dismissAuthError() {
        _authState.value = AuthState.Initial
    }

    fun signOut() {
        viewModelScope.launch {
            stopTrialCountdown()
            _trialCountdownText.value = null
            if (authRepo.isTrialActive || _authState.value is AuthState.TrialActive) {
                authRepo.signOutTrial()
                _authState.value = AuthState.Initial
                return@launch
            }
            _isSigningOut.value = true
            _signOutError.value = null
            when (val result = authRepo.signOutAndUnbindDevice()) {
                is SignOutResult.Success -> {
                    _isSigningOut.value = false
                    _authState.value = AuthState.Initial
                }
                is SignOutResult.NetworkError -> {
                    _isSigningOut.value = false
                    _signOutError.value = result.message
                }
                is SignOutResult.Error -> {
                    _isSigningOut.value = false
                    _signOutError.value = result.message
                }
            }
        }
    }

    fun dismissSignOutError() {
        _signOutError.value = null
    }

    fun loadInstalledApps() {
        viewModelScope.launch {
            _isLoadingApps.value = true
            try {
                val apps = appRepo.getInstalledApps(includeSystemApps = true)
                _installedApps.value = apps
                loadSelectedApp()
            } finally {
                _isLoadingApps.value = false
            }
        }
    }

    private fun loadSelectedApp() {
        val pkg = appRepo.getSelectedPackage()
        val app = _installedApps.value.find { it.packageName == pkg }
            ?: pkg?.let { appRepo.getAppInfoForPackage(it) }
        _selectedAppInfo.value = app
    }

    fun selectApp(appInfo: AppInfo) {
        val newSelection = if (_selectedAppInfo.value?.packageName == appInfo.packageName) {
            null
        } else {
            appInfo.packageName
        }
        appRepo.setSelectedPackage(newSelection)
        _selectedAppInfo.value = if (newSelection != null) appInfo else null

        _installedApps.value = _installedApps.value.map {
            it.copy(isSelected = it.packageName == newSelection)
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setFilterMode(mode: AppFilterMode) {
        _filterMode.value = mode
    }

    fun setOverlayActive(active: Boolean) {
        if (active && !floatingRepo.isFreezeEnabled.value) {
            floatingRepo.setOverlayActive(false)
            return
        }
        floatingRepo.setOverlayActive(active)
    }

    fun setFloatingEnabled(enabled: Boolean) {
        floatingRepo.setOverlayActive(enabled)
    }

    // Freeze Mode Setters
    fun setFreezeEnabled(enabled: Boolean) {
        floatingRepo.setFreezeEnabled(enabled)
    }

    fun setFreezeSizeDp(dp: Int) {
        floatingRepo.setFreezeSizeDp(dp)
    }

    fun setFreezeAlpha(alpha: Float) {
        floatingRepo.setFreezeAlpha(alpha)
    }

    fun setFreezeTimerEnabled(enabled: Boolean) {
        floatingRepo.setFreezeTimerEnabled(enabled)
    }

    fun setFreezeTimerDuration(duration: Float) {
        floatingRepo.setFreezeTimerDuration(duration)
    }

    fun triggerReleaseHeldPackets(context: Context) {
        val intent = android.content.Intent(context, com.tension.idk.service.AppVpnService::class.java).apply {
            action = com.tension.idk.service.AppVpnService.ACTION_RELEASE_HELD
        }
        context.startService(intent)
    }

    fun checkForUpdates() {
        viewModelScope.launch {
            updateRepo.checkForUpdates()
        }
    }

    fun startUpdateDownload() {
        updateRepo.startDownload(viewModelScope)
    }

    fun installDownloadedApk() {
        updateRepo.installApk()
    }

    fun dismissUpdateDialog() {
        _isUpdateDialogDismissed.value = true
    }

    override fun onCleared() {
        super.onCleared()
        stopTrialCountdown()
        updateRepo.cleanup()
    }
}
