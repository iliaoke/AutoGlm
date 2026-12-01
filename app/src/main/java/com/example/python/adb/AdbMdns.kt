package com.example.autoglm.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class AdbMdns(
    context: Context,
    private val serviceType: String,
    private val onFound: (host: String, port: Int) -> Unit
) {
    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
    }

    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    private var multicastLock: WifiManager.MulticastLock? = null
    private val serviceInfoCallbacks = CopyOnWriteArrayList<Any>()

    @Volatile
    private var running = false
    @Volatile
    private var registered = false

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            running = false
            releaseMulticastLock()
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
            resolveServiceInfo(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
    }

    private fun resolveServiceInfo(serviceInfo: NsdServiceInfo, retryCount: Int = 0) {
        if (!running) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                override fun onServiceUpdated(info: NsdServiceInfo) {
                    if (!running) return
                    val port = info.port
                    val hostAddr = info.hostAddresses
                        .filterIsInstance<Inet4Address>()
                        .firstOrNull { isLocalAddress(it.hostAddress.orEmpty()) }
                        ?.hostAddress
                        ?: info.hostAddresses.firstOrNull()?.hostAddress
                        ?: return
                    if (port > 0 && isLocalAddress(hostAddr)) {
                        onFound(hostAddr, port)
                    }
                }
                override fun onServiceLost() {}
                override fun onServiceInfoCallbackUnregistered() {}
            }
            serviceInfoCallbacks.add(cb)
            try {
                nsdManager.registerServiceInfoCallback(serviceInfo, callbackExecutor, cb)
            } catch (_: Exception) {
                serviceInfoCallbacks.remove(cb)
            }
        } else {
            @Suppress("DEPRECATION")
            nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    if (running && errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && retryCount < 3) {
                        mainHandler.postDelayed({ resolveServiceInfo(info, retryCount + 1) }, 300L)
                    }
                }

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
    }

    fun start() {
        if (running) return
        running = true
        acquireMulticastLock()
        try {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (_: Exception) {
            running = false
            releaseMulticastLock()
        }
    }

    fun stop() {
        if (!running) return
        running = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            for (cb in serviceInfoCallbacks) {
                try {
                    nsdManager.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)
                } catch (_: Exception) {}
            }
            serviceInfoCallbacks.clear()
        }
        if (registered) {
            try {
                nsdManager.stopServiceDiscovery(discoveryListener)
            } catch (_: Exception) {}
        }
        releaseMulticastLock()
    }

    private fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("AutoGLM:AdbMdns")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        } catch (_: Exception) {}
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {}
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
