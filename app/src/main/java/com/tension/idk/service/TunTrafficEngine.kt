package com.tension.idk.service

import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import com.tension.idk.data.HeldPacket
import com.tension.idk.data.NetworkProtocol
import com.tension.idk.data.PacketLog
import com.tension.idk.data.PacketUtils
import com.tension.idk.data.RoutingStatus
import com.tension.idk.data.TrafficDirection
import com.tension.idk.data.TunnelStatsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Transparent Network Forwarding & Selective Packet Holding Engine.
 *
 * MODES:
 * - Transparent Pass-Through: Traffic that does NOT match selected holding rules (HTTP/HTTPS) passes
 *   transparently to and from the internet.
 * - Selective Holding: Matching packets (HTTP / HTTPS) are intercepted and stored in a background HOLD queue
 *   until released by user action.
 */
class TunTrafficEngine(
    private val vpnService: VpnService,
    private val tunnelPfd: ParcelFileDescriptor
) {

    private val TAG = "TunTrafficEngine"
    private val engineScope = CoroutineScope(Dispatchers.IO + Job())
    private val socketDispatcher = Executors.newCachedThreadPool().asCoroutineDispatcher()

    @Volatile
    private var isRunning = false

    // Queue holding background packets waiting for release
    private val heldPacketsQueue = Collections.synchronizedList(mutableListOf<HeldPacket>())

    // Session tables for bi-directional connection tracking
    private val udpSessions = ConcurrentHashMap<String, UdpSession>()
    private val tcpSessions = ConcurrentHashMap<String, TcpSession>()

    private var outputStreamRef: FileOutputStream? = null

    class UdpSession(
        val key: String,
        val sourceIp: String,
        val sourcePort: Int,
        val sourceIpBytes: ByteArray,
        val destIp: String,
        val destPort: Int,
        val destIpBytes: ByteArray,
        val socket: DatagramSocket,
        val packetType: String,
        @Volatile var lastActiveMs: Long = System.currentTimeMillis()
    )

    class TcpSession(
        val key: String,
        val sourceIp: String,
        val sourcePort: Int,
        val destIp: String,
        val destPort: Int,
        val socket: Socket,
        val packetType: String,
        @Volatile var lastActiveMs: Long = System.currentTimeMillis()
    )

    fun start() {
        if (isRunning) return
        isRunning = true
        Log.i(TAG, "Starting Transparent Network & Selective Packet Holding Engine...")

        engineScope.launch(Dispatchers.IO) {
            runPacketReadLoop()
        }

        engineScope.launch(Dispatchers.IO) {
            runSessionCleanupLoop()
        }
    }

    fun stop() {
        Log.i(TAG, "Stopping Engine...")
        isRunning = false

        // Release all background held packets safely
        releaseHeldPackets()

        engineScope.cancel()

        udpSessions.values.forEach { session ->
            try { session.socket.close() } catch (e: Exception) { /* ignore */ }
        }
        udpSessions.clear()

        tcpSessions.values.forEach { session ->
            try { session.socket.close() } catch (e: Exception) { /* ignore */ }
        }
        tcpSessions.clear()
    }

    /**
     * Releases all background held packets in memory queue.
     */
    fun releaseHeldPackets() {
        val toRelease: List<HeldPacket>
        synchronized(heldPacketsQueue) {
            if (heldPacketsQueue.isEmpty()) return
            toRelease = ArrayList(heldPacketsQueue)
            heldPacketsQueue.clear()
        }

        Log.i(TAG, "Releasing ${toRelease.size} held packets...")

        val os = outputStreamRef
        engineScope.launch(socketDispatcher) {
            for (held in toRelease) {
                try {
                    if (held.direction == TrafficDirection.OUTBOUND) {
                        executeOutboundForward(
                            protocol = held.protocol,
                            sourceIp = held.sourceIp,
                            sourcePort = held.sourcePort,
                            sourceIpBytes = held.sourceIpBytes,
                            destIp = held.destIp,
                            destPort = held.destPort,
                            destIpBytes = held.destIpBytes,
                            payload = held.rawPayload,
                            pktType = held.packetType,
                            outputStream = os
                        )
                    } else if (held.direction == TrafficDirection.INBOUND && os != null) {
                        synchronized(os) {
                            os.write(held.rawPayload)
                            os.flush()
                        }
                        TunnelStatsRepository.onPacketDeliveredToApp()
                    }

                    TunnelStatsRepository.recordPacket(
                        protocol = held.protocol,
                        sourceIp = held.sourceIp,
                        sourcePort = held.sourcePort,
                        destIp = held.destIp,
                        destPort = held.destPort,
                        payloadSize = held.rawPayload.size,
                        direction = held.direction,
                        routingStatus = RoutingStatus.RELEASED,
                        packetType = held.packetType,
                        networkInterface = if (held.direction == TrafficDirection.OUTBOUND) "tun0 -> Default Net" else "Default Net -> tun0",
                        summary = "Held Packet RELEASED & Forwarded"
                    )

                } catch (e: Exception) {
                    Log.w(TAG, "Error releasing held packet: ${e.message}")
                    TunnelStatsRepository.onPacketError()
                }
            }

            TunnelStatsRepository.onPacketsReleased(toRelease.size)
        }
    }

    private fun runPacketReadLoop() {
        val inputStream = FileInputStream(tunnelPfd.fileDescriptor)
        val outputStream = FileOutputStream(tunnelPfd.fileDescriptor)
        outputStreamRef = outputStream

        val buffer = ByteArray(32767)
        val byteBuffer = ByteBuffer.wrap(buffer)

        while (isRunning && engineScope.isActive) {
            try {
                val length = inputStream.read(buffer)
                if (length <= 0) {
                    Thread.sleep(5)
                    continue
                }

                byteBuffer.clear()
                val parsed = PacketUtils.parsePacket(byteBuffer, length)
                if (parsed == null) {
                    TunnelStatsRepository.onPacketDropped()
                    continue
                }

                TunnelStatsRepository.onPacketFromApp(parsed.protocol)
                val pktType = identifyPacketType(parsed.protocol, parsed.destPort, parsed.sourcePort)

                val isFreezeActive = TunnelStatsRepository.isFreezeHolding.value
                val rules = TunnelStatsRepository.holdingRules.value
                val shouldHold = isFreezeActive && rules.shouldHoldPacket(
                    direction = TrafficDirection.OUTBOUND,
                    protocol = parsed.protocol,
                    srcPort = parsed.sourcePort,
                    destPort = parsed.destPort
                )

                if (shouldHold) {
                    val payload = ByteArray(parsed.payloadLength)
                    if (parsed.payloadLength > 0) {
                        System.arraycopy(buffer, parsed.payloadOffset, payload, 0, parsed.payloadLength)
                    }

                    val incomingHeldPacket = HeldPacket(
                        direction = TrafficDirection.OUTBOUND,
                        protocol = parsed.protocol,
                        sourceIp = parsed.sourceIp,
                        sourcePort = parsed.sourcePort,
                        sourceIpBytes = parsed.sourceIpBytes,
                        destIp = parsed.destIp,
                        destPort = parsed.destPort,
                        destIpBytes = parsed.destIpBytes,
                        rawPayload = payload,
                        packetType = pktType
                    )

                    heldPacketsQueue.add(incomingHeldPacket)
                    TunnelStatsRepository.onPacketHeld(TrafficDirection.OUTBOUND)
                    TunnelStatsRepository.recordPacket(
                        protocol = parsed.protocol,
                        sourceIp = parsed.sourceIp,
                        sourcePort = parsed.sourcePort,
                        destIp = parsed.destIp,
                        destPort = parsed.destPort,
                        payloadSize = length,
                        direction = TrafficDirection.OUTBOUND,
                        routingStatus = RoutingStatus.HELD,
                        packetType = pktType,
                        networkInterface = "tun0 (HELD Queue)",
                        summary = "OUTBOUND $pktType HELD by user rule"
                    )
                } else {
                    // PASS THROUGH NON-MATCHING PACKET
                    TunnelStatsRepository.onPacketPassed()

                    TunnelStatsRepository.recordPacket(
                        protocol = parsed.protocol,
                        sourceIp = parsed.sourceIp,
                        sourcePort = parsed.sourcePort,
                        destIp = parsed.destIp,
                        destPort = parsed.destPort,
                        payloadSize = length,
                        direction = TrafficDirection.OUTBOUND,
                        routingStatus = RoutingStatus.FORWARDED,
                        packetType = pktType,
                        networkInterface = "tun0 -> Default Net",
                        summary = "App -> Tunnel ($pktType PASS THROUGH)"
                    )

                    val payload = ByteArray(parsed.payloadLength)
                    if (parsed.payloadLength > 0) {
                        System.arraycopy(buffer, parsed.payloadOffset, payload, 0, parsed.payloadLength)
                    }

                    executeOutboundForward(
                        protocol = parsed.protocol,
                        sourceIp = parsed.sourceIp,
                        sourcePort = parsed.sourcePort,
                        sourceIpBytes = parsed.sourceIpBytes,
                        destIp = parsed.destIp,
                        destPort = parsed.destPort,
                        destIpBytes = parsed.destIpBytes,
                        payload = payload,
                        pktType = pktType,
                        outputStream = outputStream
                    )
                }

            } catch (e: Exception) {
                if (isRunning) {
                    Log.e(TAG, "Error reading TUN interface: ${e.message}")
                    TunnelStatsRepository.onPacketError()
                }
            }
        }
    }

    private fun executeOutboundForward(
        protocol: NetworkProtocol,
        sourceIp: String,
        sourcePort: Int,
        sourceIpBytes: ByteArray,
        destIp: String,
        destPort: Int,
        destIpBytes: ByteArray,
        payload: ByteArray,
        pktType: String,
        outputStream: FileOutputStream?
    ) {
        when (protocol) {
            NetworkProtocol.UDP -> {
                handleUdpOutbound(
                    sourceIp = sourceIp,
                    sourcePort = sourcePort,
                    sourceIpBytes = sourceIpBytes,
                    destIp = destIp,
                    destPort = destPort,
                    destIpBytes = destIpBytes,
                    payload = payload,
                    pktType = pktType,
                    outputStream = outputStream
                )
            }
            NetworkProtocol.TCP -> {
                handleTcpOutbound(
                    sourceIp = sourceIp,
                    sourcePort = sourcePort,
                    destIp = destIp,
                    destPort = destPort,
                    payload = payload,
                    pktType = pktType,
                    outputStream = outputStream
                )
            }
            NetworkProtocol.ICMP -> {
                TunnelStatsRepository.onPacketForwarded()
            }
            else -> {
                TunnelStatsRepository.onPacketDropped()
            }
        }
    }

    private fun handleUdpOutbound(
        sourceIp: String,
        sourcePort: Int,
        sourceIpBytes: ByteArray,
        destIp: String,
        destPort: Int,
        destIpBytes: ByteArray,
        payload: ByteArray,
        pktType: String,
        outputStream: FileOutputStream?
    ) {
        engineScope.launch(socketDispatcher) {
            val sessionKey = "$sourceIp:$sourcePort->$destIp:$destPort"
            try {
                var session = udpSessions[sessionKey]
                if (session == null || session.socket.isClosed) {
                    val socket = DatagramSocket()
                    socket.soTimeout = 3000

                    if (!vpnService.protect(socket)) {
                        Log.e(TAG, "Failed to protect UDP socket for $sessionKey")
                        TunnelStatsRepository.onPacketError()
                        return@launch
                    }

                    session = UdpSession(
                        key = sessionKey,
                        sourceIp = sourceIp,
                        sourcePort = sourcePort,
                        sourceIpBytes = sourceIpBytes,
                        destIp = destIp,
                        destPort = destPort,
                        destIpBytes = destIpBytes,
                        socket = socket,
                        packetType = pktType
                    )
                    udpSessions[sessionKey] = session

                    startUdpReceiverJob(session, outputStream)
                }

                session.lastActiveMs = System.currentTimeMillis()

                if (payload.isNotEmpty()) {
                    val destAddr = InetAddress.getByName(destIp)
                    val outDatagram = DatagramPacket(payload, payload.size, destAddr, destPort)
                    session.socket.send(outDatagram)
                    TunnelStatsRepository.onPacketForwarded()
                }

            } catch (e: Exception) {
                Log.w(TAG, "UDP Forwarding Error ($sessionKey): ${e.message}")
                TunnelStatsRepository.onPacketError()
            }
        }
    }

    private fun startUdpReceiverJob(session: UdpSession, outputStream: FileOutputStream?) {
        engineScope.launch(socketDispatcher) {
            val recvBuf = ByteArray(65535)
            val inDatagram = DatagramPacket(recvBuf, recvBuf.size)

            while (isRunning && engineScope.isActive && !session.socket.isClosed) {
                try {
                    session.socket.receive(inDatagram)
                    val recvLen = inDatagram.length
                    if (recvLen > 0) {
                        session.lastActiveMs = System.currentTimeMillis()
                        val responseBytes = ByteArray(recvLen)
                        System.arraycopy(recvBuf, 0, responseBytes, 0, recvLen)

                        TunnelStatsRepository.onPacketFromInternet()

                        val rules = TunnelStatsRepository.holdingRules.value
                        val shouldHold = rules.shouldHoldPacket(
                            direction = TrafficDirection.INBOUND,
                            protocol = NetworkProtocol.UDP,
                            srcPort = session.destPort,
                            destPort = session.sourcePort
                        )

                        val returnIpPacket = PacketUtils.createUdpPacket(
                            srcIp = session.destIpBytes,
                            srcPort = session.destPort,
                            dstIp = session.sourceIpBytes,
                            dstPort = session.sourcePort,
                            payload = responseBytes
                        )

                        if (shouldHold) {
                            val held = HeldPacket(
                                direction = TrafficDirection.INBOUND,
                                protocol = NetworkProtocol.UDP,
                                sourceIp = session.destIp,
                                sourcePort = session.destPort,
                                sourceIpBytes = session.destIpBytes,
                                destIp = session.sourceIp,
                                destPort = session.sourcePort,
                                destIpBytes = session.sourceIpBytes,
                                rawPayload = returnIpPacket,
                                packetType = session.packetType
                            )
                            heldPacketsQueue.add(held)

                            TunnelStatsRepository.onPacketHeld(TrafficDirection.INBOUND)
                            TunnelStatsRepository.recordPacket(
                                protocol = NetworkProtocol.UDP,
                                sourceIp = session.destIp,
                                sourcePort = session.destPort,
                                destIp = session.sourceIp,
                                destPort = session.sourcePort,
                                payloadSize = returnIpPacket.size,
                                direction = TrafficDirection.INBOUND,
                                routingStatus = RoutingStatus.HELD,
                                packetType = session.packetType,
                                networkInterface = "Default Net (HELD Queue)",
                                summary = "INBOUND ${session.packetType} HELD by user rule"
                            )
                        } else if (outputStream != null) {
                            synchronized(outputStream) {
                                outputStream.write(returnIpPacket)
                                outputStream.flush()
                            }

                            TunnelStatsRepository.onPacketPassed()
                            TunnelStatsRepository.onPacketDeliveredToApp()

                            TunnelStatsRepository.recordPacket(
                                protocol = NetworkProtocol.UDP,
                                sourceIp = session.destIp,
                                sourcePort = session.destPort,
                                destIp = session.sourceIp,
                                destPort = session.sourcePort,
                                payloadSize = returnIpPacket.size,
                                direction = TrafficDirection.INBOUND,
                                routingStatus = RoutingStatus.FORWARDED,
                                packetType = session.packetType,
                                networkInterface = "Default Net -> tun0",
                                summary = "Internet -> App (${session.packetType} PASS THROUGH)"
                            )
                        }
                    }
                } catch (e: SocketTimeoutException) {
                    if (System.currentTimeMillis() - session.lastActiveMs > 15000) {
                        break
                    }
                } catch (e: Exception) {
                    if (isRunning && !session.socket.isClosed) {
                        TunnelStatsRepository.onPacketError()
                    }
                    break
                }
            }

            try { session.socket.close() } catch (e: Exception) { /* ignore */ }
            udpSessions.remove(session.key)
        }
    }

    private fun handleTcpOutbound(
        sourceIp: String,
        sourcePort: Int,
        destIp: String,
        destPort: Int,
        payload: ByteArray,
        pktType: String,
        outputStream: FileOutputStream?
    ) {
        engineScope.launch(socketDispatcher) {
            val sessionKey = "$sourceIp:$sourcePort->$destIp:$destPort"
            try {
                if (payload.isNotEmpty()) {
                    var session = tcpSessions[sessionKey]
                    if (session == null || session.socket.isClosed || !session.socket.isConnected) {
                        val socket = Socket()
                        vpnService.protect(socket)
                        socket.soTimeout = 5000
                        socket.connect(InetSocketAddress(destIp, destPort), 3000)

                        session = TcpSession(
                            key = sessionKey,
                            sourceIp = sourceIp,
                            sourcePort = sourcePort,
                            destIp = destIp,
                            destPort = destPort,
                            socket = socket,
                            packetType = pktType
                        )
                        tcpSessions[sessionKey] = session

                        startTcpReceiverJob(session, outputStream)
                    }

                    session.lastActiveMs = System.currentTimeMillis()
                    session.socket.getOutputStream().write(payload)
                    session.socket.getOutputStream().flush()

                    TunnelStatsRepository.onPacketForwarded()
                }
            } catch (e: Exception) {
                Log.w(TAG, "TCP Error ($sessionKey): ${e.message}")
                TunnelStatsRepository.onPacketError()
            }
        }
    }

    private fun startTcpReceiverJob(
        session: TcpSession,
        outputStream: FileOutputStream?
    ) {
        engineScope.launch(socketDispatcher) {
            val recvBuf = ByteArray(8192)
            val inputStream = session.socket.getInputStream()

            while (isRunning && engineScope.isActive && !session.socket.isClosed) {
                try {
                    val readLen = inputStream.read(recvBuf)
                    if (readLen > 0) {
                        session.lastActiveMs = System.currentTimeMillis()
                        TunnelStatsRepository.onPacketFromInternet()

                        val rules = TunnelStatsRepository.holdingRules.value
                        val shouldHold = rules.shouldHoldPacket(
                            direction = TrafficDirection.INBOUND,
                            protocol = NetworkProtocol.TCP,
                            srcPort = session.destPort,
                            destPort = session.sourcePort
                        )

                        if (shouldHold) {
                            val payload = ByteArray(readLen)
                            System.arraycopy(recvBuf, 0, payload, 0, readLen)

                            val held = HeldPacket(
                                direction = TrafficDirection.INBOUND,
                                protocol = NetworkProtocol.TCP,
                                sourceIp = session.destIp,
                                sourcePort = session.destPort,
                                sourceIpBytes = ByteArray(4),
                                destIp = session.sourceIp,
                                destPort = session.sourcePort,
                                destIpBytes = ByteArray(4),
                                rawPayload = payload,
                                packetType = session.packetType
                            )
                            heldPacketsQueue.add(held)

                            TunnelStatsRepository.onPacketHeld(TrafficDirection.INBOUND)
                            TunnelStatsRepository.recordPacket(
                                protocol = NetworkProtocol.TCP,
                                sourceIp = session.destIp,
                                sourcePort = session.destPort,
                                destIp = session.sourceIp,
                                destPort = session.sourcePort,
                                payloadSize = readLen,
                                direction = TrafficDirection.INBOUND,
                                routingStatus = RoutingStatus.HELD,
                                packetType = session.packetType,
                                networkInterface = "Default Net (HELD Queue)",
                                summary = "INBOUND ${session.packetType} HELD by user rule"
                            )
                        } else {
                            TunnelStatsRepository.onPacketPassed()
                            TunnelStatsRepository.onPacketDeliveredToApp()

                            TunnelStatsRepository.recordPacket(
                                protocol = NetworkProtocol.TCP,
                                sourceIp = session.destIp,
                                sourcePort = session.destPort,
                                destIp = session.sourceIp,
                                destPort = session.sourcePort,
                                payloadSize = readLen,
                                direction = TrafficDirection.INBOUND,
                                routingStatus = RoutingStatus.FORWARDED,
                                packetType = session.packetType,
                                networkInterface = "Default Net -> tun0",
                                summary = "Internet -> App (${session.packetType} PASS THROUGH)"
                            )
                        }
                    } else if (readLen == -1) {
                        break
                    }
                } catch (e: SocketTimeoutException) {
                    if (System.currentTimeMillis() - session.lastActiveMs > 30000) {
                        break
                    }
                } catch (e: Exception) {
                    break
                }
            }

            try { session.socket.close() } catch (e: Exception) { /* ignore */ }
            tcpSessions.remove(session.key)
        }
    }

    private fun runSessionCleanupLoop() {
        while (isRunning && engineScope.isActive) {
            try {
                Thread.sleep(10000)
                val cutoff = System.currentTimeMillis() - 20000

                udpSessions.entries.removeIf { (_, session) ->
                    if (session.lastActiveMs < cutoff) {
                        try { session.socket.close() } catch (e: Exception) { /* ignore */ }
                        true
                    } else false
                }

                tcpSessions.entries.removeIf { (_, session) ->
                    if (session.lastActiveMs < cutoff) {
                        try { session.socket.close() } catch (e: Exception) { /* ignore */ }
                        true
                    } else false
                }
            } catch (e: Exception) {
                /* ignore */
            }
        }
    }

    private fun identifyPacketType(protocol: NetworkProtocol, destPort: Int, srcPort: Int): String {
        val port = if (destPort in 1..1024) destPort else srcPort
        return when (protocol) {
            NetworkProtocol.TCP -> when (port) {
                443 -> "HTTPS (TLS)"
                80 -> "HTTP"
                22 -> "SSH"
                21 -> "FTP"
                else -> "TCP Data"
            }
            NetworkProtocol.UDP -> when (port) {
                443 -> "QUIC / UDP"
                53 -> "DNS (UDP/53)"
                123 -> "NTP"
                1900, 5353 -> "mDNS / SSDP"
                else -> "UDP Datagram"
            }
            NetworkProtocol.ICMP -> "ICMP Echo Ping"
            else -> "Raw IP Data"
        }
    }
}
