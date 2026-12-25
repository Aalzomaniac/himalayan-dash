package com.himalayandash.app.dash

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.PatternMatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Joins the Himalayan 450 Tripper Dash Wi-Fi (`RE_...`, default passphrase `12345678`)
 * using WifiNetworkSpecifier without bindProcessToNetwork(), keeping cellular data intact.
 */
class DashWifiConnector(
    context: Context,
    private val onLog: (String) -> Unit,
) {
    sealed interface WifiStatus {
        data object Disconnected : WifiStatus
        data object Connecting : WifiStatus
        data class Connected(val network: Network, val resolvedSsid: String) : WifiStatus
        data class Failed(val reason: String) : WifiStatus
    }

    companion object {
        const val DEFAULT_PREFIX = "RE_"
        const val DEFAULT_PASSWORD = "12345678"
        private const val UNKNOWN_SSID = "<unknown ssid>"
    }

    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private val _status = MutableStateFlow<WifiStatus>(WifiStatus.Disconnected)
    val status: StateFlow<WifiStatus> = _status.asStateFlow()

    @Volatile
    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    fun isWifiEnabled(): Boolean = wifiManager.isWifiEnabled

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun findStrongestDashSsid(prefix: String = DEFAULT_PREFIX): String? {
        val cleanPrefix = prefix.trim().removeSuffix("*")
        if (cleanPrefix.isEmpty()) return null
        return runCatching {
            wifiManager.scanResults
                .asSequence()
                .mapNotNull { r ->
                    val name = normalizeSsid(r.SSID)
                    if (name.length > DEFAULT_PREFIX.length && name.startsWith(cleanPrefix)) name to r.level else null
                }
                .maxByOrNull { it.second }
                ?.first
        }.getOrNull()
    }

    fun connect(ssidOrPrefix: String, passphrase: String) {
        disconnect()
        if (!isWifiEnabled()) {
            _status.value = WifiStatus.Failed("Phone Wi-Fi is turned off")
            onLog("Wi-Fi: disabled on phone")
            return
        }

        val rawInput = ssidOrPrefix.trim().ifEmpty { DEFAULT_PREFIX }
        val effectivePassword = passphrase.ifEmpty { DEFAULT_PASSWORD }
        val cleanInput = rawInput.removeSuffix("*")

        // If user left prefix ("RE_") or wildcard, try resolving exact SSID from latest scan first
        val exactFromScan = if (cleanInput.length <= DEFAULT_PREFIX.length || rawInput.endsWith("*")) {
            findStrongestDashSsid(cleanInput)
        } else {
            cleanInput
        }

        val usePrefix = exactFromScan == null
        val targetLabel = exactFromScan ?: "$cleanInput*"
        _status.value = WifiStatus.Connecting
        onLog("Wi-Fi: requesting dash '$targetLabel'...")

        val specifierBuilder = WifiNetworkSpecifier.Builder()
        if (usePrefix) {
            specifierBuilder.setSsidPattern(PatternMatcher(cleanInput, PatternMatcher.PATTERN_PREFIX))
        } else {
            specifierBuilder.setSsid(exactFromScan!!)
        }
        specifierBuilder.setWpa2Passphrase(effectivePassword)

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifierBuilder.build())
            .build()

        val callback = buildCallback(
            knownExactSsid = exactFromScan,
            prefix = cleanInput,
        )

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

    private fun buildCallback(knownExactSsid: String?, prefix: String): ConnectivityManager.NetworkCallback {
        var resolved = knownExactSsid
        var emittedConnected = false

        fun tryEmitConnected(network: Network, caps: NetworkCapabilities?) {
            if (emittedConnected) return
            if (resolved == null) {
                resolved = extractSsid(caps, prefix)
            }
            val finalSsid = resolved
            if (finalSsid != null) {
                emittedConnected = true
                onLog("Wi-Fi: connected to '$finalSsid'")
                _status.value = WifiStatus.Connected(network, finalSsid)
            }
        }

        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO
        } else {
            0
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(flags) {
                override fun onAvailable(network: Network) {
                    val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                    tryEmitConnected(network, caps)
                    if (!emittedConnected) {
                        onLog("Wi-Fi: linked, resolving exact dash SSID...")
                    }
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    tryEmitConnected(network, networkCapabilities)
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
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                    tryEmitConnected(network, caps)
                    if (!emittedConnected) {
                        // Fallback if Android 10/11 hides SSID without location
                        val fallback = findStrongestDashSsid(prefix) ?: prefix
                        emittedConnected = true
                        onLog("Wi-Fi: connected (using '$fallback')")
                        _status.value = WifiStatus.Connected(network, fallback)
                    }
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
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun extractSsid(caps: NetworkCapabilities?, prefix: String): String? {
        val fromTransport = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (caps?.transportInfo as? WifiInfo)?.ssid
        } else {
            null
        }
        val normalizedTransport = normalizeSsid(fromTransport)
        if (normalizedTransport.length > DEFAULT_PREFIX.length) return normalizedTransport

        val fromConn = normalizeSsid(runCatching { wifiManager.connectionInfo?.ssid }.getOrNull())
        if (fromConn.length > DEFAULT_PREFIX.length && fromConn.startsWith(prefix)) return fromConn

        return findStrongestDashSsid(prefix)
    }

    private fun normalizeSsid(raw: String?): String {
        val clean = raw.orEmpty().trim().trim('"')
        return if (clean == UNKNOWN_SSID) "" else clean
    }
}
