package com.himalayandash.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.roundToInt

private val MapAmber = Color(0xFFE8A317)
private val MapCardBg = Color(0xFF1D1C19)
private val MapGreen = Color(0xFF3DDC84)

@SuppressLint("SetJavaScriptEnabled", "MissingPermission")
@Composable
fun MapTabContent() {
    val context = LocalContext.current
    var destinationQuery by remember { mutableStateOf("") }
    var currentLocation by remember { mutableStateOf<Location?>(null) }
    var pinnedCoords by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageLoaded by remember { mutableStateOf(false) }

    val hasFineLocation = remember {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    // Track live GPS while the Map tab is open
    DisposableEffect(hasFineLocation) {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                currentLocation = location
                if (pageLoaded) {
                    val bearing = if (location.hasBearing()) location.bearing else -1f
                    webViewRef?.evaluateJavascript(
                        "window.updateRider && window.updateRider(${location.latitude}, ${location.longitude}, $bearing);",
                        null,
                    )
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }

        if (hasFineLocation && lm != null) {
            runCatching {
                val last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (last != null) currentLocation = last
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_500L, 1f, listener, Looper.getMainLooper())
                }
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 4_000L, 5f, listener, Looper.getMainLooper())
                }
            }
        }

        onDispose {
            runCatching { lm?.removeUpdates(listener) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("NAVIGATION", color = MapAmber, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
                Text("Map (OpenStreetMap)", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            }
            val loc = currentLocation
            if (loc != null) {
                val kmh = if (loc.hasSpeed()) (loc.speed * 3.6f).roundToInt() else 0
                val hdg = if (loc.hasBearing()) "${loc.bearing.roundToInt()}°" else "—"
                Text(
                    text = "$kmh km/h  •  $hdg",
                    color = MapGreen,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = destinationQuery,
                onValueChange = { destinationQuery = it },
                placeholder = { Text("Search destination...") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    val q = destinationQuery.trim()
                    if (q.isNotEmpty()) {
                        launchGoogleMapsNav(context, q)
                    } else {
                        openGoogleMaps(context)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = MapAmber, contentColor = Color.Black),
            ) {
                Text(if (destinationQuery.isBlank()) "Maps" else "Go", fontWeight = FontWeight.Bold)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF0E1116)),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                pageLoaded = true
                                val loc = currentLocation
                                if (loc != null) {
                                    val bearing = if (loc.hasBearing()) loc.bearing else -1f
                                    view?.evaluateJavascript(
                                        "window.updateRider && window.updateRider(${loc.latitude}, ${loc.longitude}, $bearing, true);",
                                        null,
                                    )
                                }
                            }
                        }
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onMapTap(lat: Double, lon: Double) {
                                    pinnedCoords = lat to lon
                                }
                            },
                            "AndroidMap",
                        )
                        val initLat = currentLocation?.latitude ?: 10.8505
                        val initLon = currentLocation?.longitude ?: 76.2711
                        loadDataWithBaseURL(
                            "https://openstreetmap.org/",
                            buildOsmHtml(initLat, initLon),
                            "text/html",
                            "UTF-8",
                            null,
                        )
                        webViewRef = this
                    }
                },
            )

            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val loc = currentLocation ?: return@OutlinedButton
                        val bearing = if (loc.hasBearing()) loc.bearing else -1f
                        webViewRef?.evaluateJavascript(
                            "window.recenterRider && window.recenterRider(${loc.latitude}, ${loc.longitude}, $bearing);",
                            null,
                        )
                    },
                ) {
                    Text("Center")
                }
            }
        }

        val pin = pinnedCoords
        if (pin != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MapCardBg),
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
                        Text("Dropped Pin", color = MapAmber, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = String.format(Locale.US, "%.5f, %.5f", pin.first, pin.second),
                            color = Color.White,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(
                        onClick = {
                            launchGoogleMapsNav(context, "${pin.first},${pin.second}")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MapAmber, contentColor = Color.Black),
                    ) {
                        Text("Navigate", fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            Text(
                text = "Tap anywhere on the map to drop a pin and launch turn-by-turn 3D navigation in Google Maps (projects to dash via Android Auto).",
                color = Color.Gray,
                fontSize = 11.sp,
            )
        }
    }
}

private fun launchGoogleMapsNav(context: Context, query: String) {
    val uri = Uri.parse("google.navigation:q=${Uri.encode(query)}&mode=d")
    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
        setPackage("com.google.android.apps.maps")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        val fallback = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(query)}&travelmode=driving"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(fallback) }
    }
}

private fun openGoogleMaps(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (intent != null) {
        runCatching { context.startActivity(intent) }
    } else {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

private fun buildOsmHtml(initLat: Double, initLon: Double): String = """
<!doctype html>
<html>
<head>
  <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
  <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" />
  <style>
    html, body, #map { margin: 0; padding: 0; width: 100%; height: 100%; background: #0e1116; }
    .rider-dot {
      width: 16px; height: 16px; border-radius: 50%;
      background: #E8A317; border: 3px solid #ffffff;
      box-shadow: 0 0 10px rgba(232,163,23,0.9);
    }
  </style>
</head>
<body>
  <div id="map"></div>
  <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
  <script>
    const map = L.map('map', { zoomControl: true }).setView([$initLat, $initLon], 14);
    L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: '&copy; OpenStreetMap'
    }).addTo(map);

    let riderMarker = null;
    let pinMarker = null;
    let follow = true;

    map.on('dragstart', () => { follow = false; });

    map.on('click', (e) => {
      const { lat, lng } = e.latlng;
      if (pinMarker) pinMarker.setLatLng([lat, lng]);
      else pinMarker = L.marker([lat, lng]).addTo(map);
      if (window.AndroidMap && window.AndroidMap.onMapTap) {
        window.AndroidMap.onMapTap(lat, lng);
      }
    });

    window.updateRider = (lat, lon, bearing, forceCenter) => {
      if (!riderMarker) {
        riderMarker = L.marker([lat, lon], {
          icon: L.divIcon({ className: 'rider-dot', iconSize: [16, 16], iconAnchor: [8, 8] })
        }).addTo(map);
      } else {
        riderMarker.setLatLng([lat, lon]);
      }
      if (follow || forceCenter) {
        map.setView([lat, lon], Math.max(map.getZoom(), 15), { animate: true });
      }
    };

    window.recenterRider = (lat, lon, bearing) => {
      follow = true;
      window.updateRider(lat, lon, bearing, true);
    };
  </script>
</body>
</html>
""".trimIndent()
