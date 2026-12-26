package com.himalayandash.app.aa

import android.content.Context
import android.os.SystemClock
import android.view.Surface
import com.andrerinas.headunitrevived.aap.protocol.proto.Common
import com.andrerinas.headunitrevived.aap.protocol.proto.Control
import com.andrerinas.headunitrevived.aap.protocol.proto.Input
import com.andrerinas.headunitrevived.aap.protocol.proto.Media
import com.andrerinas.headunitrevived.aap.protocol.proto.Sensors
import com.google.protobuf.Message
import com.google.protobuf.UnknownFieldSet
import com.himalayandash.app.BuildConfig
import com.himalayandash.app.dash.DashButtonEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * Android Auto Head Unit Server loopback client (127.0.0.1:5277).
 * Connects to Android Auto Developer Mode's Head Unit Server, decodes projected H.264 video
 * onto [videoSurface], and injects motorcycle handlebar joystick events.
 */
class AapClient(
    private val context: Context,
    private val scope: CoroutineScope,
    private val videoSurface: Surface,
    private val onLog: (String) -> Unit,
) {
    enum class State { IDLE, SERVER_OFF, CONNECTING, ACTIVE, DROPPED }

    companion object {
        private const val HOST = "127.0.0.1"
        private const val PORT = 5277
        private const val CHAN_CTR = 0
        private const val CHAN_SEN = 1
        private const val CHAN_VID = 2
        private const val CHAN_INP = 3
        private const val CHAN_AU2 = 5
        private const val CHAN_MIC = 7
        private val ANNOUNCED_CHANNELS = setOf(CHAN_CTR, CHAN_SEN, CHAN_VID, CHAN_INP, CHAN_AU2, CHAN_MIC)
        private const val MAX_FRAME = 4 * 1024 * 1024
    }

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state.asStateFlow()

    private val sessionIds = ConcurrentHashMap<Int, Int>()
    private val sendLock = Any()

    private val locationBridge = LocationSensorBridge(
        context = context,
        onLocation = { data ->
            if (_state.value == State.ACTIVE) {
                val batch = Sensors.SensorBatch.newBuilder().addLocationData(data).build()
                sendProto(CHAN_SEN, Sensors.SensorsMsgType.SENSOR_EVENT_VALUE, batch)
            }
        },
        onCompass = { data ->
            if (_state.value == State.ACTIVE) {
                val batch = Sensors.SensorBatch.newBuilder().addCompassData(data).build()
                sendProto(CHAN_SEN, Sensors.SensorsMsgType.SENSOR_EVENT_VALUE, batch)
            }
        },
        onSpeed = { data ->
            if (_state.value == State.ACTIVE) {
                val batch = Sensors.SensorBatch.newBuilder().addSpeedData(data).build()
                sendProto(CHAN_SEN, Sensors.SensorsMsgType.SENSOR_EVENT_VALUE, batch)
            }
        },
        onLog = onLog,
    )

    @Volatile private var running = false
    @Volatile private var socket: Socket? = null
    @Volatile private var output: OutputStream? = null
    @Volatile private var tls: AapTlsEngine? = null
    @Volatile private var videoChannel: AapVideoChannel? = null
    @Volatile private var lastKeyframeReqMs = 0L

    private var loopJob: Job? = null

    fun start() {
        stop()
        running = true
        loopJob = scope.launch(Dispatchers.IO) {
            while (isActive && running) {
                runSingleSession()
                if (running) delay(2_000)
            }
        }
    }

    fun stop() {
        running = false
        locationBridge.stop()
        loopJob?.cancel()
        loopJob = null
        closeSocket()
        _state.value = State.IDLE
    }

    @Volatile var joystickMode: JoystickInputMapper.Mode = JoystickInputMapper.Mode.MAP_PAN

    fun sendButton(event: DashButtonEvent) {
        if (_state.value != State.ACTIVE) return
        val action = JoystickInputMapper.map(event, joystickMode) ?: return
        scope.launch(Dispatchers.IO) {
            when (action) {
                is JoystickInputMapper.AaAction.Scroll -> {
                    sendProto(CHAN_INP, Input.MsgType.EVENT_VALUE, JoystickInputMapper.buildRotaryReport(action.delta))
                    onLog("AA Input: scroll ${action.delta}")
                }
                is JoystickInputMapper.AaAction.Key -> {
                    sendProto(CHAN_INP, Input.MsgType.EVENT_VALUE, JoystickInputMapper.buildKeyReport(action.keycode, true))
                    delay(40)
                    sendProto(CHAN_INP, Input.MsgType.EVENT_VALUE, JoystickInputMapper.buildKeyReport(action.keycode, false))
                    onLog("AA Input: key ${action.keycode}")
                }
            }
        }
    }

    private fun runSingleSession() {
        val sock = Socket()
        try {
            _state.value = State.CONNECTING
            sock.connect(InetSocketAddress(HOST, PORT), 800)
            sock.tcpNoDelay = true
            sock.soTimeout = 15_000
            socket = sock
        } catch (_: Exception) {
            runCatching { sock.close() }
            if (_state.value != State.SERVER_OFF) {
                onLog("AA: Head Unit Server not listening on 127.0.0.1:$PORT")
            }
            _state.value = State.SERVER_OFF
            return
        }

        var pingJob: Job? = null
        try {
            val inp = DataInputStream(sock.getInputStream())
            val out = sock.getOutputStream()
            output = out

            // 1. Version handshake (AAP 1.2)
            val verReq = buildRawAapFrame(CHAN_CTR, 3, 1, byteArrayOf(0, 1, 0, 2))
            synchronized(sendLock) {
                out.write(verReq)
                out.flush()
            }
            val verHeader = ByteArray(6)
            inp.readFully(verHeader)
            val verTotal = ((verHeader[2].toInt() and 0xFF) shl 8) or (verHeader[3].toInt() and 0xFF)
            val verPayload = ByteArray((verTotal - 2).coerceAtLeast(0))
            inp.readFully(verPayload)
            if (verPayload.size >= 6) {
                val maj = ((verPayload[0].toInt() and 0xFF) shl 8) or (verPayload[1].toInt() and 0xFF)
                val min = ((verPayload[2].toInt() and 0xFF) shl 8) or (verPayload[3].toInt() and 0xFF)
                val st = (((verPayload[4].toInt() and 0xFF) shl 8) or (verPayload[5].toInt() and 0xFF)).toShort().toInt()
                onLog("AA: version response $maj.$min (status=$st)")
            }

            // 2. TLS handshake
            val tlsEngine = AapTlsEngine(context, onLog)
            tls = tlsEngine
            if (!tlsEngine.performHandshake(inp, out)) {
                _state.value = State.DROPPED
                return
            }

            // 3. AuthComplete (08 00)
            val authOk = buildRawAapFrame(CHAN_CTR, 3, 4, byteArrayOf(8, 0))
            synchronized(sendLock) {
                out.write(authOk)
                out.flush()
            }

            val vChan = AapVideoChannel(
                outputSurface = videoSurface,
                onCorrupted = { requestKeyframeRecovery() },
                onLog = onLog,
            ).also { it.start() }
            videoChannel = vChan

            _state.value = State.ACTIVE
            onLog("AA: session active, awaiting service discovery")

            pingJob = scope.launch(Dispatchers.IO) {
                while (isActive && running && !sock.isClosed) {
                    delay(5_000)
                    sendProto(
                        CHAN_CTR,
                        Control.ControlMsgType.MESSAGE_PING_REQUEST_VALUE,
                        Control.PingRequest.newBuilder().setTimestamp(SystemClock.elapsedRealtimeNanos()).build(),
                    )
                }
            }

            // 4. Encrypted frame read loop
            val header = ByteArray(4)
            val skip = ByteArray(4)
            while (running && !sock.isClosed) {
                try {
                    inp.readFully(header)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                }
                if (header.all { it == 0xFF.toByte() }) {
                    onLog("AA: clean disconnect marker received")
                    break
                }
                val chan = header[0].toInt() and 0xFF
                val flags = header[1].toInt() and 0xFF
                val encLen = ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
                if (flags == 0x09) {
                    inp.readFully(skip)
                }
                if (encLen <= 0 || encLen > MAX_FRAME) break
                val encBuf = ByteArray(encLen)
                inp.readFully(encBuf)

                val plain = tlsEngine.decrypt(encBuf, 0, encLen) ?: break
                if (plain.isEmpty()) continue
                handleDecryptedFrame(chan, flags, plain, vChan)
            }
        } catch (e: Exception) {
            if (running) onLog("AA: session ended (${e.message})")
        } finally {
            pingJob?.cancel()
            closeSocket()
            if (running) _state.value = State.DROPPED
        }
    }

    private fun handleDecryptedFrame(chan: Int, flags: Int, plain: ByteArray, vChan: AapVideoChannel) {
        if (chan == CHAN_VID && vChan.onMessage(flags, plain)) {
            if ((flags and 0x01) != 0) sendMediaAck(chan)
            return
        }
        if (plain.size < 2) return
        val msgType = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)

        if (chan == CHAN_AU2 && (msgType == 0 || msgType == 1)) {
            sendMediaAck(chan)
            return
        }

        val payload = plain.copyOfRange(2, plain.size)
        if (msgType == Control.ControlMsgType.MESSAGE_CHANNEL_OPEN_REQUEST_VALUE) {
            val status = if (chan in ANNOUNCED_CHANNELS) {
                Common.MessageStatus.STATUS_SUCCESS
            } else {
                Common.MessageStatus.STATUS_INVALID_CHANNEL
            }
            sendProto(
                chan,
                Control.ControlMsgType.MESSAGE_CHANNEL_OPEN_RESPONSE_VALUE,
                Control.ChannelOpenResponse.newBuilder().setStatus(status).build(),
            )
            if (status == Common.MessageStatus.STATUS_SUCCESS && chan == CHAN_SEN) {
                sendDrivingUnrestricted()
            }
            return
        }

        when (chan) {
            CHAN_CTR -> handleControl(msgType, payload)
            CHAN_VID, CHAN_AU2, CHAN_MIC -> handleMediaControl(chan, msgType, payload)
            CHAN_INP -> if (msgType == Input.MsgType.BINDINGREQUEST_VALUE) {
                sendProto(
                    chan,
                    Input.MsgType.BINDINGRESPONSE_VALUE,
                    Input.BindingResponse.newBuilder().setStatus(Common.MessageStatus.STATUS_SUCCESS).build(),
                )
            }
            CHAN_SEN -> if (msgType == Sensors.SensorsMsgType.SENSOR_STARTREQUEST_VALUE) {
                val req = Sensors.SensorRequest.parseFrom(payload)
                sendProto(
                    chan,
                    Sensors.SensorsMsgType.SENSOR_STARTRESPONSE_VALUE,
                    Sensors.SensorResponse.newBuilder().setStatus(Common.MessageStatus.STATUS_SUCCESS).build(),
                )
                when (req.type) {
                    Sensors.SensorType.NIGHT -> {
                        val night = Sensors.SensorBatch.newBuilder()
                            .addNightMode(Sensors.SensorBatch.NightData.newBuilder().setIsNightMode(false))
                            .build()
                        sendProto(CHAN_SEN, Sensors.SensorsMsgType.SENSOR_EVENT_VALUE, night)
                    }
                    Sensors.SensorType.DRIVING_STATUS -> sendDrivingUnrestricted()
                    Sensors.SensorType.LOCATION -> locationBridge.enableLocationStream(true)
                    Sensors.SensorType.COMPASS -> locationBridge.enableCompassStream(true)
                    Sensors.SensorType.CAR_SPEED -> locationBridge.enableSpeedStream(true)
                    else -> Unit
                }
            }
        }
    }

    private fun sendDrivingUnrestricted() {
        val driving = Sensors.SensorBatch.newBuilder()
            .addDrivingStatus(
                Sensors.SensorBatch.DrivingStatusData.newBuilder()
                    .setStatus(Sensors.SensorBatch.DrivingStatusData.Status.UNRESTRICTED_VALUE)
            )
            .build()
        sendProto(CHAN_SEN, Sensors.SensorsMsgType.SENSOR_EVENT_VALUE, driving)
    }

    private fun handleControl(msgType: Int, payload: ByteArray) {
        when (msgType) {
            Control.ControlMsgType.MESSAGE_SERVICE_DISCOVERY_REQUEST_VALUE -> {
                onLog("AA: sending motorcycle ServiceDiscoveryResponse (800x480)")
                sendProto(CHAN_CTR, Control.ControlMsgType.MESSAGE_SERVICE_DISCOVERY_RESPONSE_VALUE, buildServiceDiscovery())
            }
            Control.ControlMsgType.MESSAGE_PING_REQUEST_VALUE -> {
                val req = Control.PingRequest.parseFrom(payload)
                sendProto(CHAN_CTR, Control.ControlMsgType.MESSAGE_PING_RESPONSE_VALUE, Control.PingResponse.newBuilder().setTimestamp(req.timestamp).build())
            }
            Control.ControlMsgType.MESSAGE_PING_RESPONSE_VALUE -> Unit
            Control.ControlMsgType.MESSAGE_NAV_FOCUS_REQUEST_VALUE -> {
                sendProto(CHAN_CTR, Control.ControlMsgType.MESSAGE_NAV_FOCUS_NOTIFICATION_VALUE, Control.NavFocusNotification.newBuilder().setFocusType(Control.NavFocusType.NAV_FOCUS_2).build())
            }
            Control.ControlMsgType.MESSAGE_AUDIO_FOCUS_REQUEST_VALUE -> {
                val req = Control.AudioFocusRequestNotification.parseFrom(payload)
                val state = when (req.request) {
                    Control.AudioFocusRequestNotification.AudioFocusRequestType.RELEASE -> Control.AudioFocusNotification.AudioFocusStateType.STATE_LOSS
                    Control.AudioFocusRequestNotification.AudioFocusRequestType.GAIN_TRANSIENT -> Control.AudioFocusNotification.AudioFocusStateType.STATE_GAIN_TRANSIENT
                    Control.AudioFocusRequestNotification.AudioFocusRequestType.GAIN_TRANSIENT_MAY_DUCK -> Control.AudioFocusNotification.AudioFocusStateType.STATE_GAIN_TRANSIENT_GUIDANCE_ONLY
                    else -> Control.AudioFocusNotification.AudioFocusStateType.STATE_GAIN
                }
                sendProto(CHAN_CTR, Control.ControlMsgType.MESSAGE_AUDIO_FOCUS_NOTIFICATION_VALUE, Control.AudioFocusNotification.newBuilder().setFocusState(state).build())
            }
            Control.ControlMsgType.MESSAGE_BYEBYE_REQUEST_VALUE -> {
                onLog("AA: received ByeBye from Android Auto")
                sendProto(CHAN_CTR, Control.ControlMsgType.MESSAGE_BYEBYE_RESPONSE_VALUE, Control.ByeByeResponse.getDefaultInstance())
                closeSocket()
            }
        }
    }

    private fun handleMediaControl(chan: Int, msgType: Int, payload: ByteArray) {
        when (msgType) {
            Media.MsgType.MEDIA_MESSAGE_SETUP_VALUE -> {
                val maxUnacked = if (chan == CHAN_VID) 12 else 16
                val cfg = Media.Config.newBuilder()
                    .setStatus(Media.Config.ConfigStatus.HEADUNIT)
                    .setMaxUnacked(maxUnacked)
                    .addConfigurationIndices(0)
                    .build()
                sendProto(chan, Media.MsgType.MEDIA_MESSAGE_CONFIG_VALUE, cfg)
                if (chan == CHAN_VID) {
                    sendVideoFocus(gain = true, unsolicited = true)
                }
            }
            Media.MsgType.MEDIA_MESSAGE_START_VALUE -> {
                val start = Media.Start.parseFrom(payload)
                sessionIds[chan] = start.sessionId
                onLog("AA: channel $chan started (session=${start.sessionId})")
            }
            Media.MsgType.MEDIA_MESSAGE_VIDEO_FOCUS_REQUEST_VALUE -> {
                val req = Media.VideoFocusRequestNotification.parseFrom(payload)
                if (req.mode == Media.VideoFocusMode.VIDEO_FOCUS_PROJECTED) {
                    sendVideoFocus(gain = true, unsolicited = false)
                }
            }
            Media.MsgType.MEDIA_MESSAGE_MICROPHONE_REQUEST_VALUE -> {
                val req = Media.MicrophoneRequest.parseFrom(payload)
                val status = if (req.open) Common.MessageStatus.STATUS_INTERNAL_ERROR_VALUE else Common.MessageStatus.STATUS_SUCCESS_VALUE
                sendProto(
                    chan,
                    Media.MsgType.MEDIA_MESSAGE_MICROPHONE_RESPONSE_VALUE,
                    Media.MicrophoneResponse.newBuilder()
                        .setStatus(status)
                        .setSessionId(sessionIds[chan] ?: 0)
                        .build(),
                )
            }
        }
    }

    private fun sendVideoFocus(gain: Boolean, unsolicited: Boolean) {
        val focus = Media.VideoFocusNotification.newBuilder()
            .setMode(if (gain) Media.VideoFocusMode.VIDEO_FOCUS_PROJECTED else Media.VideoFocusMode.VIDEO_FOCUS_NATIVE)
            .setUnsolicited(unsolicited)
            .build()
        sendProto(CHAN_VID, Media.MsgType.MEDIA_MESSAGE_VIDEO_FOCUS_NOTIFICATION_VALUE, focus)
    }

    private fun requestKeyframeRecovery() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastKeyframeReqMs < 1_500L) return
        lastKeyframeReqMs = now
        scope.launch(Dispatchers.IO) {
            sendVideoFocus(gain = false, unsolicited = true)
            delay(80)
            sendVideoFocus(gain = true, unsolicited = true)
        }
    }

    private fun sendMediaAck(chan: Int) {
        val sessionId = sessionIds[chan] ?: return
        val ack = Media.Ack.newBuilder().setSessionId(sessionId).setAck(1).build()
        sendProto(chan, Media.MsgType.MEDIA_MESSAGE_ACK_VALUE, ack)
    }

    private fun sendProto(chan: Int, msgType: Int, msg: Message) {
        val tlsEngine = tls ?: return
        val out = output ?: return
        val flags = if (chan != CHAN_CTR && msgType in 1..26) 0x0F else 0x0B
        val body = msg.toByteArray()
        val plain = ByteArray(2 + body.size)
        plain[0] = ((msgType ushr 8) and 0xFF).toByte()
        plain[1] = (msgType and 0xFF).toByte()
        body.copyInto(plain, 2)

        val encrypted = tlsEngine.encrypt(plain)
        val frame = ByteArray(4 + encrypted.size)
        frame[0] = chan.toByte()
        frame[1] = flags.toByte()
        frame[2] = ((encrypted.size ushr 8) and 0xFF).toByte()
        frame[3] = (encrypted.size and 0xFF).toByte()
        encrypted.copyInto(frame, 4)

        synchronized(sendLock) {
            runCatching {
                out.write(frame)
                out.flush()
            }
        }
    }

    private fun buildServiceDiscovery(): Control.ServiceDiscoveryResponse {
        val sensorBuilder = Control.Service.SensorSourceService.newBuilder()
            .addSensors(Control.Service.SensorSourceService.Sensor.newBuilder().setType(Sensors.SensorType.DRIVING_STATUS))
            .addSensors(Control.Service.SensorSourceService.Sensor.newBuilder().setType(Sensors.SensorType.NIGHT))
        if (locationBridge.hasLocationPermission()) {
            sensorBuilder.addSensors(Control.Service.SensorSourceService.Sensor.newBuilder().setType(Sensors.SensorType.LOCATION))
            sensorBuilder.addSensors(Control.Service.SensorSourceService.Sensor.newBuilder().setType(Sensors.SensorType.COMPASS))
            sensorBuilder.addSensors(Control.Service.SensorSourceService.Sensor.newBuilder().setType(Sensors.SensorType.CAR_SPEED))
        }
        val sensorSvc = Control.Service.newBuilder()
            .setId(CHAN_SEN)
            .setSensorSourceService(sensorBuilder)
            .build()

        val videoSvc = Control.Service.newBuilder()
            .setId(CHAN_VID)
            .setMediaSinkService(
                Control.Service.MediaSinkService.newBuilder()
                    .setAvailableType(Media.MediaCodecType.MEDIA_CODEC_VIDEO_H264_BP)
                    .setAudioType(Media.AudioStreamType.NONE)
                    .setAvailableWhileInCall(true)
                    .addVideoConfigs(
                        Control.Service.MediaSinkService.VideoConfiguration.newBuilder()
                            .setCodecResolution(Control.Service.MediaSinkService.VideoConfiguration.VideoCodecResolutionType._800x480)
                            .setFrameRate(Control.Service.MediaSinkService.VideoConfiguration.VideoFrameRateType._30)
                            .setMarginWidth(0)
                            .setMarginHeight(0)
                            .setDensity(180)
                            .setVideoCodecType(Media.MediaCodecType.MEDIA_CODEC_VIDEO_H264_BP)
                    )
            )
            .build()

        val inputSvc = Control.Service.newBuilder()
            .setId(CHAN_INP)
            .setInputSourceService(
                Control.Service.InputSourceService.newBuilder()
                    .addAllKeycodesSupported(JoystickInputMapper.SUPPORTED_KEYCODES)
            )
            .build()

        val systemAudioSvc = Control.Service.newBuilder()
            .setId(CHAN_AU2)
            .setMediaSinkService(
                Control.Service.MediaSinkService.newBuilder()
                    .setAvailableType(Media.MediaCodecType.MEDIA_CODEC_AUDIO_PCM)
                    .setAudioType(Media.AudioStreamType.SYSTEM)
                    .addAudioConfigs(
                        Media.AudioConfiguration.newBuilder()
                            .setSampleRate(16000)
                            .setNumberOfBits(16)
                            .setNumberOfChannels(1)
                    )
            )
            .build()

        val micSvc = Control.Service.newBuilder()
            .setId(CHAN_MIC)
            .setMediaSourceService(
                Control.Service.MediaSourceService.newBuilder()
                    .setType(Media.MediaCodecType.MEDIA_CODEC_AUDIO_PCM)
                    .setAudioConfig(
                        Media.AudioConfiguration.newBuilder()
                            .setSampleRate(16000)
                            .setNumberOfBits(16)
                            .setNumberOfChannels(1)
                    )
            )
            .build()

        return Control.ServiceDiscoveryResponse.newBuilder()
            .setMake("Royal Enfield")
            .setModel("Himalayan 450")
            .setYear("2026")
            .setVehicleId("himalayan-450-dash")
            .setDriverPosition(Control.DriverPosition.DRIVER_POSITION_LEFT)
            .setHeadUnitMake("HimalayanDash")
            .setHeadUnitModel("TripperDash")
            .setHeadUnitSoftwareBuild("1")
            .setHeadUnitSoftwareVersion(BuildConfig.VERSION_NAME)
            .setCanPlayNativeMediaDuringVr(false)
            .setHideProjectedClock(false)
            .setDisplayName("Himalayan 450")
            .setHeadunitInfo(
                Common.HeadUnitInfo.newBuilder()
                    .setHeadUnitMake("HimalayanDash")
                    .setHeadUnitModel("TripperDash")
                    .setMake("2026")
                    .setModel("himalayan-450-dash")
                    .setYear("HimalayanDash")
                    .setHeadUnitSoftwareBuild("TripperDash")
                    .setVehicleId("1")
                    .setHeadUnitSoftwareVersion(BuildConfig.VERSION_NAME)
                    .setUnknownFields(
                        UnknownFieldSet.newBuilder()
                            .addField(9, UnknownFieldSet.Field.newBuilder().addVarint(3L).build())
                            .build()
                    )
            )
            .addServices(sensorSvc)
            .addServices(videoSvc)
            .addServices(inputSvc)
            .addServices(systemAudioSvc)
            .addServices(micSvc)
            .build()
    }

    private fun closeSocket() {
        videoChannel?.stop()
        videoChannel = null
        tls?.release()
        tls = null
        runCatching { socket?.close() }
        socket = null
        output = null
        sessionIds.clear()
    }
}
