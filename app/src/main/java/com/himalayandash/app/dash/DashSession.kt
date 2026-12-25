package com.himalayandash.app.dash

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.net.Network
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manages the UDP control/auth/RTP session with the Himalayan 450 Tripper Dash (192.168.1.1).
 *
 * Ports:
 * - :2002 RX (bound first)
 * - :2000 TX broadcast to 192.168.1.255:2000
 * - :5000 RTP UDP unicast to 192.168.1.1:5000
 */
class DashSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onButtonEvent: (DashButtonEvent) -> Unit,
    private val onLog: (String) -> Unit,
) {
    enum class State { IDLE, AUTHENTICATING, READY, STREAMING, ERROR }

    companion object {
        const val DASH_IP = "192.168.1.1"
        const val BROADCAST_IP = "192.168.1.255"
        const val CTRL_PORT = 2000
        const val RX_PORT = 2002
        const val RTP_PORT = 5000
        private const val TOS_CONTROL = 48 shl 2
        private const val TOS_VIDEO = 34 shl 2
        private const val MIN_PACING_NS = 2_000_000L
    }

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state.asStateFlow()

    private val seq = AtomicInteger(0)
    private val sendLock = Any()
    private var lastSendNs = 0L

    @Volatile private var rxSocket: DatagramSocket? = null
    @Volatile private var txSocket: DatagramSocket? = null
    @Volatile private var rtpSocket: DatagramSocket? = null
    @Volatile private var running = false
    @Volatile private var authConfirmed = false
    @Volatile private var streamingActive = false

    private var rxJob: Job? = null
    private var keepAliveJob: Job? = null
    private var dashAuth: DashAuth? = null

    private val ctrlDest = InetSocketAddress(
        InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 255.toByte())),
        CTRL_PORT,
    )
    private val rtpDest = InetSocketAddress(
        InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1)),
        RTP_PORT,
    )

    fun start(network: Network, ssid: String) {
        stop()
        running = true
        authConfirmed = false
        streamingActive = false
        dashAuth = DashAuth(ssid)
        _state.value = State.AUTHENTICATING

        scope.launch(Dispatchers.IO) {
            try {
                // Bind RX :2002 BEFORE any TX packet so early RSA pubkey replies aren't missed.
                val rx = DatagramSocket(null).apply {
                    reuseAddress = true
                    soTimeout = 500
                    bind(InetSocketAddress(RX_PORT))
                    network.bindSocket(this)
                }
                val tx = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(CTRL_PORT))
                    network.bindSocket(this)
                    runCatching { trafficClass = TOS_CONTROL }
                }
                val rtp = DatagramSocket().apply {
                    network.bindSocket(this)
                    runCatching { trafficClass = TOS_VIDEO }
                }

                rxSocket = rx
                txSocket = tx
                rtpSocket = rtp

                rxJob = scope.launch(Dispatchers.IO) { readLoop(rx) }

                onLog("Dash: sending initial burst on UDP :$CTRL_PORT")
                sendBurst()

                keepAliveJob = scope.launch(Dispatchers.IO) { keepAliveLoop() }
            } catch (e: Exception) {
                onLog("Dash socket error: ${e.message}")
                _state.value = State.ERROR
                stop()
            }
        }
    }

    fun startProjection() {
        if (!authConfirmed) return
        scope.launch(Dispatchers.IO) {
            onLog("Dash: entering navigation projection mode")
            sendControl(DashCommands.navContext())
            sendControl(DashCommands.emptyLists())
            repeat(3) {
                sendControl(standbyCard())
                delay(60)
            }
            sendControl(DashCommands.projectionFrame())
            sendControl(DashCommands.navPlaceholder())
            sendControl(DashCommands.navStart())
            sendControl(DashCommands.projectionOn())
            sendControl(DashCommands.zoomIcons())
            streamingActive = true
            _state.value = State.STREAMING
        }
    }

    fun sendRtpPacket(packet: ByteArray) {
        if (!running || !streamingActive) return
        val sock = rtpSocket ?: return
        synchronized(sendLock) {
            pace()
            runCatching {
                sock.send(DatagramPacket(packet, packet.size, rtpDest))
            }
        }
    }

    fun stop() {
        val wasStreaming = streamingActive
        val rx = rxSocket
        val tx = txSocket
        val rtp = rtpSocket

        running = false
        streamingActive = false
        authConfirmed = false
        rxJob?.cancel()
        keepAliveJob?.cancel()
        rxSocket = null
        txSocket = null
        rtpSocket = null
        _state.value = State.IDLE

        if (rx != null || tx != null || rtp != null) {
            Thread({
                if (wasStreaming && tx != null && !tx.isClosed) {
                    runCatching {
                        listOf(
                            DashCommands.projectionStop(),
                            DashCommands.projectionOff(),
                            DashCommands.exitBack(),
                            DashCommands.exitProjectionIdle(),
                            DashCommands.exitSessionBoundary(),
                        ).forEach { pkt ->
                            val numbered = K1gPacket.patchSeq(pkt, seq.getAndIncrement() and 0xFF)
                            tx.send(DatagramPacket(numbered, numbered.size, ctrlDest))
                            Thread.sleep(5)
                        }
                    }
                }
                runCatching { rx?.close() }
                runCatching { tx?.close() }
                runCatching { rtp?.close() }
            }, "DashTeardown").start()
        }
    }

    private suspend fun sendBurst() {
        val host = Build.MODEL.ifBlank { "HimalayanDash" }
        for (pkt in DashCommands.initialBurst(host)) {
            sendControl(pkt)
            delay(20)
        }
    }

    private suspend fun keepAliveLoop() {
        var authAttempts = 0
        while (scope.coroutineContext.isActive && running) {
            delay(1_000)
            if (!authConfirmed) {
                authAttempts++
                if (authAttempts % 3 == 0) {
                    onLog("Dash: retrying auth burst (attempt $authAttempts)")
                    sendBurst()
                }
                continue
            }
            val (battery, charging, gps) = readPhoneStatus()
            sendControl(DashCommands.heartbeat(battery, charging, gps))
            sendControl(DashCommands.timeSync())
            if (streamingActive) {
                sendControl(standbyCard())
            }
        }
    }

    private fun readLoop(rx: DatagramSocket) {
        val buf = ByteArray(4096)
        val packet = DatagramPacket(buf, buf.size)
        while (running && !rx.isClosed) {
            try {
                rx.receive(packet)
                val tlvs = K1gPacket.parseIncoming(packet.data, packet.length)
                for (tlv in tlvs) {
                    handleTlv(tlv)
                }
            } catch (_: SocketTimeoutException) {
                // normal timeout so loop checks running flag
            } catch (e: Exception) {
                if (running) onLog("Dash RX error: ${e.message}")
                break
            }
        }
    }

    private fun handleTlv(tlv: Tlv) {
        when (tlv.type) {
            0x07 -> {
                val auth = dashAuth ?: return
                when (val result = auth.ingest(tlv)) {
                    is DashAuth.AuthResult.SendKey -> {
                        onLog("Dash: RSA pubkey received, sending AES session key")
                        sendControl(result.packet)
                    }
                    DashAuth.AuthResult.Confirmed -> {
                        if (!authConfirmed) {
                            authConfirmed = true
                            onLog("Dash: authenticated (07 01 01)")
                            _state.value = State.READY
                            startProjection()
                        }
                    }
                    DashAuth.AuthResult.Rejected -> {
                        onLog("Dash: auth rejected, resetting")
                        auth.reset()
                        sendControl(DashCommands.authRequest())
                    }
                    DashAuth.AuthResult.None -> Unit
                }
            }
            0x09 -> when (tlv.sub) {
                0x00 -> {
                    val rawCode = tlv.value.lastOrNull() ?: return
                    val event = DashButtonEvent.fromByte(rawCode)
                    sendControl(DashCommands.buttonAck(event.code))
                    onButtonEvent(event)
                }
                0x04 -> if (tlv.value.firstOrNull() == 0x55.toByte()) {
                    sendControl(DashCommands.frameDecodedP())
                }
                0x06 -> if (tlv.value.firstOrNull() == 0x55.toByte()) {
                    sendControl(DashCommands.frameDecodedIdr())
                }
            }
        }
    }

    private fun sendControl(rawPacket: ByteArray) {
        val sock = txSocket ?: return
        val numbered = K1gPacket.patchSeq(rawPacket, seq.getAndIncrement() and 0xFF)
        synchronized(sendLock) {
            pace()
            runCatching {
                sock.send(DatagramPacket(numbered, numbered.size, ctrlDest))
            }
        }
    }

    private fun pace() {
        val now = SystemClock.elapsedRealtimeNanos()
        val elapsed = now - lastSendNs
        if (elapsed in 0 until MIN_PACING_NS) {
            val waitNs = MIN_PACING_NS - elapsed
            Thread.sleep(waitNs / 1_000_000L, (waitNs % 1_000_000L).toInt())
        }
        lastSendNs = SystemClock.elapsedRealtimeNanos()
    }

    private fun standbyCard(): ByteArray {
        val clock = SimpleDateFormat("HHmm", Locale.US).format(Date())
        return DashCommands.standbyRouteCard("Android Auto", projectionActive = true, clockHHMM = clock)
    }

    private fun readPhoneStatus(): Triple<Int, Boolean, Boolean> {
        val bmIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bmIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 80) ?: 80
        val scale = bmIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = ((level * 100f) / scale.coerceAtLeast(1)).toInt().coerceIn(0, 100)
        val status = bmIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val gps = runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(true)
        return Triple(pct, charging, gps)
    }
}
