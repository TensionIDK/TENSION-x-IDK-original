package com.tension.idk.data

data class AppUpdateInfo(
    val apkUrl: String,
    val latestVersion: Long,
    val minVersion: Long,
    val forceUpdate: Boolean,
    val isForced: Boolean
)

sealed class UpdateDownloadState {
    object Idle : UpdateDownloadState()
    data class Downloading(
        val progressPercent: Int = -1,
        val bytesDownloaded: Long = 0,
        val totalBytes: Long = 0
    ) : UpdateDownloadState()
    data class Downloaded(val apkPath: String) : UpdateDownloadState()
    data class Error(val message: String) : UpdateDownloadState()
}
