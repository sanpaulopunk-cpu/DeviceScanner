package com.example.devicescanner.data

import java.util.UUID

/** One user-selected Wi-Fi request, confined to the main thread. */
internal class WifiLease<N : Any>(
    connected: (N) -> Unit,
    failed: (String) -> Unit,
    private val unregister: () -> Unit
) {
    val id = UUID.randomUUID().toString()
    var network: N? = null
        private set
    private var closed = false
    private var handedOff = false
    private var onConnected: ((N) -> Unit)? = connected
    var onFailure: ((String) -> Unit)? = failed

    fun available(value: N) {
        if (closed || network == value) return
        if (network != null) {
            fail("Android сменил сеть. Подключитесь к прибору заново.")
            return
        }
        network = value
        val notify = onConnected
        onConnected = null
        notify?.invoke(value)
    }

    fun lost(value: N) {
        if (value == network) fail("Связь с Wi-Fi прибора потеряна. Подключитесь заново.")
    }

    fun fail(message: String) {
        if (closed) return
        val notify = onFailure
        close()
        notify?.invoke(message)
    }

    /** Transfer the live request to the table screen, without retaining its previous owner. */
    fun handOff(): Boolean {
        if (closed || handedOff || network == null) return false
        handedOff = true
        onFailure = null
        return true
    }

    fun networkFor(ticket: String?): N? =
        if (handedOff && ticket == id && !closed) network else null

    fun close() {
        if (closed) return
        closed = true
        network = null
        onConnected = null
        onFailure = null
        unregister()
    }
}
