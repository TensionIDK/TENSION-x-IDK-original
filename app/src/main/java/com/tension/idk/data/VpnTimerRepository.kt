package com.tension.idk.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Singleton repository managing optional Auto-Off Timer settings (1.0 to 3.0 seconds, in 0.10s increments).
 */
class VpnTimerRepository private constructor(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _isTimerEnabled = MutableStateFlow(prefs.getBoolean(KEY_TIMER_ENABLED, false))
    val isTimerEnabled: StateFlow<Boolean> = _isTimerEnabled.asStateFlow()

    private val _timerDurationSeconds = MutableStateFlow(loadInitialDuration())
    val timerDurationSeconds: StateFlow<Float> = _timerDurationSeconds.asStateFlow()

    private fun loadInitialDuration(): Float {
        return try {
            prefs.getFloat(KEY_TIMER_DURATION, 2.0f)
        } catch (e: ClassCastException) {
            try {
                prefs.getInt(KEY_TIMER_DURATION, 2).toFloat()
            } catch (e2: Exception) {
                2.0f
            }
        }.coerceIn(1.0f, 3.0f)
    }

    fun setTimerEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TIMER_ENABLED, enabled).apply()
        _isTimerEnabled.value = enabled
    }

    fun setTimerDurationSeconds(duration: Float) {
        val clamped = (Math.round(duration * 10.0) / 10.0).toFloat().coerceIn(1.0f, 3.0f)
        prefs.edit().putFloat(KEY_TIMER_DURATION, clamped).apply()
        _timerDurationSeconds.value = clamped
    }

    companion object {
        private const val PREFS_NAME = "vpn_timer_prefs"
        private const val KEY_TIMER_ENABLED = "key_timer_enabled"
        private const val KEY_TIMER_DURATION = "key_timer_duration"

        @Volatile
        private var INSTANCE: VpnTimerRepository? = null

        fun getInstance(context: Context): VpnTimerRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: VpnTimerRepository(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
