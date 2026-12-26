package com.himalayandash.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.himalayandash.app.R
import com.himalayandash.app.aa.AapClient
import com.himalayandash.app.aa.JoystickInputMapper
import com.himalayandash.app.dash.DashSession
import com.himalayandash.app.dash.DashWifiConnector
import com.himalayandash.app.ui.MainActivity
import com.himalayandash.app.video.GlRoundCompositor
import com.himalayandash.app.video.H264DashEncoder
import com.himalayandash.app.video.LocalMediaProjector
import com.himalayandash.app.video.NalProcessor
import com.himalayandash.app.video.RtpH264Packetizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground service coordinating the Himalayan 450 projection pipeline:
 * Wi-Fi -> K1G Dash Session -> (Android Auto | Image | Video) -> GL Compositor -> H.264 RTP.
 */
class DashProjectionService : Service() {

    enum class ProjectionSource(val label: String) {
        ANDROID_AUTO("Android Auto"),
        IMAGE("Image"),
        VIDEO("Video"),
    }

    data class PipelineSnapshot(
        val running: Boolean = false,
        val source: ProjectionSource = ProjectionSource.ANDROID_AUTO,
        val wifiStatus: DashWifiConnector.WifiStatus = DashWifiConnector.WifiStatus.Disconnected,
        val dashState: DashSession.State = DashSession.State.IDLE,
        val aaState: AapClient.State = AapClient.State.IDLE,
        val logs: List<String> = emptyList(),
    )

    companion object {
        const val ACTION_START = "com.himalayandash.app.START"
        const val ACTION_STOP = "com.himalayandash.app.STOP"
        const val ACTION_UPDATE_OPTIONS = "com.himalayandash.app.UPDATE_OPTIONS"
        const val EXTRA_SSID = "ssid"
        const val EXTRA_PASSWORD = "password"
        const val EXTRA_FPS = "fps"
        const val EXTRA_FIT_MODE = "fit_mode"
        const val EXTRA_JOYSTICK_MODE = "joystick_mode"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_MEDIA_URI = "media_uri"

        private const val CHANNEL_ID = "himalayan_dash_projection"
        private const val NOTIFICATION_ID = 101
        private const val MAX_LOGS = 200

        private val _snapshot = MutableStateFlow(PipelineSnapshot())
        val snapshot: StateFlow<PipelineSnapshot> = _snapshot.asStateFlow()

        fun clearLogs() {
            _snapshot.update { it.copy(logs = emptyList()) }
        }

        fun start(
            context: Context,
            ssid: String,
            password: String,
            fps: Int,
            fitMode: GlRoundCompositor.FitMode,
            joystickMode: JoystickInputMapper.Mode,
            source: ProjectionSource,
            mediaUri: String?,
        ) {
            val intent = Intent(context, DashProjectionService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SSID, ssid)
                putExtra(EXTRA_PASSWORD, password)
                putExtra(EXTRA_FPS, fps)
                putExtra(EXTRA_FIT_MODE, fitMode.name)
                putExtra(EXTRA_JOYSTICK_MODE, joystickMode.name)
                putExtra(EXTRA_SOURCE, source.name)
                putExtra(EXTRA_MEDIA_URI, mediaUri)
            }
            context.startForegroundService(intent)
        }

