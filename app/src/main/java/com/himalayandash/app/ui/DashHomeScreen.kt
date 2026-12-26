package com.himalayandash.app.ui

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.himalayandash.app.BuildConfig
import com.himalayandash.app.R
import com.himalayandash.app.aa.AapClient
import com.himalayandash.app.aa.JoystickInputMapper
import com.himalayandash.app.dash.DashSession
import com.himalayandash.app.dash.DashWifiConnector
import com.himalayandash.app.service.DashProjectionService
import com.himalayandash.app.video.GlRoundCompositor

private val HanleAmber = Color(0xFFE8A317)
private val SlateBg = Color(0xFF121210)
private val CardBg = Color(0xFF1D1C19)
private val NavBg = Color(0xFF171614)
private val ActiveGreen = Color(0xFF3DDC84)

private enum class DashTab(val label: String, val iconRes: Int) {
    HOME("Home", R.drawable.ic_tab_home),
    MAP("Map", R.drawable.ic_tab_map),
    LOGS("Logs", R.drawable.ic_tab_logs),
    INFO("Info", R.drawable.ic_tab_info),
}

private const val GITHUB_URL = "https://github.com/Aalzomaniac/himalayan-dash"

data class RideReadiness(
    val fineLocationGranted: Boolean = false,
    val backgroundLocationGranted: Boolean = false,
    val gpsEnabled: Boolean = false,
    val batteryUnrestricted: Boolean = false,
)

