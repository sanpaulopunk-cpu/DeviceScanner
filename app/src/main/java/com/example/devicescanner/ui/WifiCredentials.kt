package com.example.devicescanner.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

object WifiCredentials {
    private var prefs: SharedPreferences? = null

    private fun get(context: Context): SharedPreferences {
        return prefs ?: run {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context, "wifi_credentials", masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            ).also { prefs = it }
        }
    }

    fun save(context: Context, ssid: String, password: String) =
        get(context).edit().putString(ssid, password).apply()

    fun get(context: Context, ssid: String): String? =
        get(context).getString(ssid, null)

    fun forget(context: Context, ssid: String) =
        get(context).edit().remove(ssid).apply()
}
