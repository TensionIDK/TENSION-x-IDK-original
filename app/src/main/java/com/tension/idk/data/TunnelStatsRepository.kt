package com.tension.idk.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class TunnelState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class DiagnosticCounters(
    val packetsFromApp: Long = 0,
    val packetsForwarded: Long = 0,
    val packetsFromInternet: Long = 0,
    val packetsDeliveredToApp: Long = 0,
    val packetsDropped: Long = 0,
    val packetsErrors: Long = 0,
    val tcpPacketsCount: Long = 0,
    val udpPacketsCount: Long = 0,
    val lastOutgoingTimeMs: Long = 0,
    val lastIncomingTimeMs: Long = 0,
    // Selective Packet Holding Stats
    val heldPacketCount: Long = 0,
    val passedPacketCount: Long = 0,
    val releasedPacketCount: Long = 0,
    val inboundHeldCount: Long = 0,
    val outboundHeldCount: Long = 0
)

data class TunnelStats(
    val state: TunnelState = TunnelState.DISCONNECTED,
    val selectedAppPackage: String? = null,
    val selectedAppName: String? = null,
    val bytesSentTotal: Long = 0,
    val bytesReceivedTotal: Long = 0,
    val packetsSentTotal: Long = 0,
    val packetsReceivedTotal: Long = 0,
    val uploadSpeedBps: Long = 0,
    val downloadSpeedBps: Long = 0,
    val startTimeMs: Long = 0,
    val activeFlowsCount: Int = 0,
    val errorMessage: String? = null,
    val diagnostics: DiagnosticCounters = DiagnosticCounters()
)

/**
 * Global reactive repository tracking tunnel execution statistics, packet logs, and selective holding rules.
 */
object TunnelStatsRepository {

    private val _stats = MutableStateFlow(TunnelStats())
    val stats: StateFlow<TunnelStats> = _stats.asStateFlow()

    private val _holdingRules = MutableStateFlow(PacketHoldingRules())
    val holdingRules: StateFlow<PacketHoldingRules> = _holdingRules.asStateFlow()

    private val _isFreezeHolding = MutableStateFlow(false)
    val isFreezeHolding: StateFlow<Boolean> = _isFreezeHolding.asStateFlow()

    fun setFreezeHolding(holding: Boolean) {
        _isFreezeHolding.value = holding
    }

    private val _isLoggingEnabled = MutableStateFlow(true)
    val isLoggingEnabled: StateFlow<Boolean> = _isLoggingEnabled.asStateFlow()

    private val _isDebugMode = MutableStateFlow(true)
    val isDebugMode: StateFlow<Boolean> = _isDebugMode.asStateFlow()

    private val _packetLogs = MutableStateFlow<List<PacketLog>>(emptyList())
    val packetLogs: StateFlow<List<PacketLog>> = _packetLogs.asStateFlow()

    private val activeFlowsMap = ConcurrentHashMap<String, ActiveFlow>()

    private val logsBuffer = java.util.Collections.synchronizedList(mutableListOf<PacketLog>())
    private const val MAX_LOGS = 500

    // Atomic diagnostic & holding counters
    private val counterFromApp = AtomicLong(0)
    private val counterForwarded = AtomicLong(0)
    private val counterFromInternet = AtomicLong(0)
    private val counterDeliveredToApp = AtomicLong(0)
    private val counterDropped = AtomicLong(0)
    private val counterErrors = AtomicLong(0)
    private val counterTcp = AtomicLong(0)
    private val counterUdp = AtomicLong(0)

    // Holding stats
    private val counterHeld = AtomicLong(0)
    private val counterPassed = AtomicLong(0)
    private val counterReleased = AtomicLong(0)
    private val counterInboundHeld = AtomicLong(0)
    private val counterOutboundHeld = AtomicLong(0)

    @Volatile private var lastOutTime = 0L
    @Volatile private var lastInTime = 0L

    private var lastSpeedCalcTime = System.currentTimeMillis()
    private var lastBytesSent = 0L
    private var lastBytesReceived = 0L

    fun updateHoldingRules(rules: PacketHoldingRules) {
        _holdingRules.value = rules
    }

    fun setLoggingEnabled(enabled: Boolean) {
        _isLoggingEnabled.value = enabled
    }

