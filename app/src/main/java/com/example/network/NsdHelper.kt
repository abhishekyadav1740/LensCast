package com.example.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log

class NsdHelper(context: Context) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val SERVICE_TYPE = "_photocast._tcp"
    
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
    private var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    interface DiscoveryCallback {
        fun onTvFound(name: String, ip: String, port: Int)
        fun onTvLost(name: String)
    }

    fun registerService(port: Int, serviceName: String = "PhotoCastTV", onRegistered: (NsdServiceInfo) -> Unit = {}) {
        val manager = nsdManager
        if (manager == null) {
            Log.w("NsdHelper", "NSD service not available on this device")
            return
        }
        
        val serviceInfo = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = SERVICE_TYPE
            this.port = port
        }

        registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.d("NsdHelper", "Service registered: ${info.serviceName}")
                onRegistered(info)
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.e("NsdHelper", "Registration failed: $errorCode")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                Log.d("NsdHelper", "Service unregistered: ${info.serviceName}")
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.e("NsdHelper", "Unregistration failed: $errorCode")
            }
        }

        try {
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (e: Throwable) {
            Log.e("NsdHelper", "Error registering NSD: ${e.message}")
        }
    }

    fun discoverServices(callback: DiscoveryCallback) {
        val manager = nsdManager
        if (manager == null) {
            Log.w("NsdHelper", "NSD service not available on this device")
            return
        }
        
        stopDiscovery()

        if (multicastLock == null) {
            multicastLock = wifiManager?.createMulticastLock("LensCastMulticastLock")?.apply {
                setReferenceCounted(true)
            }
        }
        try {
            multicastLock?.acquire()
        } catch (ignored: Throwable) {}

        discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.e("NsdHelper", "Discovery start failed: $errorCode")
                try {
                    manager.stopServiceDiscovery(this)
                } catch (ignored: Throwable) {}
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.e("NsdHelper", "Discovery stop failed: $errorCode")
                try {
                    manager.stopServiceDiscovery(this)
                } catch (ignored: Throwable) {}
            }

            override fun onDiscoveryStarted(serviceType: String) {
                Log.d("NsdHelper", "Discovery started")
            }

            override fun onDiscoveryStopped(serviceType: String) {
                Log.d("NsdHelper", "Discovery stopped")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                Log.d("NsdHelper", "Service found: ${serviceInfo.serviceName}")
                // Resolve the service to retrieve the IP address and port
                try {
                    manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            Log.e("NsdHelper", "Resolve failed: $errorCode")
                        }

                        override fun onServiceResolved(info: NsdServiceInfo) {
                            Log.d("NsdHelper", "Resolved: ${info.host} port ${info.port}")
                            val ip = info.host?.hostAddress ?: return
                            callback.onTvFound(info.serviceName, ip, info.port)
                        }
                    })
                } catch (e: Throwable) {
                    Log.e("NsdHelper", "Error resolving service: ${e.message}")
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                Log.d("NsdHelper", "Service lost: ${serviceInfo.serviceName}")
                callback.onTvLost(serviceInfo.serviceName)
            }
        }

        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (e: Throwable) {
            Log.e("NsdHelper", "Error starting discovery: ${e.message}")
        }
    }

    fun stopRegistration() {
        val manager = nsdManager ?: return
        registrationListener?.let {
            try {
                manager.unregisterService(it)
            } catch (e: Throwable) {
                Log.e("NsdHelper", "Error unregistering NSD: ${e.message}")
            }
            registrationListener = null
        }
    }

    fun stopDiscovery() {
        val manager = nsdManager ?: return
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (ignored: Throwable) {}
        discoveryListener?.let {
            try {
                manager.stopServiceDiscovery(it)
            } catch (e: Throwable) {
                Log.e("NsdHelper", "Error stopping NSD discovery: ${e.message}")
            }
            discoveryListener = null
        }
    }
}
