package com.example.autoglm.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import java.net.NetworkInterface

class AdbMdns(
    context: Context,
    private val serviceType: String,
    private val onFound: (host: String, port: Int) -> Unit
) {
    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
    }

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    @Volatile
    private var running = false
    private var registered = false

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            running = false
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

        override fun onDiscoveryStarted(serviceType: String) {
            registered = true
        }

        override fun onDiscoveryStopped(serviceType: String) {
            registered = false
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            if (!running) return
            @Suppress("DEPRECATION")
            nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}

                override fun onServiceResolved(info: NsdServiceInfo) {
                    if (!running) return
                    @Suppress("DEPRECATION")
                    val hostAddr = info.host?.hostAddress ?: return
                    val port = info.port
                    if (port > 0 && isLocalAddress(hostAddr)) {
                        onFound(hostAddr, port)
                    }
                }
            })
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
    }

    fun start() {
        if (running) return
        running = true
        try {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (_: Exception) {
            running = false
        }
    }

    fun stop() {
        if (!running) return
        running = false
        if (registered) {
            try {
                nsdManager.stopServiceDiscovery(discoveryListener)
            } catch (_: Exception) {}
        }
    }

    private fun isLocalAddress(host: String): Boolean {
        if (host == "127.0.0.1" || host == "::1") return true
        return try {
            NetworkInterface.getNetworkInterfaces()?.asSequence()
                ?.flatMap { it.inetAddresses.asSequence() }
                ?.filterIsInstance<Inet4Address>()
                ?.any { it.hostAddress == host } == true
        } catch (_: Exception) {
            true
        }
    }
}
