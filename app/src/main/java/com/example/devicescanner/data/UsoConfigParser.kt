package com.example.devicescanner.data

import org.json.JSONArray
import org.json.JSONObject

object UsoConfigParser {

    /** Возвращает (имя ППК, список устройств) или null, если разбор не удался. */
    fun parse(text: String): Pair<String, List<UsoEntry>>? = try {
        val config = unwrap(JSONObject(text))
        val rf = config.optJSONObject("rf") ?: return null
        val arr = rf.optJSONArray("dev") ?: rf.optJSONArray("devices") ?: return null

        val devices = ArrayList<UsoEntry>()
        for (i in 0 until arr.length()) {
            val d = arr.optJSONObject(i) ?: continue
            val serial = d.optLong("serial", 0)
            val devType = d.optInt("dev_type", 0)
            if (serial == 0L || devType == 0) continue   // пустой слот — пропускаем
            devices.add(UsoEntry(
                slot = i,
                serialHex = serial.toString(16).padStart(6, '0').uppercase(),
                devType = devType,
                name = d.optString("name", ""),
                group = d.optInt("group", 0)
            ))
        }
        config.optString("ppk_name", "Без имени") to devices
    } catch (e: Exception) { null }

    /** Раскручивает json-bundle: root → $content → folder → файл → $content → конфиг. */
    private fun unwrap(root: JSONObject): JSONObject {
        var cur = root
        while (cur.has("\$content")) {
            val c = cur.getJSONObject("\$content")
            cur = c.optJSONObject("\$content") ?: c
        }
        // Если это папка с файлами — берём первый вложенный конфиг
        if (!cur.has("rf")) {
            val names = cur.names() ?: return cur
            for (i in 0 until names.length()) {
                val child = cur.optJSONObject(names.getString(i)) ?: continue
                val inner = child.optJSONObject("\$content") ?: continue
                return unwrap(inner)
            }
        }
        return cur
    }
}
