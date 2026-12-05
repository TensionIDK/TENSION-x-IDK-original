package com.tension.idk.data

import java.net.InetAddress
import java.nio.ByteBuffer

/**
 * Low-level packet parsing and IP/UDP/TCP header manipulation utilities for raw TUN packets.
 */
object PacketUtils {

    data class ParsedPacket(
        val version: Int,
        val protocol: NetworkProtocol,
        val sourceIp: String,
        val destIp: String,
        val sourceIpBytes: ByteArray,
        val destIpBytes: ByteArray,
        val sourcePort: Int,
        val destPort: Int,
        val ipHeaderLenBytes: Int,
        val totalLength: Int,
        val payloadOffset: Int,
        val payloadLength: Int,
        val tcpFlags: Int = 0
    )

    fun parsePacket(buffer: ByteBuffer, length: Int): ParsedPacket? {
        if (length < 20) return null // Minimum IPv4 header length

        val startPos = buffer.position()
        val versionAndIhl = buffer.get(startPos).toInt() and 0xFF
        val version = versionAndIhl ushr 4
        if (version != 4) return null // Only IPv4 supported in this simple engine

        val ihl = versionAndIhl and 0x0F
        val ipHeaderLenBytes = ihl * 4
        if (length < ipHeaderLenBytes) return null

        val totalLength = buffer.getShort(startPos + 2).toInt() and 0xFFFF
        val protocolCode = buffer.get(startPos + 9).toInt() and 0xFF
        val protocol = NetworkProtocol.fromCode(protocolCode)

        val srcIpBytes = ByteArray(4)
        val dstIpBytes = ByteArray(4)
        buffer.position(startPos + 12)
        buffer.get(srcIpBytes)
        buffer.get(dstIpBytes)

        val srcIpStr = InetAddress.getByAddress(srcIpBytes).hostAddress ?: "0.0.0.0"
        val dstIpStr = InetAddress.getByAddress(dstIpBytes).hostAddress ?: "0.0.0.0"

        var srcPort = 0
        var dstPort = 0
        var payloadOffset = startPos + ipHeaderLenBytes
        var tcpFlags = 0

        when (protocol) {
            NetworkProtocol.UDP -> {
                if (length < ipHeaderLenBytes + 8) return null
                srcPort = buffer.getShort(startPos + ipHeaderLenBytes).toInt() and 0xFFFF
                dstPort = buffer.getShort(startPos + ipHeaderLenBytes + 2).toInt() and 0xFFFF
                payloadOffset += 8
            }
            NetworkProtocol.TCP -> {
                if (length < ipHeaderLenBytes + 20) return null
                srcPort = buffer.getShort(startPos + ipHeaderLenBytes).toInt() and 0xFFFF
                dstPort = buffer.getShort(startPos + ipHeaderLenBytes + 2).toInt() and 0xFFFF
                tcpFlags = buffer.get(startPos + ipHeaderLenBytes + 13).toInt() and 0xFF
                val tcpDataOffset = (buffer.get(startPos + ipHeaderLenBytes + 12).toInt() ushr 4) * 4
                payloadOffset += tcpDataOffset
            }
            else -> {
                // ICMP or other
            }
        }

        val payloadLength = (totalLength - (payloadOffset - startPos)).coerceAtLeast(0)

        return ParsedPacket(
            version = version,
            protocol = protocol,
            sourceIp = srcIpStr,
            destIp = dstIpStr,
            sourceIpBytes = srcIpBytes,
            destIpBytes = dstIpBytes,
            sourcePort = srcPort,
            destPort = dstPort,
            ipHeaderLenBytes = ipHeaderLenBytes,
            totalLength = totalLength,
            payloadOffset = payloadOffset,
            payloadLength = payloadLength,
            tcpFlags = tcpFlags
        )
    }

    /**
     * Constructs a response IPv4 + UDP packet to write back into the TUN interface for the selected app.
     */
    fun createUdpPacket(
        srcIp: ByteArray,
        srcPort: Int,
        dstIp: ByteArray,
        dstPort: Int,
        payload: ByteArray
    ): ByteArray {
        val ipHeaderLen = 20
        val udpHeaderLen = 8
        val totalLen = ipHeaderLen + udpHeaderLen + payload.size

        val buffer = ByteBuffer.allocate(totalLen)

        // --- IPv4 Header ---
        buffer.put(0, (0x45).toByte()) // Version 4, IHL 5 (20 bytes)
        buffer.put(1, 0.toByte()) // TOS
        buffer.putShort(2, totalLen.toShort()) // Total length
        buffer.putShort(4, (Math.random() * 65535).toInt().toShort()) // ID
        buffer.putShort(6, 0.toShort()) // Flags & Fragment Offset
        buffer.put(8, 64.toByte()) // TTL
        buffer.put(9, NetworkProtocol.UDP.code.toByte()) // Protocol
        buffer.putShort(10, 0.toShort()) // Checksum placeholder
        buffer.position(12)
        buffer.put(srcIp)
        buffer.put(dstIp)

        // Compute IP Header Checksum
        val ipChecksum = computeChecksum(buffer.array(), 0, ipHeaderLen)
        buffer.putShort(10, ipChecksum)

        // --- UDP Header ---
        buffer.position(ipHeaderLen)
        buffer.putShort(srcPort.toShort())
        buffer.putShort(dstPort.toShort())
        buffer.putShort((udpHeaderLen + payload.size).toShort())
        buffer.putShort(0.toShort()) // UDP checksum optional or 0

        // --- Payload ---
        buffer.put(payload)

        return buffer.array()
    }

    /**
     * Internet Checksum algorithm (RFC 1071)
     */
    fun computeChecksum(data: ByteArray, offset: Int, length: Int): Short {
        var sum = 0L
        var i = offset
        var left = length

        while (left > 1) {
            val word = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            sum += word.toLong()
            i += 2
            left -= 2
        }

        if (left > 0) {
            val word = (data[i].toInt() and 0xFF) shl 8
            sum += word.toLong()
        }

        while ((sum ushr 16) > 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }

        return (sum.inv() and 0xFFFF).toShort()
    }
}
