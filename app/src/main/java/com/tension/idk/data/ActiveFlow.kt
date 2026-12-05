package com.tension.idk.data

/**
 * Tracks an active network connection (flow) passing through the local virtual tunnel.
 */
data class ActiveFlow(
    val flowKey: String, // e.g. TCP:10.1.1.1:48123->93.184.216.34:443
    val protocol: NetworkProtocol,
    val sourceIp: String,
    val sourcePort: Int,
    val destIp: String,
    val destPort: Int,
    val startTimeMs: Long = System.currentTimeMillis(),
    var lastActiveTimeMs: Long = System.currentTimeMillis(),
    var bytesSent: Long = 0,
    var bytesReceived: Long = 0,
    var packetCount: Int = 0
)