    fun setDebugMode(enabled: Boolean) {
        _isDebugMode.value = enabled
    }

    fun setTunnelState(state: TunnelState, error: String? = null) {
        _stats.value = _stats.value.copy(
            state = state,
            errorMessage = error,
            startTimeMs = if (state == TunnelState.CONNECTED) System.currentTimeMillis() else _stats.value.startTimeMs
        )
    }

    fun setSelectedApp(packageName: String?, appName: String?) {
        _stats.value = _stats.value.copy(
            selectedAppPackage = packageName,
            selectedAppName = appName
        )
    }

    // Diagnostic & Holding Counter Helpers
    fun onPacketFromApp(protocol: NetworkProtocol) {
        counterFromApp.incrementAndGet()
        lastOutTime = System.currentTimeMillis()
        if (protocol == NetworkProtocol.TCP) counterTcp.incrementAndGet()
        else if (protocol == NetworkProtocol.UDP) counterUdp.incrementAndGet()
        updateDiagnostics()
    }

    fun onPacketForwarded() {
        counterForwarded.incrementAndGet()
        updateDiagnostics()
    }

    fun onPacketFromInternet() {
        counterFromInternet.incrementAndGet()
        lastInTime = System.currentTimeMillis()
        updateDiagnostics()
    }

    fun onPacketDeliveredToApp() {
        counterDeliveredToApp.incrementAndGet()
        updateDiagnostics()
    }

    fun onPacketDropped() {
        counterDropped.incrementAndGet()
        updateDiagnostics()
    }

    fun onPacketError() {
        counterErrors.incrementAndGet()
        updateDiagnostics()
    }

    // Holding Counters
    fun onPacketHeld(direction: TrafficDirection) {
        counterHeld.incrementAndGet()
        if (direction == TrafficDirection.INBOUND) {
            counterInboundHeld.incrementAndGet()
        } else {
            counterOutboundHeld.incrementAndGet()
        }
        updateDiagnostics()
    }

    fun onPacketPassed() {
        counterPassed.incrementAndGet()
        updateDiagnostics()
    }

    fun onPacketsReleased(count: Int) {
        if (count <= 0) return
        counterHeld.addAndGet((-count).toLong())
        counterReleased.addAndGet(count.toLong())
        updateDiagnostics()
    }

    private fun updateDiagnostics() {
        val currentDiag = DiagnosticCounters(
            packetsFromApp = counterFromApp.get(),
            packetsForwarded = counterForwarded.get(),
            packetsFromInternet = counterFromInternet.get(),
            packetsDeliveredToApp = counterDeliveredToApp.get(),
            packetsDropped = counterDropped.get(),
            packetsErrors = counterErrors.get(),
            tcpPacketsCount = counterTcp.get(),
            udpPacketsCount = counterUdp.get(),
            lastOutgoingTimeMs = lastOutTime,
            lastIncomingTimeMs = lastInTime,
            heldPacketCount = counterHeld.get().coerceAtLeast(0),
            passedPacketCount = counterPassed.get(),
            releasedPacketCount = counterReleased.get(),
            inboundHeldCount = counterInboundHeld.get(),
            outboundHeldCount = counterOutboundHeld.get()
        )
        _stats.value = _stats.value.copy(diagnostics = currentDiag)
    }

