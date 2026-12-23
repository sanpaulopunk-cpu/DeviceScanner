package com.example.devicescanner.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager

/**
 * Помощник «быстрого пути»: если телефон УЖЕ подключён системным Wi-Fi
 * к сети прибора — приложение пользуется этим подключением как есть,
 * без WifiNetworkSpecifier.
 *
 * Зачем: specifier-подключение на телефонах с одним радиомодулем воюет
 * с сохранёнными сетями (EPERM «Binding socket to network … failed»).
 * Инженеры же постоянно держат телефон в сети прибора ради веб-интерфейса —
 * грех этим не пользоваться. Ничего не забывается и не удаляется —
 * только чтение текущего состояния.
 */
object CurrentWifi {

    /** Признак «сеть прибора»: ППК/КС в любой раскладке (как в скан-режиме). */
    fun isDeviceSsid(ssid: String?): Boolean {
        val s = ssid?.trim() ?: return false
        if (s.isEmpty()) return false
        return s.startsWith("ППК", ignoreCase = true) ||
                s.startsWith("PPC", ignoreCase = true) ||
                s.startsWith("КС", ignoreCase = true) ||
                s.startsWith("KC", ignoreCase = true)
    }

    /** SSID текущего системного Wi-Fi-подключения (или null).
     *  Требует разрешения местоположения; без него вернёт null —
     *  вызывающие стороны просто уйдут на specifier-путь.
     *
     *  ВАЖНО: у WifiInfo getter — getSsid(), поэтому в Kotlin свойство
     *  пишется со строчной: info.ssid. Поле info.SSID в заголовках SDK
     *  отсутствует (отсюда «Unresolved reference» в прошлой сборке). */
    fun currentSsid(context: Context): String? {
        try {
            if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED
            ) return null
            val wm = context.applicationContext
                .getSystemService(WifiManager::class.java) ?: return null
            val info = try { wm.connectionInfo } catch (_: Exception) { null } ?: return null
            val ssid = info.ssid?.removeSurrounding("\"")?.trim() ?: return null
            if (ssid.isEmpty() || ssid == "<unknown ssid>") return null
            return ssid
        } catch (_: Exception) {
            return null
        }
    }

    /** Network-хэндл текущего Wi-Fi-подключения, если это сеть прибора.
     *  Сопоставляем IP текущего подключения с адресами Wi-Fi-сетей,
     *  известных системе, — так находим именно «тот самый» Network.
     *  Запасной вариант: единственная Wi-Fi-сеть в системе при
     *  подтверждённом SSID прибора. */
    fun deviceNetwork(context: Context): Network? {
        val ssid = currentSsid(context) ?: return null
        if (!isDeviceSsid(ssid)) return null
        try {
            val wm = context.applicationContext.getSystemService(WifiManager::class.java)
                ?: return null
            val info = try { wm.connectionInfo } catch (_: Exception) { null } ?: return null
            val ip = info.ipAddress
            if (ip == 0) return null
            val mine = intToIp(ip)

            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
            var singleWifi: Network? = null
            var wifiCount = 0
            for (n in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
                wifiCount++
                val lp = cm.getLinkProperties(n) ?: continue
                val hasMine = lp.linkAddresses.any { la ->
                    la.address?.hostAddress == mine ||
                            la.address?.hostAddress?.startsWith("$mine/") == true
                }
                if (hasMine) return n
                if (singleWifi == null) singleWifi = n
            }
            return if (wifiCount == 1) singleWifi else null
        } catch (_: Exception) {
            return null
        }
    }

    private fun intToIp(i: Int): String =
        "${i and 0xFF}.${i shr 8 and 0xFF}.${i shr 16 and 0xFF}.${i shr 24 and 0xFF}"
}
