package com.tension.idk.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.tension.idk.MainActivity
import com.tension.idk.data.AppSelectionRepository
import com.tension.idk.data.FloatingButtonRepository
import com.tension.idk.data.TunnelState
import com.tension.idk.data.TunnelStatsRepository
import com.tension.idk.data.VpnTimerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Android VpnService implementation for Per-App Virtual Tunnel.
 */
class AppVpnService : VpnService() {

    private val TAG = "AppVpnService"
    private var vpnInterface: ParcelFileDescriptor? = null
    private var trafficEngine: TunTrafficEngine? = null
    private val serviceScope = CoroutineScope(Dispatchers.IO + Job())
    private var autoOffTimerJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        Log.i(TAG, "onStartCommand received action: $action")

        when (action) {
            ACTION_STOP -> {
                stopTunnel()
                return START_NOT_STICKY
            }
            ACTION_RELEASE_HELD -> {
                trafficEngine?.releaseHeldPackets()
                return START_STICKY
            }
            ACTION_START -> {
                val targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE)
                    ?: AppSelectionRepository(this).getSelectedPackage()

                if (targetPackage.isNullOrEmpty()) {
                    Log.e(TAG, "No target package selected for VPN tunnel!")
                    TunnelStatsRepository.setTunnelState(TunnelState.ERROR, "No app selected for tunnel routing.")
                    stopSelf()
                    return START_NOT_STICKY
                }

                startTunnel(targetPackage)
            }
        }
        return START_STICKY
    }

    private fun startTunnel(targetPackage: String) {
        TunnelStatsRepository.setTunnelState(TunnelState.CONNECTING)
        val appRepo = AppSelectionRepository(this)
        val appInfo = appRepo.getAppInfoForPackage(targetPackage)
        val appLabel = appInfo?.appName ?: targetPackage

        TunnelStatsRepository.setSelectedApp(targetPackage, appLabel)

        try {
            // Build virtual VPN interface specifically for the target app
            val builder = Builder()
                .setSession("AppTunnel ($appLabel)")
                .addAddress("10.1.1.1", 32)
                .addRoute("0.0.0.0", 0)
                .setMtu(1500)

            // CRITICAL STEP 1: Add allowed application so ONLY this target app passes through tunnel!
            try {
                builder.addAllowedApplication(targetPackage)
                Log.i(TAG, "Successfully added $targetPackage to VPN tunnel split-tunnel route.")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to add allowed application $targetPackage: ${e.message}")
                TunnelStatsRepository.setTunnelState(TunnelState.ERROR, "Selected app not found or unavailable on device.")
                stopSelf()
                return
            }

            vpnInterface = builder.establish()

            val pfd = vpnInterface
            if (pfd == null) {
                Log.e(TAG, "VpnService builder establish() returned null file descriptor!")
                TunnelStatsRepository.setTunnelState(TunnelState.ERROR, "Could not establish virtual TUN interface.")
                stopSelf()
                return
            }

            // Start foreground notification
            val notification = createNotification("AppTunnel Active", "Routing traffic exclusively for $appLabel")
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    0
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }

            // Instantiate traffic engine
            trafficEngine = TunTrafficEngine(this, pfd).apply {
                start()
            }

            TunnelStatsRepository.setTunnelState(TunnelState.CONNECTED)
            SoundEffectPlayer.playVpnOnBeep()
            Log.i(TAG, "AppTunnel VPN successfully connected for package: $targetPackage")

            // Optional Auto-Off Timer Execution (Checks Freeze Timer or VPN Timer)
            val timerRepo = VpnTimerRepository.getInstance(this)
            val floatingRepo = FloatingButtonRepository.getInstance(this)
            val isTimerActive = timerRepo.isTimerEnabled.value || floatingRepo.isFreezeTimerEnabled.value
            val durationSec = if (floatingRepo.isFreezeTimerEnabled.value) {
                floatingRepo.freezeTimerDuration.value
            } else {
                timerRepo.timerDurationSeconds.value
            }

            if (isTimerActive) {
                Log.i(TAG, "Auto-Off Timer enabled: Scheduled to disconnect in $durationSec second(s)...")
                autoOffTimerJob?.cancel()
                autoOffTimerJob = serviceScope.launch {
                    val delayMillis = (durationSec * 1000f).toLong()
                    delay(delayMillis)
                    if (TunnelStatsRepository.stats.value.state == TunnelState.CONNECTED) {
                        Log.i(TAG, "Auto-Off Timer expired ($durationSec s). Disconnecting VPN automatically...")
                        SoundEffectPlayer.playVpnOffBoop()
                        stopTunnel()
                    }
                }
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error starting VPN tunnel: ${e.message}", e)
            TunnelStatsRepository.setTunnelState(TunnelState.ERROR, "Tunnel start error: ${e.message}")
            stopTunnel()
        }
    }

    private fun stopTunnel() {
        Log.i(TAG, "Stopping VPN tunnel...")
        if (TunnelStatsRepository.stats.value.state == TunnelState.CONNECTED ||
            TunnelStatsRepository.stats.value.state == TunnelState.CONNECTING) {
            SoundEffectPlayer.playVpnOffBoop()
        }
        autoOffTimerJob?.cancel()
        autoOffTimerJob = null
        try {
            trafficEngine?.stop()
            trafficEngine = null

            vpnInterface?.close()
            vpnInterface = null
        } catch (e: Exception) {
            Log.e(TAG, "Error closing VPN interface: ${e.message}")
        } finally {
            TunnelStatsRepository.setFreezeHolding(false)
            TunnelStatsRepository.setTunnelState(TunnelState.DISCONNECTED)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "AppTunnel VPN Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows active status for app-specific VPN tunnel"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(title: String, text: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Disconnect",
                PendingIntent.getService(
                    this,
                    1,
                    Intent(this, AppVpnService::class.java).apply { action = ACTION_STOP },
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    companion object {
        const val ACTION_START = "com.tension.idk.service.AppVpnService.START"
        const val ACTION_STOP = "com.tension.idk.service.AppVpnService.STOP"
        const val ACTION_RELEASE_HELD = "com.tension.idk.service.AppVpnService.RELEASE_HELD"
        const val EXTRA_TARGET_PACKAGE = "extra_target_package"
        private const val CHANNEL_ID = "app_tunnel_channel"
        private const val NOTIFICATION_ID = 1001
    }
}
