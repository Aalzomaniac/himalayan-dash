package com.himalayandash.app.dash

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.PatternMatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Joins the Himalayan 450 Tripper Dash Wi-Fi using WifiNetworkSpecifier without calling
 * bindProcessToNetwork(), keeping cellular data intact for Maps/Waze routing.
 */
class DashWifiConnector(
    context: Context,
    private val onLog: (String) -> Unit,
) {
    sealed interface WifiStatus {
        data object Disconnected : WifiStatus
        data object Connecting : WifiStatus
        data class Connected(val network: Network) : WifiStatus
        data class Failed(val reason: String) : WifiStatus
    }

    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private val _status = MutableStateFlow<WifiStatus>(WifiStatus.Disconnected)
    val status: StateFlow<WifiStatus> = _status.asStateFlow()

    @Volatile
    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    fun isWifiEnabled(): Boolean = wifiManager.isWifiEnabled

    fun connect(ssid: String, passphrase: String) {
        disconnect()
        if (!isWifiEnabled()) {
            _status.value = WifiStatus.Failed("Phone Wi-Fi is turned off")
            onLog("Wi-Fi: disabled on phone")
            return
        }

        val cleanSsid = ssid.trim()
        if (cleanSsid.isEmpty()) {
            _status.value = WifiStatus.Failed("Dash Wi-Fi SSID is empty")
            return
        }

        _status.value = WifiStatus.Connecting
        onLog("Wi-Fi: requesting dash network '$cleanSsid'...")

        val specifierBuilder = WifiNetworkSpecifier.Builder()
        if (cleanSsid.endsWith("*")) {
            specifierBuilder.setSsidPattern(PatternMatcher(cleanSsid.dropLast(1), PatternMatcher.PATTERN_PREFIX))
        } else {
            specifierBuilder.setSsid(cleanSsid)
        }
        if (passphrase.isNotEmpty()) {
            specifierBuilder.setWpa2Passphrase(passphrase)
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifierBuilder.build())
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                onLog("Wi-Fi: connected to dash network")
                _status.value = WifiStatus.Connected(network)
            }

            override fun onUnavailable() {
                onLog("Wi-Fi: dash network unavailable / cancelled")
                _status.value = WifiStatus.Failed("Dash Wi-Fi unavailable or declined")
            }

            override fun onLost(network: Network) {
                onLog("Wi-Fi: dash network lost")
                _status.value = WifiStatus.Disconnected
            }
        }

        activeCallback = callback
        cm.requestNetwork(request, callback, 30_000)
    }

    fun disconnect() {
        val cb = activeCallback
        activeCallback = null
        if (cb != null) {
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
        _status.value = WifiStatus.Disconnected
    }
}
