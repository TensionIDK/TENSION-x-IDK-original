package com.tension.idk.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tension.idk.data.AppUpdateInfo
import com.tension.idk.data.UpdateDownloadState
import com.tension.idk.ui.theme.AmberConnecting
import com.tension.idk.ui.theme.CrimsonDisconnected
import com.tension.idk.ui.theme.CyanPrimary
import com.tension.idk.ui.theme.DarkBorder
import com.tension.idk.ui.theme.DarkSurface
import com.tension.idk.ui.theme.DarkSurfaceVariant
import com.tension.idk.ui.theme.EmeraldConnected
import com.tension.idk.ui.theme.TextMuted
import com.tension.idk.ui.theme.TextPrimary
import com.tension.idk.ui.theme.TextSecondary

@Composable
fun UpdateDialog(
    updateInfo: AppUpdateInfo,
    downloadState: UpdateDownloadState,
    onUpdateNow: () -> Unit,
    onInstall: () -> Unit,
    onDismiss: () -> Unit
) {
    val isForced = updateInfo.isForced

    Dialog(
        onDismissRequest = {
            if (!isForced && downloadState !is UpdateDownloadState.Downloading) {
                onDismiss()
            }
        },
        properties = DialogProperties(
            dismissOnBackPress = !isForced,
            dismissOnClickOutside = !isForced
        )
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .testTag("update_dialog"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            border = androidx.compose.foundation.BorderStroke(
                1.5.dp,
                if (isForced) AmberConnecting.copy(alpha = 0.8f) else CyanPrimary.copy(alpha = 0.5f)
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Top Icon badge
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(
                            if (isForced) AmberConnecting.copy(alpha = 0.15f) else CyanPrimary.copy(alpha = 0.15f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.SystemUpdate,
                        contentDescription = "Update Available",
                        tint = if (isForced) AmberConnecting else CyanPrimary,
                        modifier = Modifier.size(30.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Title
                Text(
                    text = "Update Available",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )

                Spacer(modifier = Modifier.height(6.dp))

                // Version text
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = CyanPrimary.copy(alpha = 0.12f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, CyanPrimary.copy(alpha = 0.3f))
                ) {
                    Text(
                        text = "Version ${updateInfo.latestVersion}",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CyanPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (isForced) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = AmberConnecting.copy(alpha = 0.15f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, AmberConnecting.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = AmberConnecting,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "This update is required to continue using the app.",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = AmberConnecting
                            )
                        }
                    }
                } else {
                    Text(
                        text = "A new version of the app is available. Would you like to update now?",
                        fontSize = 13.sp,
                        color = TextSecondary,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }

                // Download Progress / Status section
                when (downloadState) {
                    is UpdateDownloadState.Downloading -> {
                        Spacer(modifier = Modifier.height(16.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(CyanPrimary.copy(alpha = 0.08f))
                                .padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Downloading APK update...",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = TextPrimary
                                )
                                if (downloadState.progressPercent >= 0) {
                                    Text(
                                        text = "${downloadState.progressPercent}%",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = CyanPrimary
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            if (downloadState.progressPercent >= 0) {
                                LinearProgressIndicator(
                                    progress = { downloadState.progressPercent / 100f },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .testTag("update_download_progress"),
                                    color = CyanPrimary,
                                    trackColor = DarkBorder
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .testTag("update_download_progress"),
                                    color = CyanPrimary,
                                    trackColor = DarkBorder
                                )
                            }
                        }
                    }

                    is UpdateDownloadState.Downloaded -> {
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(EmeraldConnected.copy(alpha = 0.12f))
                                .padding(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = EmeraldConnected,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Download complete! Tap Install to proceed.",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = EmeraldConnected
                            )
                        }
                    }

                    is UpdateDownloadState.Error -> {
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(CrimsonDisconnected.copy(alpha = 0.12f))
                                .padding(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = CrimsonDisconnected,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = downloadState.message,
                                fontSize = 12.sp,
                                color = CrimsonDisconnected
                            )
                        }
                    }

                    UpdateDownloadState.Idle -> {
                        // No status message needed
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Optional update -> Show "Later" button
                    // FORCED update -> No 'Later' button
                    if (!isForced && downloadState !is UpdateDownloadState.Downloading) {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("update_later_button"),
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, DarkBorder)
                        ) {
                            Text("Later", color = TextSecondary, fontSize = 14.sp)
                        }
                    }

                    // Main Action Button ("Update" / "Downloading..." / "Install" / "Retry")
                    Button(
                        onClick = {
                            when (downloadState) {
                                is UpdateDownloadState.Downloaded -> onInstall()
                                is UpdateDownloadState.Downloading -> { /* in progress */ }
                                else -> onUpdateNow()
                            }
                        },
                        enabled = downloadState !is UpdateDownloadState.Downloading,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag(
                                if (downloadState is UpdateDownloadState.Downloaded) "update_install_button"
                                else "update_now_button"
                            ),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = when (downloadState) {
                                is UpdateDownloadState.Downloaded -> EmeraldConnected
                                is UpdateDownloadState.Error -> CrimsonDisconnected
                                else -> CyanPrimary
                            },
                            disabledContainerColor = DarkSurfaceVariant
                        )
                    ) {
                        when (downloadState) {
                            is UpdateDownloadState.Downloading -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = CyanPrimary,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Downloading...", color = TextMuted, fontSize = 14.sp)
                            }
                            is UpdateDownloadState.Downloaded -> {
                                Text("Install", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                            }
                            is UpdateDownloadState.Error -> {
                                Text("Retry", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                            }
                            UpdateDownloadState.Idle -> {
                                Text("Update", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
