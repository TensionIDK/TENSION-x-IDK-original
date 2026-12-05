package com.tension.idk.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Singleton repository managing reactive preferences and live state for
 * the Minimalist Home Active/Deactive toggle and independent Freeze floating mode.
 */
class FloatingButtonRepository private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Master overlay active toggle (Home screen Active / Deactive)
    private val _isOverlayActive = MutableStateFlow(prefs.getBoolean(KEY_OVERLAY_ACTIVE, false))
    val isOverlayActive: StateFlow<Boolean> = _isOverlayActive.asStateFlow()

    // Backward-compatibility alias
    val isFloatingEnabled: StateFlow<Boolean> = isOverlayActive

    // --- FREEZE MODE ---
    private val _isFreezeEnabled = MutableStateFlow(prefs.getBoolean(KEY_FREEZE_ENABLED, false))
    val isFreezeEnabled: StateFlow<Boolean> = _isFreezeEnabled.asStateFlow()

    private val _freezeSizeDp = MutableStateFlow(prefs.getInt(KEY_FREEZE_SIZE_DP, 56))
    val freezeSizeDp: StateFlow<Int> = _freezeSizeDp.asStateFlow()

    private val _freezeAlpha = MutableStateFlow(prefs.getFloat(KEY_FREEZE_ALPHA, 0.85f))
    val freezeAlpha: StateFlow<Float> = _freezeAlpha.asStateFlow()

    private val _isFreezeTimerEnabled = MutableStateFlow(prefs.getBoolean(KEY_FREEZE_TIMER_ENABLED, false))
    val isFreezeTimerEnabled: StateFlow<Boolean> = _isFreezeTimerEnabled.asStateFlow()

    private val _freezeTimerDuration = MutableStateFlow(prefs.getFloat(KEY_FREEZE_TIMER_DURATION, 2.0f).coerceIn(1.0f, 3.0f))
    val freezeTimerDuration: StateFlow<Float> = _freezeTimerDuration.asStateFlow()

    // --- SETTERS ---

    fun setOverlayActive(active: Boolean) {
        prefs.edit().putBoolean(KEY_OVERLAY_ACTIVE, active).apply()
        _isOverlayActive.value = active
    }

    fun setFloatingEnabled(enabled: Boolean) = setOverlayActive(enabled)

    // Freeze Setters
    fun setFreezeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FREEZE_ENABLED, enabled).apply()
        _isFreezeEnabled.value = enabled
    }

    fun setFreezeSizeDp(dp: Int) {
        val clamped = dp.coerceIn(36, 100)
        prefs.edit().putInt(KEY_FREEZE_SIZE_DP, clamped).apply()
        _freezeSizeDp.value = clamped
    }

    fun setFreezeAlpha(alpha: Float) {
        val clamped = (Math.round(alpha * 100.0) / 100.0).toFloat().coerceIn(0.20f, 1.0f)
        prefs.edit().putFloat(KEY_FREEZE_ALPHA, clamped).apply()
        _freezeAlpha.value = clamped
    }

    fun setFreezeTimerEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FREEZE_TIMER_ENABLED, enabled).apply()
        _isFreezeTimerEnabled.value = enabled
    }

    fun setFreezeTimerDuration(duration: Float) {
        val clamped = (Math.round(duration * 10.0) / 10.0).toFloat().coerceIn(1.0f, 3.0f)
        prefs.edit().putFloat(KEY_FREEZE_TIMER_DURATION, clamped).apply()
        _freezeTimerDuration.value = clamped
    }

    companion object {
        private const val PREFS_NAME = "floating_button_prefs"
        private const val KEY_OVERLAY_ACTIVE = "key_overlay_active"

        private const val KEY_FREEZE_ENABLED = "key_freeze_enabled"
        private const val KEY_FREEZE_SIZE_DP = "key_freeze_size_dp"
        private const val KEY_FREEZE_ALPHA = "key_freeze_alpha"
        private const val KEY_FREEZE_TIMER_ENABLED = "key_freeze_timer_enabled"
        private const val KEY_FREEZE_TIMER_DURATION = "key_freeze_timer_duration"

        @Volatile
        private var INSTANCE: FloatingButtonRepository? = null

        fun getInstance(context: Context): FloatingButtonRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: FloatingButtonRepository(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
