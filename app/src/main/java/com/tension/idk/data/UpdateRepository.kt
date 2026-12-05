package com.tension.idk.data

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.File

import com.google.firebase.FirebaseApp
import com.tension.idk.R

// ============================================================================
// HARDCODED APP VERSION CONSTANT
// Change this number whenever you release a new update
// ============================================================================
val CURRENT_APP_VERSION: Int = 5

class UpdateRepository(private val context: Context) {

    private val firestore: FirebaseFirestore by lazy {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        val databaseId = try {
            context.getString(R.string.firestore_database_id).takeIf { it.isNotBlank() && it != "(default)" }
        } catch (e: Exception) {
            null
        }
        if (!databaseId.isNullOrEmpty()) {
            FirebaseFirestore.getInstance(FirebaseApp.getInstance(), databaseId)
        } else {
            FirebaseFirestore.getInstance()
        }
    }
    private val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val TAG = "UpdateRepository"

    private val _updateInfo = MutableStateFlow<AppUpdateInfo?>(null)
    val updateInfo: StateFlow<AppUpdateInfo?> = _updateInfo.asStateFlow()

    private val _downloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadState: StateFlow<UpdateDownloadState> = _downloadState.asStateFlow()

    private var activeDownloadId: Long = -1L
    private var downloadTrackingJob: Job? = null
    private var downloadedApkFile: File? = null
    private var isReceiverRegistered = false

    private val downloadCompleteReceiver = object : BroadcastReceiver() {
        override fun onReceive(recvContext: Context?, intent: Intent?) {
            if (intent?.action == DownloadManager.ACTION_DOWNLOAD_COMPLETE) {
                val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                if (id != -1L && id == activeDownloadId) {
                    handleDownloadCompleted(id)
                }
            }
        }
    }

    /**
     * Checks Firestore (app_config/version) for updates.
     * Reads ONLY: apk_url, latest_version, min_version, force_update.
     *
     * FIRST CHECK: If CURRENT_APP_VERSION >= latest_version, STOP immediately.
     * SECOND CHECK: If latest_version > CURRENT_APP_VERSION:
     *   - If CURRENT_APP_VERSION < min_version OR force_update == true: FORCED update
     *   - Otherwise: OPTIONAL update
     */
    suspend fun checkForUpdates(): AppUpdateInfo? {
        return try {
            val snapshot = firestore.collection("app_config")
                .document("version")
                .get()
                .await()

            if (!snapshot.exists()) {
                Log.d(TAG, "No app_config/version document found in Firestore")
                _updateInfo.value = null
                return null
            }

            // Read ONLY these 4 fields from Firestore (app_config/version)
            val apkUrl = snapshot.getString("apk_url") ?: ""
            val latestVersion = snapshot.getLong("latest_version")
                ?: (snapshot.get("latest_version") as? Number)?.toLong()
                ?: 0L
            val minVersion = snapshot.getLong("min_version")
                ?: (snapshot.get("min_version") as? Number)?.toLong()
                ?: 0L
            val forceUpdate = snapshot.getBoolean("force_update") ?: false

            Log.d(
                TAG,
                "Version check: CURRENT_APP_VERSION=$CURRENT_APP_VERSION, latest_version=$latestVersion, min_version=$minVersion, force_update=$forceUpdate"
            )

            // FIRST CHECK: If CURRENT_APP_VERSION >= latest_version, STOP immediately. The app is completely up to date. Do not show any popup.
            if (CURRENT_APP_VERSION >= latestVersion) {
                Log.d(TAG, "App is up to date ($CURRENT_APP_VERSION >= $latestVersion). Stopping immediately.")
                _updateInfo.value = null
                return null
            }

            // SECOND CHECK: If latest_version > CURRENT_APP_VERSION:
            // If CURRENT_APP_VERSION < min_version OR force_update == true: Show a FORCED update dialog (cannot be closed, no 'Later' button, only 'Update').
            // Otherwise: Show an OPTIONAL update dialog (has both 'Update' and 'Later' buttons).
            val isForced = CURRENT_APP_VERSION < minVersion || forceUpdate

            val info = AppUpdateInfo(
                apkUrl = apkUrl,
                latestVersion = latestVersion,
                minVersion = minVersion,
                forceUpdate = forceUpdate,
                isForced = isForced
            )

            Log.d(TAG, "Update available: latest=$latestVersion, isForced=$isForced")
            _updateInfo.value = info
            info
        } catch (e: Exception) {
            Log.e(TAG, "Failed to check for updates from Firestore", e)
            _updateInfo.value = null
            null
        }
    }

    /**
     * Downloads the APK from apk_url via DownloadManager.
     */
    fun startDownload(scope: CoroutineScope) {
        val info = _updateInfo.value ?: return
        if (info.apkUrl.isBlank()) {
            _downloadState.value = UpdateDownloadState.Error("APK URL is missing in update config")
            return
        }

        try {
            registerDownloadReceiver()

            val fileName = "app_update_${info.latestVersion}.apk"
            val downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, "downloads").apply { mkdirs() }
            if (!downloadsDir.exists()) {
                downloadsDir.mkdirs()
            }

            val targetFile = File(downloadsDir, fileName)
            if (targetFile.exists()) {
                targetFile.delete()
            }
            downloadedApkFile = targetFile

            val request = DownloadManager.Request(Uri.parse(info.apkUrl)).apply {
                setTitle("App Update v${info.latestVersion}")
                setDescription("Downloading APK update...")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, fileName)
                setMimeType("application/vnd.android.package-archive")
            }

