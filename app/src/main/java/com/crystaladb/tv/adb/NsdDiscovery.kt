package com.crystaladb.tv.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class DiscoveredAdbService(
    val name: String,
    val serviceType: String,
    val host: String,
    val port: Int
) {
    val isTls: Boolean get() = serviceType.contains("tls", ignoreCase = true)
}

class NsdDiscovery(context: Context) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val lock = Any()
    private val services = mutableMapOf<String, DiscoveredAdbService>()
    private val resolving = mutableSetOf<String>()
    private var listeners = listOf<NsdManager.DiscoveryListener>()
    private var running = false

    private val _results = MutableStateFlow<List<DiscoveredAdbService>>(emptyList())
    val results: StateFlow<List<DiscoveredAdbService>> = _results

    fun start() {
        if (running || nsd == null) return
        running = true
        listOf("_adb._tcp.", "_adb-tls-connect._tcp.", "_adb-tls-pairing._tcp.").forEach { type ->
            val listener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                override fun onDiscoveryStarted(serviceType: String) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit

                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceType.contains("_adb", true)) {
                        resolve(service)
                    }
                }

                override fun onServiceLost(service: NsdServiceInfo) {
                    synchronized(lock) {
                        services.entries.removeAll { it.value.name == service.serviceName }
                        emitLocked()
                    }
                }
            }
            runCatching { nsd?.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
            listeners = listeners + listener
        }
    }

    @Suppress("DEPRECATION")
    private fun resolve(service: NsdServiceInfo) {
        val manager = nsd ?: return
        val key = "${service.serviceName}|${service.serviceType}"
        synchronized(lock) {
            if (!resolving.add(key)) return
        }
        runCatching {
            nsd?.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    synchronized(lock) { resolving.remove(key) }
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    synchronized(lock) {
                        resolving.remove(key)
                        val host = info.host?.hostAddress
                        if (!host.isNullOrBlank() && info.port in 1..65535) {
                            val k = "${info.serviceName}|${host}|${info.port}"
                            services[k] = DiscoveredAdbService(info.serviceName, info.serviceType, host, info.port)
                            // Keep bounded
                            while (services.size > 30) services.remove(services.keys.first())
                            emitLocked()
                        }
                    }
                }
            })
        }.onFailure { synchronized(lock) { resolving.remove(key) } }
    }

    private fun emitLocked() {
        _results.value = services.values.sortedBy { it.name }
    }

    fun stop() {
        val manager = nsd ?: return
        listeners.forEach { l -> runCatching { manager.stopServiceDiscovery(l) } }
        listeners = emptyList()
        running = false
        synchronized(lock) { services.clear(); resolving.clear(); emitLocked() }
    }
}
