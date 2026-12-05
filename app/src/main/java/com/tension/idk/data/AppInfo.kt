package com.tension.idk.data

import android.graphics.drawable.Drawable

/**
 * Represents an installed Android application that can be selected for split-tunneling.
 */
data class AppInfo(
    val packageName: String,
    val appName: String,
    val isSystemApp: Boolean,
    val isSelected: Boolean = false,
    val icon: Drawable? = null
)
