package com.himalayandash.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.himalayandash.app.aa.JoystickInputMapper
import com.himalayandash.app.dash.DashWifiConnector
import com.himalayandash.app.service.DashProjectionService
import com.himalayandash.app.video.GlRoundCompositor

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("himalayan_dash_prefs", Context.MODE_PRIVATE)

        setContent {
            val snapshot by DashProjectionService.snapshot.collectAsStateWithLifecycle()

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { _ -> }

            LaunchedEffect(Unit) {
                val missing = missingPermissions()
                if (missing.isNotEmpty()) {
                    permissionLauncher.launch(missing.toTypedArray())
                }
            }

            val savedSsid = prefs.getString("ssid", "")?.trim().orEmpty()
                .ifEmpty { DashWifiConnector.DEFAULT_PREFIX }
            val savedPassword = prefs.getString("password", "")
                ?.ifEmpty { DashWifiConnector.DEFAULT_PASSWORD }
                ?: DashWifiConnector.DEFAULT_PASSWORD

            val savedFit = runCatching {
                GlRoundCompositor.FitMode.valueOf(prefs.getString("fit_mode", GlRoundCompositor.FitMode.CIRCLE_FIT.name).orEmpty())
            }.getOrDefault(GlRoundCompositor.FitMode.CIRCLE_FIT)
            val savedJoystick = runCatching {
                JoystickInputMapper.Mode.valueOf(prefs.getString("joystick_mode", JoystickInputMapper.Mode.MAP_PAN.name).orEmpty())
            }.getOrDefault(JoystickInputMapper.Mode.MAP_PAN)

            DashHomeScreen(
                snapshot = snapshot,
                initialSsid = savedSsid,
                initialPassword = savedPassword,
                initialFps = prefs.getInt("fps", 4),
                initialFitMode = savedFit,
                initialJoystickMode = savedJoystick,
                onScanDash = {
                    val missing = missingPermissions()
                    if (missing.isNotEmpty()) {
                        permissionLauncher.launch(missing.toTypedArray())
                        null
                    } else {
                        DashWifiConnector(this) {}.findStrongestDashSsid()
                    }
                },
                onOptionsChanged = { fitMode, joystickMode ->
                    prefs.edit()
                        .putString("fit_mode", fitMode.name)
                        .putString("joystick_mode", joystickMode.name)
                        .apply()
                    if (snapshot.running) {
                        DashProjectionService.updateOptions(this, fitMode, joystickMode)
                    }
                },
                onStart = { ssid, password, fps, fitMode, joystickMode ->
                    val cleanSsid = ssid.trim().ifEmpty { DashWifiConnector.DEFAULT_PREFIX }
                    val cleanPassword = password.ifEmpty { DashWifiConnector.DEFAULT_PASSWORD }
                    prefs.edit()
                        .putString("ssid", cleanSsid)
                        .putString("password", cleanPassword)
                        .putInt("fps", fps)
                        .putString("fit_mode", fitMode.name)
                        .putString("joystick_mode", joystickMode.name)
                        .apply()

                    val missing = missingPermissions()
                    if (missing.isNotEmpty()) {
                        permissionLauncher.launch(missing.toTypedArray())
                    }
                    DashProjectionService.start(this, cleanSsid, cleanPassword, fps, fitMode, joystickMode)
                },
                onStop = {
                    DashProjectionService.stop(this)
                },
                onOpenAndroidAutoSettings = {
                    openAndroidAutoSettings()
                },
                onOpenWifiSettings = {
                    startActivity(Intent(Settings.Panel.ACTION_WIFI))
                },
            )
        }
    }

    private fun missingPermissions(): List<String> {
        val required = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        return required.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    private fun openAndroidAutoSettings() {
        val aaPkg = "com.google.android.projection.gearhead"
        val aaSettings = Intent()
            .setClassName(aaPkg, "$aaPkg.companion.settings.DefaultSettingsActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(aaSettings)
        } catch (_: ActivityNotFoundException) {
            val details = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$aaPkg"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(details) }
        } catch (_: SecurityException) {
            val details = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$aaPkg"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(details) }
        }
    }
}
