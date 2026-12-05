package com.tension.idk.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tension.idk.ui.theme.CyanPrimary
import com.tension.idk.ui.theme.DarkBorder
import com.tension.idk.ui.theme.DarkSurface
import com.tension.idk.ui.theme.DarkSurfaceVariant
import com.tension.idk.ui.theme.EmeraldConnected
import com.tension.idk.ui.theme.TextMuted
import com.tension.idk.ui.theme.TextPrimary
import com.tension.idk.ui.theme.TextSecondary

@Composable
fun ArchitectureExplanationScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(scrollState)
            .padding(16.dp)
    ) {

        // Header with Back
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = TextPrimary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column {
                Text(
                    text = "Tunnel Data Flow Architecture",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
                Text(
                    text = "5-stage component separation & packet lifecycle",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Visual Flow Banner
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            border = androidx.compose.foundation.BorderStroke(1.dp, CyanPrimary.copy(alpha = 0.5f))
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "TRAFFIC FLOW DIAGRAM",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = CyanPrimary,
                    letterSpacing = 1.sp
                )
                Spacer(modifier = Modifier.height(12.dp))

                DiagramBox(
                    stepNum = "1",
                    title = "Selected Application",
                    subtitle = "Generates outbound socket traffic (HTTP/UDP/TCP)",
                    icon = Icons.Default.Apps,
                    color = CyanPrimary
                )

                FlowConnector()

                DiagramBox(
                    stepNum = "2",
                    title = "Android VpnService Split-Routing",
                    subtitle = "VpnService.Builder.addAllowedApplication(pkg) intercepts target UID exclusively",
                    icon = Icons.Default.FilterAlt,
                    color = EmeraldConnected
                )

                FlowConnector()

                DiagramBox(
                    stepNum = "3",
                    title = "Local Virtual TUN Interface",
                    subtitle = "ParcelFileDescriptor (/dev/tun) yields raw IPv4 byte stream",
                    icon = Icons.Default.Router,
                    color = CyanPrimary
                )

                FlowConnector()

                DiagramBox(
                    stepNum = "4",
                    title = "Traffic Engine & Socket Protection",
                    subtitle = "TunTrafficEngine calls vpnService.protect(socket) to bypass TUN loopback",
                    icon = Icons.Default.Shield,
                    color = EmeraldConnected
                )

                FlowConnector()

                DiagramBox(
                    stepNum = "5",
                    title = "Internet Forwarding & Loopback Return",
                    subtitle = "Protected socket exchanges internet data and writes response back to TUN",
                    icon = Icons.Default.CloudSync,
                    color = CyanPrimary
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Detailed Component Explanations
        Text(
            text = "Component Breakdown & Implementation Details",
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        ComponentDetailCard(
            step = "Component 1: App Selection",
            icon = Icons.Default.Apps,
            description = "Selected target package is queried via Android PackageManager and persisted in AppSelectionRepository. Only this designated app's traffic will enter the VPN tunnel.",
            codeSnippet = "builder.addAllowedApplication(targetPackageName)"
        )

        Spacer(modifier = Modifier.height(12.dp))

        ComponentDetailCard(
            step = "Component 2: Virtual VPN Interface",
            icon = Icons.Default.Router,
            description = "Android VpnService establishes a local TUN interface with private IP (10.1.1.1/32). OS kernel routes matching UID packets directly to our ParcelFileDescriptor while all unselected apps bypass completely.",
            codeSnippet = "val pfd = builder.addAddress(\"10.1.1.1\", 32).establish()"
        )

        Spacer(modifier = Modifier.height(12.dp))

        ComponentDetailCard(
            step = "Component 3: Traffic Interception & Routing",
            icon = Icons.Default.FilterAlt,
            description = "TunTrafficEngine continuously reads raw IPv4 byte arrays from FileInputStream(pfd.fileDescriptor). It parses IP headers, extracts protocol type (TCP/UDP/ICMP), ports, and payload offset.",
            codeSnippet = "val parsed = PacketUtils.parsePacket(byteBuffer, length)"
        )

        Spacer(modifier = Modifier.height(12.dp))

        ComponentDetailCard(
            step = "Component 4: Internet Forwarding & Socket Protection",
            icon = Icons.Default.Shield,
            description = "To prevent infinite tunnel looping, outgoing sockets generated by our engine call vpnService.protect(socket). This binds sockets directly to the device's real Wi-Fi/Cellular interface.",
            codeSnippet = "vpnService.protect(socket) // Bypasses TUN loopback!"
        )

        Spacer(modifier = Modifier.height(12.dp))

        ComponentDetailCard(
            step = "Component 5: Returning Traffic to Selected App",
            icon = Icons.Default.CloudSync,
            description = "When remote servers respond over protected sockets, TunTrafficEngine constructs valid IPv4 response packets with reversed source/dest IPs & recalculated checksums, writing bytes directly to FileOutputStream(pfd.fileDescriptor).",
            codeSnippet = "outputStream.write(returnIpPacket) // Delivers directly to App"
        )
    }
}

@Composable
fun DiagramBox(
    stepNum: String,
    title: String,
    subtitle: String,
    icon: ImageVector,
    color: androidx.compose.ui.graphics.Color
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp)),
        color = DarkSurfaceVariant,
        border = androidx.compose.foundation.BorderStroke(1.dp, color.copy(alpha = 0.6f))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stepNum,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = color
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Text(text = subtitle, fontSize = 11.sp, color = TextSecondary)
            }

            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
fun FlowConnector() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(2.dp)
                .height(16.dp)
                .background(CyanPrimary.copy(alpha = 0.5f))
        )
    }
}

@Composable
fun ComponentDetailCard(
    step: String,
    icon: ImageVector,
    description: String,
    codeSnippet: String
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        border = androidx.compose.foundation.BorderStroke(1.dp, DarkBorder)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = icon, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = step, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(text = description, fontSize = 12.sp, color = TextSecondary, lineHeight = 17.sp)

            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = DarkSurfaceVariant,
                border = androidx.compose.foundation.BorderStroke(1.dp, DarkBorder)
            ) {
                Text(
                    text = codeSnippet,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = CyanPrimary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}
