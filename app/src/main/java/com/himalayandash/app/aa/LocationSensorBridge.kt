package com.himalayandash.app.aa

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import com.andrerinas.headunitrevived.aap.protocol.proto.Sensors
import kotlin.math.roundToInt

/**
 * Feeds live GPS location, speed, and riding heading (bearing) into Android Auto's
 * sensor channel so the map stays locked to the bike and auto-aligns to the bike's
 * direction even when the phone screen is locked in a pocket.
 */
class LocationSensorBridge(
    private val context: Context,
    private val onLocation: (Sensors.SensorBatch.LocationData) -> Unit,
    private val onCompass: (Sensors.SensorBatch.CompassData) -> Unit,
    private val onSpeed: (Sensors.SensorBatch.SpeedData) -> Unit = {},
    private val onLog: (String) -> Unit,
) {
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    @Volatile private var running = false
    @Volatile private var sendLocation = false
    @Volatile private var sendCompass = false
    @Volatile private var sendSpeed = false
    @Volatile private var lastValidLocation: Location? = null
    @Volatile private var lastBearingDeg: Float? = null

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocation(location)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun enableLocationStream(enabled: Boolean) {
        sendLocation = enabled
        if (enabled) {
            startIfNeeded()
            lastValidLocation?.let { emitLocation(it) }
        }
    }

    fun enableCompassStream(enabled: Boolean) {
        sendCompass = enabled
        if (enabled) {
            startIfNeeded()
            lastBearingDeg?.let { emitCompass(it) }
        }
    }

    fun enableSpeedStream(enabled: Boolean) {
        sendSpeed = enabled
        if (enabled) {
            startIfNeeded()
            lastValidLocation?.let { emitSpeed(it) }
        }
    }

    @SuppressLint("MissingPermission")
    fun startIfNeeded() {
        if (running || !hasLocationPermission()) return
        val lm = locationManager ?: return
        running = true
        runCatching {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1_000L,
                    0f,
                    listener,
                    Looper.getMainLooper(),
                )
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    3_000L,
                    5f,
                    listener,
                    Looper.getMainLooper(),
                )
            }
            val lastGps = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            val lastNet = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            val best = when {
                lastGps != null && lastNet != null ->
                    if (lastGps.time >= lastNet.time) lastGps else lastNet
                else -> lastGps ?: lastNet
            }
            best?.let { handleLocation(it) }
            onLog("GPS: active location & bearing bridge started")
        }.onFailure { err ->
            running = false
            onLog("GPS: failed to start (${err.message})")
        }
    }

    fun stop() {
        sendLocation = false
        sendCompass = false
        sendSpeed = false
        if (!running) return
        running = false
        runCatching { locationManager?.removeUpdates(listener) }
        lastValidLocation = null
    }

    private fun handleLocation(location: Location) {
        val prev = lastValidLocation
        val movedMeters = if (prev != null) prev.distanceTo(location) else 0f

        // Compute stable bike heading from GPS course (ignore noisy phone magnetometer in pocket).
        val computedBearing: Float? = when {
            location.hasBearing() && (!location.hasSpeed() || location.speed >= 0.8f) ->
                normalizeDegrees(location.bearing)
            prev != null && movedMeters >= 3.0f ->
                normalizeDegrees(prev.bearingTo(location))
            else -> lastBearingDeg
        }
        if (computedBearing != null) {
            lastBearingDeg = computedBearing
        }
        lastValidLocation = location

        if (sendLocation) {
            emitLocation(location)
        }
        if (sendCompass && computedBearing != null) {
            emitCompass(computedBearing)
        }
        if (sendSpeed) {
            emitSpeed(location)
        }
    }

    private fun emitLocation(loc: Location) {
        val builder = Sensors.SensorBatch.LocationData.newBuilder()
            .setTimestamp(loc.time.coerceAtLeast(System.currentTimeMillis()))
            .setLatitude((loc.latitude * 1e7).roundToInt())
            .setLongitude((loc.longitude * 1e7).roundToInt())
            .setAccuracy((loc.accuracy.coerceAtLeast(1f) * 1000f).roundToInt())
        if (loc.hasAltitude()) {
            builder.setAltitude((loc.altitude * 100.0).roundToInt())
        }
        if (loc.hasSpeed()) {
            builder.setSpeed((loc.speed.coerceAtLeast(0f) * 1000f).roundToInt())
        }
        lastBearingDeg?.let { b ->
            builder.setBearing((normalizeDegrees(b) * 1_000_000f).roundToInt())
        }
        onLocation(builder.build())
    }

    private fun emitCompass(bearingDeg: Float) {
        val norm = normalizeDegrees(bearingDeg)
        val compass = Sensors.SensorBatch.CompassData.newBuilder()
            .setBearingE6((norm * 1_000_000f).roundToInt())
            .setPitchE6(0)
            .setRollE6(0)
            .build()
        onCompass(compass)
    }

    private fun emitSpeed(loc: Location) {
        val speedMs = if (loc.hasSpeed()) loc.speed.coerceAtLeast(0f) else 0f
        val speed = Sensors.SensorBatch.SpeedData.newBuilder()
            .setSpeedE6((speedMs * 1_000_000f).roundToInt())
            .build()
        onSpeed(speed)
    }

    private fun normalizeDegrees(deg: Float): Float {
        val mod = deg % 360f
        return if (mod < 0f) mod + 360f else mod
    }
}