@Composable
fun DashHomeScreen(
    snapshot: DashProjectionService.PipelineSnapshot,
    initialSsid: String,
    initialPassword: String,
    initialFps: Int,
    initialFitMode: GlRoundCompositor.FitMode,
    initialJoystickMode: JoystickInputMapper.Mode,
    initialSource: DashProjectionService.ProjectionSource,
    selectedMediaUri: String?,
    selectedMediaLabel: String?,
    batteryUnrestricted: Boolean,
    rideReadiness: RideReadiness,
    onPickImage: () -> Unit,
    onPickVideo: () -> Unit,
    onScanDash: () -> String?,
    onOptionsChanged: (GlRoundCompositor.FitMode, JoystickInputMapper.Mode) -> Unit,
    onSourceChanged: (DashProjectionService.ProjectionSource) -> Unit,
    onStart: (
        ssid: String,
        password: String,
        fps: Int,
        fitMode: GlRoundCompositor.FitMode,
        joystickMode: JoystickInputMapper.Mode,
        source: DashProjectionService.ProjectionSource,
    ) -> Unit,
    onStop: () -> Unit,
    onClearLogs: () -> Unit,
    onOpenAndroidAutoSettings: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onRequestFineLocation: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onOpenMapsSettings: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    var selectedTab by remember { mutableStateOf(DashTab.HOME) }
    var ssid by remember { mutableStateOf(initialSsid) }
    var password by remember { mutableStateOf(initialPassword) }
    var fps by remember { mutableIntStateOf(initialFps) }
    var fitMode by remember { mutableStateOf(initialFitMode) }
    var joystickMode by remember { mutableStateOf(initialJoystickMode) }
    var source by remember { mutableStateOf(initialSource) }

    LaunchedEffect(snapshot.wifiStatus) {
        val connected = snapshot.wifiStatus as? DashWifiConnector.WifiStatus.Connected
        if (connected != null && connected.resolvedSsid.length > DashWifiConnector.DEFAULT_PREFIX.length) {
            ssid = connected.resolvedSsid
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = HanleAmber,
            background = SlateBg,
            surface = CardBg,
            onPrimary = Color.Black,
        )
    ) {
        Scaffold(
            containerColor = SlateBg,
            bottomBar = {
                NavigationBar(containerColor = NavBg) {
                    DashTab.entries.forEach { tab ->
                        val selected = selectedTab == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { selectedTab = tab },
                            icon = {
                                Icon(
                                    painter = painterResource(tab.iconRes),
                                    contentDescription = tab.label,
                                    modifier = Modifier.size(22.dp),
                                )
                            },
                            label = {
                                Text(
                                    text = if (tab == DashTab.LOGS && snapshot.logs.isNotEmpty()) {
                                        "Logs (${snapshot.logs.size})"
                                    } else {
                                        tab.label
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.Black,
                                selectedTextColor = HanleAmber,
                                indicatorColor = HanleAmber,
                                unselectedIconColor = Color.Gray,
                                unselectedTextColor = Color.Gray,
                            ),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding(),
                color = SlateBg,
            ) {
                when (selectedTab) {
                    DashTab.HOME -> HomeTabContent(
                        snapshot = snapshot,
                        ssid = ssid,
                        onSsidChange = { ssid = it },
                        password = password,
                        onPasswordChange = { password = it },
                        fps = fps,
                        onFpsChange = { fps = it },
                        fitMode = fitMode,
                        onFitChange = {
                            fitMode = it
                            onOptionsChanged(fitMode, joystickMode)
                        },
                        joystickMode = joystickMode,
                        onJoystickChange = {
                            joystickMode = it
                            onOptionsChanged(fitMode, joystickMode)
                        },
                        source = source,
                        onSourceChange = {
                            source = it
                            onSourceChanged(it)
                        },
                        selectedMediaUri = selectedMediaUri,
                        selectedMediaLabel = selectedMediaLabel,
                        batteryUnrestricted = batteryUnrestricted,
                        onPickImage = onPickImage,
                        onPickVideo = onPickVideo,
                        onScanDash = { onScanDash()?.let { found -> ssid = found } },
                        onStart = { onStart(ssid, password, fps, fitMode, joystickMode, source) },
                        onStop = onStop,
                        onOpenAndroidAutoSettings = onOpenAndroidAutoSettings,
                        onOpenWifiSettings = onOpenWifiSettings,
                        onRequestBatteryUnrestricted = onRequestBatteryUnrestricted,
                    )
                    DashTab.MAP -> MapTabContent()
                    DashTab.LOGS -> LogsTabContent(
                        logs = snapshot.logs,
                        onClear = onClearLogs,
                    )
                    DashTab.INFO -> InfoTabContent(
                        rideReadiness = rideReadiness,
                        onRequestBatteryUnrestricted = onRequestBatteryUnrestricted,
                        onRequestFineLocation = onRequestFineLocation,
                        onOpenAppSettings = onOpenAppSettings,
                        onOpenLocationSettings = onOpenLocationSettings,
                        onOpenMapsSettings = onOpenMapsSettings,
                        onOpenAndroidAutoSettings = onOpenAndroidAutoSettings,
                        onOpenUrl = onOpenUrl,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeTabContent(
    snapshot: DashProjectionService.PipelineSnapshot,
    ssid: String,
    onSsidChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    fps: Int,
    onFpsChange: (Int) -> Unit,
    fitMode: GlRoundCompositor.FitMode,
    onFitChange: (GlRoundCompositor.FitMode) -> Unit,
    joystickMode: JoystickInputMapper.Mode,
    onJoystickChange: (JoystickInputMapper.Mode) -> Unit,
    source: DashProjectionService.ProjectionSource,
    onSourceChange: (DashProjectionService.ProjectionSource) -> Unit,
    selectedMediaUri: String?,
    selectedMediaLabel: String?,
    batteryUnrestricted: Boolean,
    onPickImage: () -> Unit,
    onPickVideo: () -> Unit,
    onScanDash: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenAndroidAutoSettings: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "HIMALAYAN 450",
                    color = HanleAmber,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp,
                )
                Text(
                    text = "Tripper Dash Auto",
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            StatusDot(active = snapshot.dashState == DashSession.State.STREAMING)
        }

        PipelineStatusCard(snapshot, source)

        if (!batteryUnrestricted) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2B2212)),
                shape = RoundedCornerShape(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Screen-off protection", color = HanleAmber, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("Allow unrestricted battery so lock screen won't pause projection", color = Color.LightGray, fontSize = 11.sp)
                    }
                    TextButton(onClick = onRequestBatteryUnrestricted) {
                        Text("Allow", color = HanleAmber)
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = CardBg),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Projection Source", color = Color.LightGray, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DashProjectionService.ProjectionSource.entries.forEach { item ->
                        FilterChip(
                            selected = source == item,
                            onClick = { if (!snapshot.running) onSourceChange(item) },
                            label = {
                                Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                            },
                        )
                    }
                }

                if (source == DashProjectionService.ProjectionSource.IMAGE ||
                    source == DashProjectionService.ProjectionSource.VIDEO
                ) {
                    val isImage = source == DashProjectionService.ProjectionSource.IMAGE
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = selectedMediaLabel ?: if (isImage) "No image chosen" else "No video chosen",
                                color = if (selectedMediaUri != null) Color.White else Color.Gray,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (isImage) "Static image repeated onto dash" else "Video loops silently onto dash",
                                color = Color.Gray,
                                fontSize = 11.sp,
                            )
                        }
                        OutlinedButton(
                            onClick = { if (isImage) onPickImage() else onPickVideo() },
                            enabled = !snapshot.running,
                        ) {
                            Text(if (isImage) "Pick Image" else "Pick Video")
                        }
                    }
                }

                HorizontalDivider(color = Color(0xFF2B2A26))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = ssid,
                        onValueChange = onSsidChange,
                        label = { Text("Dash Wi-Fi SSID or prefix (RE_)") },
                        singleLine = true,
                        enabled = !snapshot.running,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = onScanDash,
                        enabled = !snapshot.running,
                    ) {
                        Text("Scan")
                    }
                }

                OutlinedTextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    label = { Text("Dash Wi-Fi Password (default 12345678)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    enabled = !snapshot.running,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Stream rate", color = Color.LightGray, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(4, 6).forEach { choice ->
                            FilterChip(
                                selected = fps == choice,
                                onClick = { if (!snapshot.running) onFpsChange(choice) },
                                label = { Text("$choice fps") },
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Dash Screen Fit (live)", color = Color.LightGray, fontSize = 13.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        GlRoundCompositor.FitMode.entries.forEach { mode ->
                            FilterChip(
                                selected = fitMode == mode,
                                onClick = { onFitChange(mode) },
                                label = {
                                    Text(mode.label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                                },
                            )
                        }
                    }
                }

                if (source == DashProjectionService.ProjectionSource.ANDROID_AUTO) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Joystick Mode (live)", color = Color.LightGray, fontSize = 13.sp)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            JoystickInputMapper.Mode.entries.forEach { mode ->
                                FilterChip(
                                    selected = joystickMode == mode,
                                    onClick = { onJoystickChange(mode) },
                                    label = {
                                        Text(
                                            if (mode == JoystickInputMapper.Mode.MAP_PAN) "4-Way Pan" else "Media Keys",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            fontSize = 12.sp,
                                        )
                                    },
                                )
                            }
                        }
                        Text(
                            text = "Map: L/R scroll focus, Down clicks. Press Center once for 4-way map pan / arrows.",
                            color = Color.Gray,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }

        if (source == DashProjectionService.ProjectionSource.ANDROID_AUTO) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenAndroidAutoSettings,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("AA Head Unit")
                }
                OutlinedButton(
                    onClick = onOpenWifiSettings,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Wi-Fi Panel")
                }
            }
        }

        val needsMedia = source != DashProjectionService.ProjectionSource.ANDROID_AUTO && selectedMediaUri.isNullOrBlank()
        Button(
            onClick = {
                if (snapshot.running) onStop() else onStart()
            },
            enabled = snapshot.running || !needsMedia,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (snapshot.running) Color(0xFFB3261E) else HanleAmber,
                contentColor = if (snapshot.running) Color.White else Color.Black,
            ),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text(
                text = when {
                    snapshot.running -> "STOP PROJECTION"
                    needsMedia -> "PICK A FILE FIRST"
                    else -> "START PROJECTION"
                },
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
            )
        }
    }
}

