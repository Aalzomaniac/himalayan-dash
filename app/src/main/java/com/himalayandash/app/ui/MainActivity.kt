package com.himalayandash.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.himalayandash.app.aa.JoystickInputMapper
import com.himalayandash.app.dash.DashWifiConnector
import com.himalayandash.app.service.DashProjectionService
import com.himalayandash.app.video.GlRoundCompositor

class MainActivity : ComponentActivity() {

    private val refreshBatteryState = mutableStateOf(false)
    private val refreshReadinessState = mutableStateOf(RideReadiness())

    override fun onResume() {
        super.onResume()
        refreshBatteryState.value = isBatteryUnrestricted()
        refreshReadinessState.value = readRideReadiness()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("himalayan_dash_prefs", Context.MODE_PRIVATE)
        refreshBatteryState.value = isBatteryUnrestricted()
        refreshReadinessState.value = readRideReadiness()

        setContent {
            val snapshot by DashProjectionService.snapshot.collectAsStateWithLifecycle()
            val batteryUnrestricted by refreshBatteryState
            val rideReadiness by refreshReadinessState

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { _ ->
                refreshReadinessState.value = readRideReadiness()
            }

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
            val savedSource = runCatching {
                DashProjectionService.ProjectionSource.valueOf(
                    prefs.getString("source", DashProjectionService.ProjectionSource.ANDROID_AUTO.name).orEmpty()
                )
            }.getOrDefault(DashProjectionService.ProjectionSource.ANDROID_AUTO)

            var selectedMediaUri by remember { mutableStateOf(prefs.getString("media_uri", null)) }
            var selectedMediaLabel by remember { mutableStateOf(prefs.getString("media_label", null)) }

            val imagePicker = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    runCatching {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val label = resolveDisplayName(uri) ?: "Selected image"
                    selectedMediaUri = uri.toString()
                    selectedMediaLabel = label
                    prefs.edit()
                        .putString("media_uri", selectedMediaUri)
                        .putString("media_label", label)
                        .apply()
                }
            }

            val videoPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    runCatching {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val label = resolveDisplayName(uri) ?: "Selected video"
                    selectedMediaUri = uri.toString()
                    selectedMediaLabel = label
                    prefs.edit()
                        .putString("media_uri", selectedMediaUri)
                        .putString("media_label", label)
                        .apply()
                }
            }

            DashHomeScreen(
                snapshot = snapshot,
                initialSsid = savedSsid,
                initialPassword = savedPassword,
                initialFps = prefs.getInt("fps", 4),
                initialFitMode = savedFit,
                initialJoystickMode = savedJoystick,
                initialSource = savedSource,
                selectedMediaUri = selectedMediaUri,
                selectedMediaLabel = selectedMediaLabel,
                batteryUnrestricted = batteryUnrestricted,
                rideReadiness = rideReadiness,
                onPickImage = { imagePicker.launch(arrayOf("image/*")) },
                onPickVideo = { videoPicker.launch(arrayOf("video/*")) },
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
                onSourceChanged = { source ->
                    prefs.edit().putString("source", source.name).apply()
                },
                onStart = { ssid, password, fps, fitMode, joystickMode, source ->
                    val cleanSsid = ssid.trim().ifEmpty { DashWifiConnector.DEFAULT_PREFIX }
                    val cleanPassword = password.ifEmpty { DashWifiConnector.DEFAULT_PASSWORD }
                    prefs.edit()
                        .putString("ssid", cleanSsid)
                        .putString("password", cleanPassword)
                        .putInt("fps", fps)
                        .putString("fit_mode", fitMode.name)
                        .putString("joystick_mode", joystickMode.name)
                        .putString("source", source.name)
                        .apply()

                    val missing = missingPermissions()
                    if (missing.isNotEmpty()) {
                        permissionLauncher.launch(missing.toTypedArray())
                    }
                    DashProjectionService.start(
                        this,
                        cleanSsid,
                        cleanPassword,
                        fps,
                        fitMode,
                        joystickMode,
                        source,
                        selectedMediaUri,
                    )
                },
                onStop = {
                    DashProjectionService.stop(this)
                },
                onClearLogs = {
                    DashProjectionService.clearLogs()
                },
                onOpenAndroidAutoSettings = {
                    openAndroidAutoSettings()
                },
                onOpenWifiSettings = {
                    startActivity(Intent(Settings.Panel.ACTION_WIFI))
                },
                onRequestBatteryUnrestricted = {
                    requestBatteryUnrestricted()
                },
                onRequestFineLocation = {
                    permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
                },
                onOpenAppSettings = {
                    openAppDetails(packageName)
                },
                onOpenLocationSettings = {
                    runCatching { startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                },
                onOpenMapsSettings = {
                    openAppDetails("com.google.android.apps.maps")
                },
                onOpenUrl = { url ->
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                },
            )
        }
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else {
                null
            }
        }
    }.getOrNull()

    private fun isBatteryUnrestricted(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun readRideReadiness(): RideReadiness {
        val fineGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val bgGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            fineGranted
        }
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val gpsEnabled = runCatching { lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true }.getOrDefault(false)
        return RideReadiness(
            fineLocationGranted = fineGranted,
            backgroundLocationGranted = bgGranted,
            gpsEnabled = gpsEnabled,
            batteryUnrestricted = isBatteryUnrestricted(),
        )
    }

    private fun openAppDetails(targetPackage: String) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$targetPackage"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryUnrestricted() {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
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
