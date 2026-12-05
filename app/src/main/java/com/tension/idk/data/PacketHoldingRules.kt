package com.tension.idk.data

/**
 * Rules defining which network packets are selectively held.
 * Permanently hardcoded to intercept and hold HTTP and HTTPS traffic on outbound flows.
 */
data class PacketHoldingRules(
    val holdOutbound: Boolean = true,
    val holdHttp: Boolean = true,
    val holdHttps: Boolean = true,
    val holdUdp: Boolean = true
) {
    /**
     * Evaluates whether a given packet should be held.
     * Intercepts HTTP (80, 8080), HTTPS (443, 8443), and UDP packets.
     */
    fun shouldHoldPacket(
        direction: TrafficDirection,
        protocol: NetworkProtocol,
        srcPort: Int,
        destPort: Int
    ): Boolean {
        val isHttp = destPort == 80 || srcPort == 80 || destPort == 8080 || srcPort == 8080
        val isHttps = destPort == 443 || srcPort == 443 || destPort == 8443 || srcPort == 8443
        val isUdp = protocol == NetworkProtocol.UDP
        return (holdHttp && isHttp) || (holdHttps && isHttps) || (holdUdp && isUdp)
    }
}

/**
 * Data structure representing a packet currently being held in memory waiting for release.
 */
data class HeldPacket(
    val id: String = java.util.UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val direction: TrafficDirection,
    val protocol: NetworkProtocol,
    val sourceIp: String,
    val sourcePort: Int,
    val sourceIpBytes: ByteArray,
    val destIp: String,
    val destPort: Int,
    val destIpBytes: ByteArray,
    val rawPayload: ByteArray,
    val packetType: String
)
