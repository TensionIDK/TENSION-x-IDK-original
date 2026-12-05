package com.tension.idk.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tension.idk.MainActivity
import com.tension.idk.R
import com.tension.idk.data.AppSelectionRepository
import com.tension.idk.data.FloatingButtonRepository
import com.tension.idk.data.TunnelState
import com.tension.idk.data.TunnelStatsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

/**
 * Foreground Service displaying Draggable Floating Overlay Button for
 * Freeze Mode according to Settings configuration.
 *
 * Configured with FLAG_SPLIT_TOUCH to support concurrent multi-touch interactions.
 */
class FloatingButtonService : Service() {

    private val TAG = "FloatingButtonService"
    private val serviceScope = CoroutineScope(Dispatchers.Main + Job())

    private var windowManager: WindowManager? = null

    // Freeze floating button components
    private var freezeView: FrameLayout? = null
    private var freezeImageView: ImageView? = null
    private var freezeLayoutParams: WindowManager.LayoutParams? = null
    private var freezeTimerJob: Job? = null
    private var isPositionLocked = false
    private var longPressJob: Job? = null
    private var settingsView: View? = null
    private var settingsLayoutParams: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                createNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                createNotification(),
                0
            )
        } else {
            startForeground(NOTIFICATION_ID, createNotification())
        }

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        setupFloatingButtons()
        observeState()

        // Auto-launch selected app when floating button service is turned ON
        val appRepo = AppSelectionRepository(this)
        launchTargetApp(appRepo.getSelectedPackage())
    }

    private fun setupFloatingButtons() {
        val repo = FloatingButtonRepository.getInstance(this)

        val isFreeze = repo.isFreezeEnabled.value

        // ONLY show/create Freeze floating button if isFreezeEnabled == true
        if (isFreeze && freezeView == null) {
            createFreezeButton(repo)
        } else if (!isFreeze && freezeView != null) {
            removeFreezeButton()
        }

        // If disabled, stop self so no empty overlay service runs
        if (!isFreeze) {
            stopSelf()
        }
    }

    private fun createFreezeButton(repo: FloatingButtonRepository) {
        if (!repo.isFreezeEnabled.value) return

        val sizeDp = repo.freezeSizeDp.value
        val sizePx = dpToPx(sizeDp)
        val currentAlpha = repo.freezeAlpha.value

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 80
            y = 350
        }
        freezeLayoutParams = params

        val frame = FrameLayout(this).apply {
            elevation = dpToPx(6).toFloat()
            alpha = currentAlpha
        }

        val imageView = ImageView(this).apply {
            setImageResource(R.drawable.ic_snowflake)
            val pad = dpToPx(max(8, (sizeDp * 0.22f).toInt()))
            setPadding(pad, pad, pad, pad)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        freezeImageView = imageView
        freezeView = frame

        frame.addView(
            imageView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        val isInitiallyActive = TunnelStatsRepository.isFreezeHolding.value ||
                TunnelStatsRepository.stats.value.state == TunnelState.CONNECTED ||
                TunnelStatsRepository.stats.value.state == TunnelState.CONNECTING
        updateFreezeVisuals(isInitiallyActive)

        // Touch Listener for Dragging, Tapping & Long-Press Settings (2 sec)
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f

        frame.setOnTouchListener { v, event ->
            val lp = freezeLayoutParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    initX = lp.x
                    initY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY

                    longPressJob?.cancel()
                    longPressJob = serviceScope.launch {
                        delay(2000L)
                        showSettingsOverlay()
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(event.rawX - touchX) > 20 || abs(event.rawY - touchY) > 20) {
                        longPressJob?.cancel()
                        longPressJob = null
                    }

                    if (!isPositionLocked) {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()

                        val displayMetrics = DisplayMetrics()
                        windowManager?.defaultDisplay?.getMetrics(displayMetrics)
                        val screenWidth = displayMetrics.widthPixels
                        val screenHeight = displayMetrics.heightPixels

                        lp.x = (initX + dx).coerceIn(0, max(0, screenWidth - lp.width))
                        lp.y = (initY + dy).coerceIn(0, max(0, screenHeight - lp.height))
                        windowManager?.updateViewLayout(v, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    longPressJob?.cancel()
                    longPressJob = null

                    val dx = abs(event.rawX - touchX)
                    val dy = abs(event.rawY - touchY)
                    if (dx < 15 && dy < 15) {
                        onFreezeButtonClicked()
                    }
                    true
                }
                else -> false
            }
        }

        if (repo.isFreezeEnabled.value) {
            try {
                windowManager?.addView(frame, params)
            } catch (e: Exception) {
                Log.e(TAG, "Error adding freeze overlay view: ${e.message}")
            }
        }
    }

    private fun showSettingsOverlay() {
        if (settingsView != null) {
            removeSettingsOverlay()
        }

        val lp = freezeLayoutParams ?: return
        val context: Context = this

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E1E1E"))
                cornerRadius = dpToPx(16).toFloat()
                setStroke(dpToPx(1), Color.parseColor("#00E5FF"))
            }
            setPadding(dpToPx(16), dpToPx(16), dpToPx(16), dpToPx(16))
            elevation = dpToPx(8).toFloat()
        }

        // Header Row: Title & Close Icon
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val titleText = TextView(context).apply {
            text = "Freeze Settings"
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val closeButton = ImageView(context).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(Color.parseColor("#00E5FF"))
            setPadding(dpToPx(4), dpToPx(4), dpToPx(4), dpToPx(4))
            layoutParams = LinearLayout.LayoutParams(dpToPx(32), dpToPx(32))
            setOnClickListener {
                removeSettingsOverlay()
            }
        }

        headerRow.addView(titleText)
        headerRow.addView(closeButton)
        container.addView(headerRow)

        // Divider
        val divider = View(context).apply {
            background = ColorDrawable(Color.parseColor("#333333"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpToPx(1)).apply {
                topMargin = dpToPx(12)
                bottomMargin = dpToPx(12)
            }
        }
        container.addView(divider)

        // Option 1: Lock Position Switch
        val lockRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val lockLabel = TextView(context).apply {
            text = "Lock Button Position"
            setTextColor(Color.WHITE)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val lockSwitch = Switch(context).apply {
            isChecked = isPositionLocked
            setOnCheckedChangeListener { _, checked ->
                isPositionLocked = checked
            }
        }

        lockRow.addView(lockLabel)
        lockRow.addView(lockSwitch)
        container.addView(lockRow)

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpToPx(12))
        }
        container.addView(spacer)

        // Option 2: Freeze Timer Adjuster
        val timerRepo = FloatingButtonRepository.getInstance(context)
        val timerLabel = TextView(context).apply {
            text = "Auto-Release Timer: ${String.format(java.util.Locale.US, "%.1fs", timerRepo.freezeTimerDuration.value)}"
            setTextColor(Color.parseColor("#AAAAAA"))
            textSize = 12f
        }
        container.addView(timerLabel)

        val seekBar = SeekBar(context).apply {
            max = 20
            progress = ((timerRepo.freezeTimerDuration.value - 1.0f) * 10).toInt().coerceIn(0, 20)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(4)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val duration = 1.0f + (progress * 0.1f)
                    timerRepo.setFreezeTimerDuration(duration)
                    timerLabel.text = "Auto-Release Timer: ${String.format(java.util.Locale.US, "%.1fs", duration)}"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        container.addView(seekBar)

        val displayMetrics = DisplayMetrics()
        windowManager?.defaultDisplay?.getMetrics(displayMetrics)
        val screenWidth = displayMetrics.widthPixels

        val settingsParams = WindowManager.LayoutParams(
            dpToPx(240),
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (lp.x + lp.width + dpToPx(10)).coerceIn(10, screenWidth - dpToPx(250))
            y = lp.y.coerceIn(10, displayMetrics.heightPixels - dpToPx(220))
        }

        settingsView = container
        settingsLayoutParams = settingsParams

        try {
            windowManager?.addView(container, settingsParams)
            Toast.makeText(context, "Opened Floating Settings", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e(TAG, "Error adding settings overlay: ${e.message}")
        }
    }

    private fun removeSettingsOverlay() {
        settingsView?.let {
            try {
                windowManager?.removeView(it)
            } catch (e: Exception) { /* ignore */ }
        }
        settingsView = null
        settingsLayoutParams = null
    }

    private fun removeFreezeButton() {
        removeSettingsOverlay()
        freezeView?.let {
            try {
                windowManager?.removeView(it)
            } catch (e: Exception) { /* ignore */ }
        }
        freezeView = null
        freezeImageView = null
        freezeLayoutParams = null
    }

    private fun observeState() {
        val repo = FloatingButtonRepository.getInstance(this)

        // Observe combined holding & tunnel state
        serviceScope.launch {
            combine(
                TunnelStatsRepository.isFreezeHolding,
                TunnelStatsRepository.stats
            ) { isHolding, stats ->
                isHolding || stats.state == TunnelState.CONNECTED || stats.state == TunnelState.CONNECTING
            }.collectLatest { active ->
                updateFreezeVisuals(active)
                if (!active) {
                    freezeTimerJob?.cancel()
                    freezeTimerJob = null
                }
            }
        }

        serviceScope.launch {
            repo.isFreezeEnabled.collectLatest {
                setupFloatingButtons()
            }
        }

        serviceScope.launch {
            repo.freezeSizeDp.collectLatest { dp ->
                updateFreezeSizeDp(dp)
            }
        }

        serviceScope.launch {
            repo.freezeAlpha.collectLatest { alpha ->
                freezeView?.alpha = alpha
            }
        }
    }

    private fun updateFreezeSizeDp(dp: Int) {
        val sizePx = dpToPx(dp)
        val lp = freezeLayoutParams ?: return
        if (lp.width == sizePx && lp.height == sizePx) return
        lp.width = sizePx
        lp.height = sizePx
        val pad = dpToPx(max(8, (dp * 0.22f).toInt()))
        freezeImageView?.setPadding(pad, pad, pad, pad)
        val view = freezeView ?: return
        try {
            windowManager?.updateViewLayout(view, lp)
        } catch (e: Exception) { /* ignore */ }
    }

    private fun updateFreezeVisuals(isHolding: Boolean) {
        val frame = freezeView ?: return
        val img = freezeImageView ?: return

        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (isHolding) {
                setColor(Color.parseColor("#00E676")) // Vibrant Green (Active / Holding)
                setStroke(dpToPx(2), Color.parseColor("#69F0AE"))
            } else {
                setColor(Color.parseColor("#22252A")) // Dark Ash / Matte Black (Idle)
                setStroke(dpToPx(2), Color.parseColor("#33373E"))
            }
        }
        frame.background = drawable
        img.setColorFilter(if (isHolding) Color.parseColor("#121212") else Color.parseColor("#E0E0E0"))
    }

    /**
     * Freeze Button Click Action:
     * Tapping when inactive activates the VPN connection and network hold.
     * Tapping when active deactivates and disconnects the VPN connection.
     * If Freeze Timer is toggled ON, auto-disconnects the VPN when the timer expires.
     */
    private fun onFreezeButtonClicked() {
        val repo = FloatingButtonRepository.getInstance(this)
        val isVpnConnected = TunnelStatsRepository.stats.value.state == TunnelState.CONNECTED ||
                TunnelStatsRepository.stats.value.state == TunnelState.CONNECTING
        val isCurrentlyHolding = TunnelStatsRepository.isFreezeHolding.value
        val isButtonActive = isVpnConnected || isCurrentlyHolding

        if (!isButtonActive) {
            // Activate: Connect the VPN
            val appRepo = AppSelectionRepository(this)
            val selectedPkg = appRepo.getSelectedPackage()
            if (selectedPkg.isNullOrEmpty()) {
                Toast.makeText(this, "Please select an app in TENSION first", Toast.LENGTH_SHORT).show()
                return
            }

            if (VpnService.prepare(this) != null) {
                Toast.makeText(this, "VPN permission needed", Toast.LENGTH_SHORT).show()
                return
            }

            TunnelStatsRepository.setFreezeHolding(true)
            updateFreezeVisuals(true)

            // Start VPN connection
            val intent = Intent(this, AppVpnService::class.java).apply {
                action = AppVpnService.ACTION_START
                putExtra(AppVpnService.EXTRA_TARGET_PACKAGE, selectedPkg)
            }
            ContextCompat.startForegroundService(this, intent)

            // Run independent Freeze Timer if enabled to auto-disconnect
            freezeTimerJob?.cancel()
            if (repo.isFreezeTimerEnabled.value) {
                val durationSec = repo.freezeTimerDuration.value
                val delayMillis = (durationSec * 1000f).toLong()
                freezeTimerJob = serviceScope.launch {
                    delay(delayMillis)
                    Log.i(TAG, "Freeze timer expired ($durationSec s). Disconnecting VPN...")
                    disconnectVpn()
                }
            }
        } else {
            // Deactivate: Disconnect the VPN connection
            freezeTimerJob?.cancel()
            freezeTimerJob = null
            disconnectVpn()
        }
    }

    private fun disconnectVpn() {
        freezeTimerJob?.cancel()
        freezeTimerJob = null
        TunnelStatsRepository.setFreezeHolding(false)
        updateFreezeVisuals(false)

        // Stop the VPN connection completely
        val intent = Intent(this, AppVpnService::class.java).apply {
            action = AppVpnService.ACTION_STOP
        }
        startService(intent)
    }

    private fun launchTargetApp(packageName: String?) {
        if (packageName.isNullOrEmpty()) return
        try {
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launchIntent)
                Log.i(TAG, "Successfully auto-launched selected app: $packageName")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error auto-launching $packageName: ${e.message}")
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        freezeTimerJob?.cancel()
        // Ensure VPN is disconnected if floating overlay service is stopped
        val intent = Intent(this, AppVpnService::class.java).apply {
            action = AppVpnService.ACTION_STOP
        }
        startService(intent)
        removeFreezeButton()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun dpToPx(dp: Int): Int {
        val density = resources.displayMetrics.density
        return (dp * density).toInt()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Floating Button Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the floating overlay VPN control active"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun createNotification() =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TENSION x IDK Overlay")
            .setContentText("Floating controls active over other apps")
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
            .build()

    companion object {
        private const val CHANNEL_ID = "floating_button_channel"
        private const val NOTIFICATION_ID = 2002
    }
}
