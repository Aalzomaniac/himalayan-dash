package com.himalayandash.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.himalayandash.app.service.DashProjectionService

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("himalayan_dash_prefs", Context.MODE_PRIVATE)

        setContent {
            val snapshot by DashProjectionService.snapshot.collectAsStateWithLifecycle()

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { _ -> }

            DashHomeScreen(
                snapshot = snapshot,
                initialSsid = prefs.getString("ssid", "RE_DASH_") ?: "RE_DASH_",
                initialPassword = prefs.getString("password", "") ?: "",
                initialFps = prefs.getInt("fps", 4),
                initialZoomCircle = prefs.getBoolean("zoom_circle", true),
                onStart = { ssid, password, fps, zoomCircle ->
                    prefs.edit()
                        .putString("ssid", ssid)
                        .putString("password", password)
                        .putInt("fps", fps)
                        .putBoolean("zoom_circle", zoomCircle)
                        .apply()

                    val missing = missingPermissions()
                    if (missing.isNotEmpty()) {
                        permissionLauncher.launch(missing.toTypedArray())
                    }
                    DashProjectionService.start(this, ssid, password, fps, zoomCircle)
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
        val launch = packageManager.getLaunchIntentForPackage(aaPkg)
        if (launch != null) {
            startActivity(launch)
        } else {
            val market = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$aaPkg"))
            runCatching { startActivity(market) }
        }
    }
}
