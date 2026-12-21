package com.example.devicescanner.data

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi

object PpkNetwork {
    internal const val SESSION = "ppk.wifi.session"
    internal var session: WifiLease<Network>? = null
        private set
    val network: Network? get() = session?.network

    /** requestNetwork must remain registered while its local-only socket factory is in use. */
    @RequiresApi(29)
    internal fun request(
        manager: ConnectivityManager,
        request: NetworkRequest,
        connected: (Network) -> Unit,
        failed: (String) -> Unit
    ): WifiLease<Network> {
        session?.close()
        lateinit var lease: WifiLease<Network>
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = lease.available(network)
            override fun onLost(network: Network) = lease.lost(network)
            override fun onUnavailable() =
                lease.fail("Android не подключился к Wi-Fi. Проверьте доступность сети, пароль и подтверждение подключения.")
        }
        lease = WifiLease(connected, failed) {
            if (session === lease) session = null
            // A timed-out request may have been released by Android already.
            try { manager.unregisterNetworkCallback(callback) } catch (_: IllegalArgumentException) {}
        }
        session = lease
        try {
            manager.requestNetwork(request, callback, Handler(Looper.getMainLooper()), 45_000)
        } catch (e: RuntimeException) {
            lease.close()
            throw e
        }
        return lease
    }
}
