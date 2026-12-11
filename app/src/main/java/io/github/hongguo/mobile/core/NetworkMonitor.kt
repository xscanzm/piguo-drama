// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList

data class NetworkStatus(
    val isConnected: Boolean = true,
    val isWifi: Boolean = true,
    val isValidated: Boolean = true
)

class NetworkMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connectivityManager = runCatching {
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }.getOrNull()

    private val _status = MutableStateFlow(readCurrentStatus())
    val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    private val wifiRestoredListeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile
    private var debounceJob: Job? = null

    init {
        registerCallback()
    }

    fun addOnWifiRestoredListener(listener: () -> Unit) {
        wifiRestoredListeners.add(listener)
    }

    private fun readCurrentStatus(): NetworkStatus {
        val cm = connectivityManager ?: return NetworkStatus(isConnected = true, isWifi = true, isValidated = true)
        return runCatching {
            val active = cm.activeNetwork
                ?: return@runCatching NetworkStatus(isConnected = false, isWifi = false, isValidated = false)
            val caps = cm.getNetworkCapabilities(active)
                ?: return@runCatching NetworkStatus(isConnected = false, isWifi = false, isValidated = false)
            statusFromCapabilities(caps)
        }.getOrDefault(NetworkStatus(isConnected = true, isWifi = true, isValidated = true))
    }

    private fun statusFromCapabilities(caps: NetworkCapabilities): NetworkStatus {
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val isCaptivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) && !isCaptivePortal
        val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return NetworkStatus(
            isConnected = hasInternet && !isCaptivePortal,
            isWifi = isWifi,
            isValidated = hasInternet && isValidated
        )
    }

    private fun publishDebounced(next: NetworkStatus) {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(300L)
            val prev = _status.value
            if (prev != next) {
                _status.value = next
                if (next.isConnected && next.isWifi && (!prev.isConnected || !prev.isWifi)) {
                    wifiRestoredListeners.forEach { listener -> runCatching { listener() } }
                }
            }
        }
    }

    private fun registerCallback() {
        val cm = connectivityManager ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    publishDebounced(readCurrentStatus())
                }

                override fun onLost(network: Network) {
                    publishDebounced(readCurrentStatus())
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    publishDebounced(statusFromCapabilities(networkCapabilities))
                }
            })
        }
    }
}
