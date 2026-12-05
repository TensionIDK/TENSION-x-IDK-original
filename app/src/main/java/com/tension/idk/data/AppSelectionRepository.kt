package com.tension.idk.data

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Repository managing app selection for per-app split tunneling.
 */
class AppSelectionRepository(private val context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _selectedPackage = MutableStateFlow<String?>(getSelectedPackage())
    val selectedPackage: StateFlow<String?> = _selectedPackage.asStateFlow()

    fun getSelectedPackage(): String? {
        return prefs.getString(KEY_SELECTED_PACKAGE, null)
    }

    fun setSelectedPackage(packageName: String?) {
        if (packageName.isNullOrEmpty()) {
            prefs.edit().remove(KEY_SELECTED_PACKAGE).apply()
            _selectedPackage.value = null
        } else {
            prefs.edit().putString(KEY_SELECTED_PACKAGE, packageName).apply()
            _selectedPackage.value = packageName
        }
    }

    /**
     * Retrieves all installed applications on the device.
     */
    suspend fun getInstalledApps(includeSystemApps: Boolean = false): List<AppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val installedApps = try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
        } catch (e: Exception) {
            emptyList()
        }

        val currentSelected = getSelectedPackage()
        val ownPackage = context.packageName

        installedApps
            .filter { app ->
                // Don't allow selecting ourselves as target (prevent infinite tunnel loop)
                app.packageName != ownPackage
            }
            .filter { app ->
                if (includeSystemApps) true
                else (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0
            }
            .map { app ->
                val appName = try {
                    pm.getApplicationLabel(app).toString()
                } catch (e: Exception) {
                    app.packageName
                }
                val icon = try {
                    pm.getApplicationIcon(app)
                } catch (e: Exception) {
                    null
                }
                val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0

                AppInfo(
                    packageName = app.packageName,
                    appName = appName,
                    isSystemApp = isSystem,
                    isSelected = app.packageName == currentSelected,
                    icon = icon
                )
            }
            .sortedWith(compareByDescending<AppInfo> { it.isSelected }.thenBy { it.appName.lowercase() })
    }

    /**
     * Gets detailed AppInfo for a specific package name.
     */
    fun getAppInfoForPackage(packageName: String?): AppInfo? {
        if (packageName.isNullOrEmpty()) return null
        val pm = context.packageManager
        return try {
            val app = pm.getApplicationInfo(packageName, 0)
            val appName = pm.getApplicationLabel(app).toString()
            val icon = pm.getApplicationIcon(app)
            val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            AppInfo(
                packageName = packageName,
                appName = appName,
                isSystemApp = isSystem,
                isSelected = true,
                icon = icon
            )
        } catch (e: Exception) {
            AppInfo(
                packageName = packageName,
                appName = packageName,
                isSystemApp = false,
                isSelected = true
            )
        }
    }

    companion object {
        private const val PREFS_NAME = "app_tunnel_prefs"
        private const val KEY_SELECTED_PACKAGE = "selected_app_package"
    }
}
