package com.example.devicescanner.data

import android.content.Context

/** Известные сети ППК/КС: SSID + пароль. Тап — подключение, долгий тап — правка. */
object KnownNetworks {
    private const val PREFS = "known_networks"

    private fun prefs(c: Context) =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(context: Context): List<String> =
        prefs(context).all.keys.toList().sorted()

    fun password(context: Context, ssid: String): String? =
        prefs(context).getString(ssid, null)

    fun save(context: Context, ssid: String, password: String) {
        prefs(context).edit().putString(ssid, password).apply()
    }

    fun remove(context: Context, ssid: String) {
        prefs(context).edit().remove(ssid).apply()
    }
}
