package com.tension.idk.data

/**
 * Direction of traffic relative to the selected app.
 */
enum class TrafficDirection {
    OUTBOUND, // Selected App -> Virtual Tunnel -> Internet
    INBOUND   // Internet -> Virtual Tunnel -> Selected App
}

/**
 * Protocol type for captured IP packets.
 */
enum class NetworkProtocol(val code: Int) {
    ICMP(1),
    TCP(6),
    UDP(17),
    UNKNOWN(0);

    companion object {
        fun fromCode(code: Int): NetworkProtocol = when (code) {
            1 -> ICMP
            6 -> TCP
            17 -> UDP
            else -> UNKNOWN
        }
    }
}

/**
 * Routing status for a network packet.
 */
enum class RoutingStatus {
    FORWARDED,
    HELD,
    RELEASED,
    DROPPED,
    ERROR
}

/**
 * Log entry representing an intercepted network routing event traversing the virtual tunnel.
 * Contains only network metadata — NO sensitive payload contents are collected or stored.
 */
data class PacketLog(
    val id: String = java.util.UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val protocol: NetworkProtocol,
    val sourceIp: String,
    val sourcePort: Int,
    val destinationIp: String,
    val destinationPort: Int,
    val payloadSizeBytes: Int,
    val direction: TrafficDirection,
    val routingStatus: RoutingStatus = RoutingStatus.FORWARDED,
    val packetType: String = "Raw IP Data",
    val networkInterface: String = "tun0 -> Default Net",
    val summary: String = ""
)
