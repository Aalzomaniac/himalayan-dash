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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.himalayandash.app.aa.AapClient
import com.himalayandash.app.aa.JoystickInputMapper
import com.himalayandash.app.dash.DashSession
import com.himalayandash.app.dash.DashWifiConnector
import com.himalayandash.app.service.DashProjectionService
import com.himalayandash.app.video.GlRoundCompositor

private val HanleAmber = Color(0xFFE8A317)
private val SlateBg = Color(0xFF121210)
private val CardBg = Color(0xFF1D1C19)
private val ActiveGreen = Color(0xFF3DDC84)

@Composable
fun DashHomeScreen(
    snapshot: DashProjectionService.PipelineSnapshot,
    initialSsid: String,
    initialPassword: String,
    initialFps: Int,
    initialFitMode: GlRoundCompositor.FitMode,
    initialJoystickMode: JoystickInputMapper.Mode,
    onScanDash: () -> String?,
    onOptionsChanged: (GlRoundCompositor.FitMode, JoystickInputMapper.Mode) -> Unit,
    onStart: (ssid: String, password: String, fps: Int, fitMode: GlRoundCompositor.FitMode, joystickMode: JoystickInputMapper.Mode) -> Unit,
    onStop: () -> Unit,
    onOpenAndroidAutoSettings: () -> Unit,
    onOpenWifiSettings: () -> Unit,
) {
    var ssid by remember { mutableStateOf(initialSsid) }
    var password by remember { mutableStateOf(initialPassword) }
    var fps by remember { mutableIntStateOf(initialFps) }
    var fitMode by remember { mutableStateOf(initialFitMode) }
    var joystickMode by remember { mutableStateOf(initialJoystickMode) }
    val logListState = rememberLazyListState()

    LaunchedEffect(snapshot.logs.size) {
        if (snapshot.logs.isNotEmpty()) {
            logListState.scrollToItem(0)
        }
    }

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
        Surface(modifier = Modifier.fillMaxSize(), color = SlateBg) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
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

                PipelineStatusCard(snapshot)

                Card(
                    colors = CardDefaults.cardColors(containerColor = CardBg),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = ssid,
                                onValueChange = { ssid = it },
                                label = { Text("Dash Wi-Fi SSID or prefix (RE_)") },
                                singleLine = true,
                                enabled = !snapshot.running,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = {
                                    onScanDash()?.let { found -> ssid = found }
                                },
                                enabled = !snapshot.running,
                            ) {
                                Text("Scan")
                            }
                        }
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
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
                            Text("Stream rate", color = Color.LightGray, fontSize = 14.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(4, 6).forEach { choice ->
                                    FilterChip(
                                        selected = fps == choice,
                                        onClick = { if (!snapshot.running) fps = choice },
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
                                        onClick = {
                                            fitMode = mode
                                            onOptionsChanged(fitMode, joystickMode)
                                        },
                                        label = {
                                            Text(mode.label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                                        },
                                    )
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Joystick Mode (live)", color = Color.LightGray, fontSize = 13.sp)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                JoystickInputMapper.Mode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = joystickMode == mode,
                                        onClick = {
                                            joystickMode = mode
                                            onOptionsChanged(fitMode, joystickMode)
                                        },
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

                Button(
                    onClick = {
                        if (snapshot.running) onStop() else onStart(ssid, password, fps, fitMode, joystickMode)
                    },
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
                        text = if (snapshot.running) "STOP PROJECTION" else "START PROJECTION",
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                    )
                }

                Text(
                    text = "Live Diagnostics",
                    color = Color.Gray,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )

                LazyColumn(
                    state = logListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .background(Color(0xFF0A0A09), RoundedCornerShape(12.dp))
                        .border(1.dp, Color(0xFF2B2A26), RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(snapshot.logs.reversed()) { line ->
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
}

@Composable
private fun PipelineStatusCard(snapshot: DashProjectionService.PipelineSnapshot) {
    val wifiText = when (val w = snapshot.wifiStatus) {
        DashWifiConnector.WifiStatus.Disconnected -> "Idle"
        DashWifiConnector.WifiStatus.Connecting -> "Connecting"
        is DashWifiConnector.WifiStatus.Connected -> "Linked"
        is DashWifiConnector.WifiStatus.Failed -> "Failed"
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
            StatusColumn("Android Auto", snapshot.aaState.name, snapshot.aaState == AapClient.State.ACTIVE)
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