        fun updateOptions(
            context: Context,
            fitMode: GlRoundCompositor.FitMode,
            joystickMode: JoystickInputMapper.Mode,
        ) {
            val intent = Intent(context, DashProjectionService::class.java).apply {
                action = ACTION_UPDATE_OPTIONS
                putExtra(EXTRA_FIT_MODE, fitMode.name)
                putExtra(EXTRA_JOYSTICK_MODE, joystickMode.name)
            }
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, DashProjectionService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var wifiConnector: DashWifiConnector? = null
    private var dashSession: DashSession? = null
    private var encoder: H264DashEncoder? = null
    private var compositor: GlRoundCompositor? = null
    private var aapClient: AapClient? = null
    private var mediaProjector: LocalMediaProjector? = null
    private var stateCollectorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopPipeline()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val ssid = intent.getStringExtra(EXTRA_SSID).orEmpty()
                val password = intent.getStringExtra(EXTRA_PASSWORD).orEmpty()
                val fps = intent.getIntExtra(EXTRA_FPS, 4).coerceIn(4, 6)
                val fitMode = parseFitMode(intent.getStringExtra(EXTRA_FIT_MODE))
                val joystickMode = parseJoystickMode(intent.getStringExtra(EXTRA_JOYSTICK_MODE))
                val source = parseSource(intent.getStringExtra(EXTRA_SOURCE))
                val mediaUri = intent.getStringExtra(EXTRA_MEDIA_URI)
                startForegroundWithNotification("Connecting to Himalayan 450...")
                startPipeline(ssid, password, fps, fitMode, joystickMode, source, mediaUri)
            }
            ACTION_UPDATE_OPTIONS -> {
                val fitMode = parseFitMode(intent.getStringExtra(EXTRA_FIT_MODE))
                val joystickMode = parseJoystickMode(intent.getStringExtra(EXTRA_JOYSTICK_MODE))
                compositor?.fitMode = fitMode
                aapClient?.joystickMode = joystickMode
                appendLog("Options: fit=${fitMode.label}, joystick=${joystickMode.label}")
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopPipeline()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startPipeline(
        ssid: String,
        password: String,
        fps: Int,
        fitMode: GlRoundCompositor.FitMode,
        joystickMode: JoystickInputMapper.Mode,
        source: ProjectionSource,
        mediaUriString: String?,
    ) {
        stopPipeline()
        acquireWakeLock()
        val effectiveSsid = ssid.trim().ifEmpty { DashWifiConnector.DEFAULT_PREFIX }
        val effectivePassword = password.ifEmpty { DashWifiConnector.DEFAULT_PASSWORD }
        _snapshot.update { it.copy(running = true, source = source) }
        appendLog("Pipeline: starting (${source.label}, target='$effectiveSsid', ${fps}fps, fit=${fitMode.label})")

        val dash = DashSession(
            context = this,
            scope = serviceScope,
            onButtonEvent = { evt ->
                appendLog("Joystick: ${evt::class.simpleName} (0x${evt.code.toString(16)})")
                aapClient?.sendButton(evt)
            },
            onLog = ::appendLog,
        )
        dashSession = dash

        val packetizer = RtpH264Packetizer { rtpPacket ->
            dash.sendRtpPacket(rtpPacket)
        }
        var lastPtsMs = 0L
        val nalProcessor = NalProcessor { nal, _ ->
            packetizer.packetize(nal, endOfAu = true, ptsMs = lastPtsMs)
        }

        val enc = H264DashEncoder(
            fpsHint = fps,
            onEncodedNal = { annexB, _, ptsMs ->
                lastPtsMs = ptsMs
                nalProcessor.process(annexB)
            },
            onLog = ::appendLog,
        )
        encoder = enc
        val encoderSurface = enc.start()

        val gl = GlRoundCompositor(
            targetFps = fps,
            fitMode = fitMode,
            onLog = ::appendLog,
        )
        compositor = gl
        val inputSurface = gl.start(encoderSurface)

        when (source) {
            ProjectionSource.ANDROID_AUTO -> {
                val aa = AapClient(
                    context = this,
                    scope = serviceScope,
                    videoSurface = inputSurface,
                    onLog = ::appendLog,
                ).apply {
                    this.joystickMode = joystickMode
                }
                aapClient = aa
                aa.start()
            }
            ProjectionSource.IMAGE, ProjectionSource.VIDEO -> {
                val parsedUri = mediaUriString?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
                if (parsedUri == null) {
                    appendLog("Media: no file selected for ${source.label}")
                } else {
                    val projector = LocalMediaProjector(this, serviceScope, inputSurface, gl, ::appendLog)
                    mediaProjector = projector
                    if (source == ProjectionSource.IMAGE) {
                        projector.startImage(parsedUri)
                    } else {
                        projector.startVideo(parsedUri)
                    }
                }
            }
        }

        val wifi = DashWifiConnector(this, ::appendLog)
        wifiConnector = wifi

        stateCollectorJob = serviceScope.launch {
            launch {
                wifi.status.collectLatest { wStatus ->
                    _snapshot.update { it.copy(running = true, wifiStatus = wStatus) }
                    when (wStatus) {
                        is DashWifiConnector.WifiStatus.Connected -> {
                            getSharedPreferences("himalayan_dash_prefs", Context.MODE_PRIVATE)
                                .edit()
                                .putString("ssid", wStatus.resolvedSsid)
                                .apply()
                            dash.start(wStatus.network, wStatus.resolvedSsid)
                            updateNotification("Connected to ${wStatus.resolvedSsid}")
                        }
                        is DashWifiConnector.WifiStatus.Failed -> {
                            updateNotification(wStatus.reason)
                        }
                        DashWifiConnector.WifiStatus.Disconnected -> {
                            dash.stop()
                        }
                        DashWifiConnector.WifiStatus.Connecting -> {
                            updateNotification("Joining $effectiveSsid...")
                        }
                    }
                }
            }
            launch {
                dash.state.collectLatest { dState ->
                    _snapshot.update { it.copy(dashState = dState) }
                    if (dState == DashSession.State.STREAMING) {
                        enc.requestKeyFrame()
                        updateNotification("Projecting ${source.label} to Himalayan 450")
                        while (isActive) {
                            delay(5_000)
                            enc.requestKeyFrame()
                        }
                    }
                }
            }
            aapClient?.let { aa ->
                launch {
                    aa.state.collectLatest { aState ->
                        _snapshot.update { it.copy(aaState = aState) }
                    }
                }
            }
        }

        wifi.connect(effectiveSsid, effectivePassword)
    }

    private fun stopPipeline() {
        stateCollectorJob?.cancel()
        stateCollectorJob = null
        mediaProjector?.stop()
        mediaProjector = null
        aapClient?.stop()
        aapClient = null
        compositor?.stop()
        compositor = null
        encoder?.stop()
        encoder = null
        dashSession?.stop()
        dashSession = null
        wifiConnector?.disconnect()
        wifiConnector = null
        releaseWakeLock()
        _snapshot.update {
            it.copy(
                running = false,
                wifiStatus = DashWifiConnector.WifiStatus.Disconnected,
                dashState = DashSession.State.IDLE,
                aaState = AapClient.State.IDLE,
            )
        }
    }

    private fun appendLog(line: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val entry = "$stamp  $line"
        _snapshot.update { current ->
            current.copy(logs = (current.logs + entry).takeLast(MAX_LOGS))
        }
    }

    private fun parseFitMode(raw: String?): GlRoundCompositor.FitMode =
        runCatching { GlRoundCompositor.FitMode.valueOf(raw.orEmpty()) }.getOrDefault(GlRoundCompositor.FitMode.CIRCLE_FIT)

    private fun parseJoystickMode(raw: String?): JoystickInputMapper.Mode =
        runCatching { JoystickInputMapper.Mode.valueOf(raw.orEmpty()) }.getOrDefault(JoystickInputMapper.Mode.MAP_PAN)

    private fun parseSource(raw: String?): ProjectionSource =
        runCatching { ProjectionSource.valueOf(raw.orEmpty()) }.getOrDefault(ProjectionSource.ANDROID_AUTO)

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld != true) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HimalayanDash::Projection").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        }
        if (wifiLock?.isHeld != true) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "HimalayanDash::Wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    private fun startForegroundWithNotification(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasFineLocation = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            val fgTypes = if (hasFineLocation && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            startForeground(NOTIFICATION_ID, notification, fgTypes)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DashProjectionService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_dash_notify)
            .setContentTitle("Himalayan Dash")
            .setContentText(text)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Dash Projection",
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }
}