    fun recordPacket(
        protocol: NetworkProtocol,
        sourceIp: String,
        sourcePort: Int,
        destIp: String,
        destPort: Int,
        payloadSize: Int,
        direction: TrafficDirection,
        routingStatus: RoutingStatus = RoutingStatus.FORWARDED,
        packetType: String = "Raw IP Data",
        networkInterface: String = "tun0 -> Default Net",
        summary: String = ""
    ) {
        val now = System.currentTimeMillis()

        val current = _stats.value
        val isOutbound = direction == TrafficDirection.OUTBOUND
        val newBytesSent = if (isOutbound) current.bytesSentTotal + payloadSize else current.bytesSentTotal
        val newBytesRecv = if (!isOutbound) current.bytesReceivedTotal + payloadSize else current.bytesReceivedTotal
        val newPktsSent = if (isOutbound) current.packetsSentTotal + 1 else current.packetsSentTotal
        val newPktsRecv = if (!isOutbound) current.packetsReceivedTotal + 1 else current.packetsReceivedTotal

        var uploadSpeed = current.uploadSpeedBps
        var downloadSpeed = current.downloadSpeedBps
        val timeDiff = now - lastSpeedCalcTime
        if (timeDiff >= 1000) {
            val sentDiff = newBytesSent - lastBytesSent
            val recvDiff = newBytesRecv - lastBytesReceived
            uploadSpeed = (sentDiff * 1000 / timeDiff).coerceAtLeast(0)
            downloadSpeed = (recvDiff * 1000 / timeDiff).coerceAtLeast(0)

            lastSpeedCalcTime = now
            lastBytesSent = newBytesSent
            lastBytesReceived = newBytesRecv
        }

        val flowKey = "${protocol.name}:$sourceIp:$sourcePort->$destIp:$destPort"
        val flow = activeFlowsMap.getOrPut(flowKey) {
            ActiveFlow(
                flowKey = flowKey,
                protocol = protocol,
                sourceIp = sourceIp,
                sourcePort = sourcePort,
                destIp = destIp,
                destPort = destPort
            )
        }
        flow.lastActiveTimeMs = now
        flow.packetCount++
        if (isOutbound) flow.bytesSent += payloadSize else flow.bytesReceived += payloadSize

        if (activeFlowsMap.size > 50) {
            val cutoff = now - 60_000
            activeFlowsMap.entries.removeIf { it.value.lastActiveTimeMs < cutoff }
        }

        _stats.value = current.copy(
            bytesSentTotal = newBytesSent,
            bytesReceivedTotal = newBytesRecv,
            packetsSentTotal = newPktsSent,
            packetsReceivedTotal = newPktsRecv,
            uploadSpeedBps = uploadSpeed,
            downloadSpeedBps = downloadSpeed,
            activeFlowsCount = activeFlowsMap.size
        )

        if (_isLoggingEnabled.value) {
            val logEntry = PacketLog(
                protocol = protocol,
                sourceIp = sourceIp,
                sourcePort = sourcePort,
                destinationIp = destIp,
                destinationPort = destPort,
                payloadSizeBytes = payloadSize,
                direction = direction,
                routingStatus = routingStatus,
                packetType = packetType,
                networkInterface = networkInterface,
                summary = summary
            )

            synchronized(logsBuffer) {
                logsBuffer.add(0, logEntry)
                if (logsBuffer.size > MAX_LOGS) {
                    logsBuffer.removeAt(logsBuffer.size - 1)
                }
                _packetLogs.value = ArrayList(logsBuffer)
            }
        }
    }

    fun clearStats() {
        logsBuffer.clear()
        _packetLogs.value = emptyList()
        activeFlowsMap.clear()
        counterFromApp.set(0)
        counterForwarded.set(0)
        counterFromInternet.set(0)
        counterDeliveredToApp.set(0)
        counterDropped.set(0)
        counterErrors.set(0)
        counterTcp.set(0)
        counterUdp.set(0)
        counterHeld.set(0)
        counterPassed.set(0)
        counterReleased.set(0)
        counterInboundHeld.set(0)
        counterOutboundHeld.set(0)
        lastOutTime = 0L
        lastInTime = 0L
        lastBytesSent = 0L
        lastBytesReceived = 0L
        lastSpeedCalcTime = System.currentTimeMillis()
        _stats.value = TunnelStats(
            state = _stats.value.state,
            selectedAppPackage = _stats.value.selectedAppPackage,
            selectedAppName = _stats.value.selectedAppName
        )
    }

    fun generateLogsExportString(): String {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val sb = java.lang.StringBuilder()
        sb.append("Timestamp,Direction,Protocol,Status,Type,Source,Destination,Size(Bytes),Interface\n")

        val currentLogs = _packetLogs.value
        for (log in currentLogs) {
            val time = dateFormat.format(Date(log.timestampMs))
            sb.append("$time,${log.direction.name},${log.protocol.name},${log.routingStatus.name},${log.packetType},${log.sourceIp}:${log.sourcePort},${log.destinationIp}:${log.destinationPort},${log.payloadSizeBytes},${log.networkInterface}\n")
        }
        return sb.toString()
    }
}