@Composable
private fun LogsTabContent(
    logs: List<String>,
    onClear: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()

    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("DIAGNOSTICS", color = HanleAmber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
                Text("Live Logs", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(logs.joinToString("\n")))
                    },
                    enabled = logs.isNotEmpty(),
                ) {
                    Text("Copy")
                }
                OutlinedButton(
                    onClick = onClear,
                    enabled = logs.isNotEmpty(),
                ) {
                    Text("Clear")
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFF0A0A09), RoundedCornerShape(12.dp))
                .border(1.dp, Color(0xFF2B2A26), RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (logs.isEmpty()) {
                item {
                    Text(
                        text = "No log events yet. Start projection on the Home tab to inspect Wi-Fi, K1G, and Android Auto logs.",
                        color = Color.Gray,
                        fontSize = 12.sp,
                    )
                }
            } else {
                items(logs.reversed()) { line ->
                    Text(
                        text = line,
                        color = Color(0xFFD6D3C9),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoTabContent(
    rideReadiness: RideReadiness,
    onRequestBatteryUnrestricted: () -> Unit,
    onRequestFineLocation: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onOpenMapsSettings: () -> Unit,
    onOpenAndroidAutoSettings: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("ABOUT", color = HanleAmber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
        Text("Himalayan Dash", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)

        Card(
            colors = CardDefaults.cardColors(containerColor = CardBg),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                InfoRow("Version", "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
                HorizontalDivider(color = Color(0xFF2B2A26))
                InfoRow("Creators", "Aalzomaniac + Gemini")
                HorizontalDivider(color = Color(0xFF2B2A26))
                InfoRow("Target Bike", "Royal Enfield Himalayan 450 (Tripper Dash)")
                HorizontalDivider(color = Color(0xFF2B2A26))
                InfoRow("License", "GNU AGPL v3.0")
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = CardBg),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "Ride Readiness Check (Lock Screen & 3D Map)",
                    color = HanleAmber,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                CheckRow(
                    label = "Precise Location",
                    ok = rideReadiness.fineLocationGranted,
                    okText = "Granted",
                    warnText = "Missing",
                    actionLabel = "Allow",
                    onAction = onRequestFineLocation,
                )
                HorizontalDivider(color = Color(0xFF2B2A26))
                CheckRow(
                    label = "Background Location",
                    ok = rideReadiness.backgroundLocationGranted,
                    okText = "All the time",
                    warnText = "While in use",
                    actionLabel = "Fix",
                    onAction = onOpenAppSettings,
                )
                HorizontalDivider(color = Color(0xFF2B2A26))
                CheckRow(
                    label = "Phone GPS",
                    ok = rideReadiness.gpsEnabled,
                    okText = "ON",
                    warnText = "OFF",
                    actionLabel = "Open",
                    onAction = onOpenLocationSettings,
                )
                HorizontalDivider(color = Color(0xFF2B2A26))
                CheckRow(
                    label = "Battery Optimization",
                    ok = rideReadiness.batteryUnrestricted,
                    okText = "Unrestricted",
                    warnText = "Optimized",
                    actionLabel = "Allow",
                    onAction = onRequestBatteryUnrestricted,
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = CardBg),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Google Maps 3D Drive Mode Checklist",
                    color = Color.LightGray,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "• In Google Maps → Settings → Navigation settings, turn OFF \"Keep map north up\".\n" +
                        "• Set Google Maps Location to \"Allow all the time\" + \"Precise location\".\n" +
                        "• Set Google Maps & Android Auto Battery to \"Unrestricted\".\n" +
                        "• Tap \"Start\" on a route and start riding to switch from top-down view to 3D heading-up drive mode.",
                    color = Color.Gray,
                    fontSize = 12.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenMapsSettings,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Maps Info", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onOpenAndroidAutoSettings,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("AA Settings", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = CardBg),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("GitHub Repository", color = Color.LightGray, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(GITHUB_URL, color = HanleAmber, fontSize = 13.sp)
                OutlinedButton(
                    onClick = { onOpenUrl(GITHUB_URL) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Open on GitHub")
                }
            }
        }
    }
}

@Composable
private fun CheckRow(
    label: String,
    ok: Boolean,
    okText: String,
    warnText: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(
                text = if (ok) okText else warnText,
                color = if (ok) ActiveGreen else HanleAmber,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (!ok) {
            OutlinedButton(onClick = onAction) {
                Text(actionLabel, color = HanleAmber, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Color.Gray, fontSize = 13.sp)
        Spacer(Modifier.width(16.dp))
        Text(
            text = value,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun PipelineStatusCard(
    snapshot: DashProjectionService.PipelineSnapshot,
    selectedSource: DashProjectionService.ProjectionSource,
) {
    val wifiText = when (snapshot.wifiStatus) {
        DashWifiConnector.WifiStatus.Disconnected -> "Idle"
        DashWifiConnector.WifiStatus.Connecting -> "Connecting"
        is DashWifiConnector.WifiStatus.Connected -> "Linked"
        is DashWifiConnector.WifiStatus.Failed -> "Failed"
    }
    val activeSource = if (snapshot.running) snapshot.source else selectedSource
    val sourceText = when (activeSource) {
        DashProjectionService.ProjectionSource.ANDROID_AUTO -> snapshot.aaState.name
        DashProjectionService.ProjectionSource.IMAGE -> if (snapshot.running) "IMAGE" else "READY"
        DashProjectionService.ProjectionSource.VIDEO -> if (snapshot.running) "VIDEO" else "READY"
    }
    val sourceOk = when (activeSource) {
        DashProjectionService.ProjectionSource.ANDROID_AUTO -> snapshot.aaState == AapClient.State.ACTIVE
        DashProjectionService.ProjectionSource.IMAGE,
        DashProjectionService.ProjectionSource.VIDEO -> snapshot.running
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = CardBg),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            StatusColumn("Dash Wi-Fi", wifiText, snapshot.wifiStatus is DashWifiConnector.WifiStatus.Connected)
            StatusColumn("K1G Dash", snapshot.dashState.name, snapshot.dashState == DashSession.State.STREAMING)
            StatusColumn(activeSource.label, sourceText, sourceOk)
        }
    }
}

@Composable
private fun StatusColumn(label: String, value: String, ok: Boolean) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(label, color = Color.Gray, fontSize = 11.sp)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            color = if (ok) ActiveGreen else Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StatusDot(active: Boolean) {
    Box(
        modifier = Modifier
            .size(14.dp)
            .background(if (active) ActiveGreen else Color(0xFF47453F), CircleShape)
    )
}
