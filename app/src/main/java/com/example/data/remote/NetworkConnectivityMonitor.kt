package com.example.data.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface ConnectivityMonitor {
    val isOnline: StateFlow<Boolean>
    fun isCurrentlyOnline(): Boolean
}

class MutableConnectivityMonitor(initialOnline: Boolean = true) : ConnectivityMonitor {
    private val _isOnline = MutableStateFlow(initialOnline)
    override val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    override fun isCurrentlyOnline(): Boolean = _isOnline.value

    fun setOnline(online: Boolean) {
        _isOnline.value = online
    }
}

class AndroidConnectivityMonitor(context: Context) : ConnectivityMonitor {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _isOnline = MutableStateFlow(checkActiveNetworkOnline())
    override val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    init {
        registerCallback()
    }

    override fun isCurrentlyOnline(): Boolean {
        val current = checkActiveNetworkOnline()
        if (_isOnline.value != current) {
            _isOnline.value = current
        }
        return current
    }

    private fun registerCallback() {
        val cm = connectivityManager ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                    _isOnline.value = caps?.let { isNetworkCapabilitiesUsable(it) }
                        ?: checkActiveNetworkOnline()
                }

                override fun onLost(network: Network) {
                    _isOnline.value = checkActiveNetworkOnline()
                }

                override fun onUnavailable() {
                    _isOnline.value = false
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities
                ) {
                    _isOnline.value = isNetworkCapabilitiesUsable(networkCapabilities)
                }
            })
        }
    }

    private fun checkActiveNetworkOnline(): Boolean {
        val cm = connectivityManager ?: return true
        return runCatching {
            val active = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(active) ?: return false
            isNetworkCapabilitiesUsable(capabilities)
        }.getOrDefault(false)
    }

    private fun isNetworkCapabilitiesUsable(capabilities: NetworkCapabilities): Boolean {
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        ) {
            return false
        }
        return true
    }
}
