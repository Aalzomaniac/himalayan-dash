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
import com.himalayandash.app.dash.DashWifiConnector
import com.himalayandash.app.service.DashProjectionService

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

            DashHomeScreen(
                snapshot = snapshot,
                initialSsid = savedSsid,
                initialPassword = savedPassword,
                initialFps = prefs.getInt("fps", 4),
                initialZoomCircle = prefs.getBoolean("zoom_circle", true),
                onScanDash = {
                    val missing = missingPermissions()
                    if (missing.isNotEmpty()) {
                        permissionLauncher.launch(missing.toTypedArray())
                        null
                    } else {
                        DashWifiConnector(this) {}.findStrongestDashSsid()
                    }
                },
                onStart = { ssid, password, fps, zoomCircle ->
                    val cleanSsid = ssid.trim().ifEmpty { DashWifiConnector.DEFAULT_PREFIX }
                    val cleanPassword = password.ifEmpty { DashWifiConnector.DEFAULT_PASSWORD }
                    prefs.edit()
                        .putString("ssid", cleanSsid)
                        .putString("password", cleanPassword)
                        .putInt("fps", fps)
                        .putBoolean("zoom_circle", zoomCircle)
                        .apply()

                    val missing = missingPermissions()
                    if (missing.isNotEmpty()) {
                        permissionLauncher.launch(missing.toTypedArray())
                    }
                    DashProjectionService.start(this, cleanSsid, cleanPassword, fps, zoomCircle)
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