            activeDownloadId = downloadManager.enqueue(request)
            _downloadState.value = UpdateDownloadState.Downloading(progressPercent = 0)

            startTrackingProgress(scope)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start download via DownloadManager", e)
            _downloadState.value = UpdateDownloadState.Error("Failed to start download: ${e.message}")
        }
    }

    private fun startTrackingProgress(scope: CoroutineScope) {
        downloadTrackingJob?.cancel()
        downloadTrackingJob = scope.launch(Dispatchers.IO) {
            while (isActive && activeDownloadId != -1L) {
                try {
                    val query = DownloadManager.Query().setFilterById(activeDownloadId)
                    val cursor: Cursor? = downloadManager.query(query)
                    cursor?.use { c ->
                        if (c.moveToFirst()) {
                            val bytesDownloadedIndex = c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                            val bytesTotalIndex = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                            val statusIndex = c.getColumnIndex(DownloadManager.COLUMN_STATUS)

                            val bytesDownloaded = if (bytesDownloadedIndex != -1) c.getLong(bytesDownloadedIndex) else 0L
                            val bytesTotal = if (bytesTotalIndex != -1) c.getLong(bytesTotalIndex) else 0L
                            val status = if (statusIndex != -1) c.getInt(statusIndex) else -1

                            when (status) {
                                DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING -> {
                                    val percent = if (bytesTotal > 0) ((bytesDownloaded * 100) / bytesTotal).toInt() else -1
                                    _downloadState.value = UpdateDownloadState.Downloading(
                                        progressPercent = percent,
                                        bytesDownloaded = bytesDownloaded,
                                        totalBytes = bytesTotal
                                    )
                                }
                                DownloadManager.STATUS_SUCCESSFUL -> {
                                    val file = downloadedApkFile
                                    if (file != null && file.exists()) {
                                        _downloadState.value = UpdateDownloadState.Downloaded(file.absolutePath)
                                    }
                                    return@launch
                                }
                                DownloadManager.STATUS_FAILED -> {
                                    val reasonIndex = c.getColumnIndex(DownloadManager.COLUMN_REASON)
                                    val reason = if (reasonIndex != -1) c.getInt(reasonIndex) else 0
                                    _downloadState.value = UpdateDownloadState.Error("Download failed (code: $reason)")
                                    return@launch
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Error checking download status", e)
                }
                delay(600)
            }
        }
    }

    private fun handleDownloadCompleted(downloadId: Long) {
        downloadTrackingJob?.cancel()
        try {
            val query = DownloadManager.Query().setFilterById(downloadId)
            val cursor = downloadManager.query(query)
            cursor?.use { c ->
                if (c.moveToFirst()) {
                    val statusIndex = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    val status = if (statusIndex != -1) c.getInt(statusIndex) else -1
                    if (status == DownloadManager.STATUS_SUCCESSFUL) {
                        val file = downloadedApkFile
                        if (file != null && file.exists()) {
                            _downloadState.value = UpdateDownloadState.Downloaded(file.absolutePath)
                            // Automatically trigger installation
                            installApk(file)
                        } else {
                            _downloadState.value = UpdateDownloadState.Error("Downloaded file could not be located")
                        }
                    } else {
                        _downloadState.value = UpdateDownloadState.Error("Download was unsuccessful")
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error processing completed download", e)
            _downloadState.value = UpdateDownloadState.Error("Download verification failed: ${e.message}")
        }
    }

    /**
     * Triggers APK installation using FileProvider.
     */
    fun installApk(file: File? = downloadedApkFile) {
        val apkFile = file ?: downloadedApkFile ?: return
        if (!apkFile.exists()) {
            Toast.makeText(context, "APK file not found", Toast.LENGTH_SHORT).show()
            return
        }

        // Check Unknown Sources permission for Android 8.0+ (Oreo)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!context.packageManager.canRequestPackageInstalls()) {
                Toast.makeText(
                    context,
                    "Please allow permission to install updates from unknown sources",
                    Toast.LENGTH_LONG
                ).show()
                val settingsIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(settingsIntent)
                return
            }
        }

        try {
            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )

            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            context.startActivity(installIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch package installer", e)
            Toast.makeText(context, "Failed to open installer: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun registerDownloadReceiver() {
        if (!isReceiverRegistered) {
            val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(downloadCompleteReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(downloadCompleteReceiver, filter)
            }
            isReceiverRegistered = true
        }
    }

    fun cleanup() {
        downloadTrackingJob?.cancel()
        if (isReceiverRegistered) {
            try {
                context.unregisterReceiver(downloadCompleteReceiver)
            } catch (e: Exception) {
                Log.w(TAG, "Receiver not registered or already unregistered", e)
            }
            isReceiverRegistered = false
        }
    }
}
