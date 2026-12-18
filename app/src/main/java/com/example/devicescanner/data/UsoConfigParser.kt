package com.example.devicescanner.data

import org.json.JSONObject

object UsoConfigParser {

    /** Возвращает (имя ППК, список устройств) или null, если разбор не удался. */
    fun parse(text: String): Pair<String, List<UsoEntry>>? {
        return try {
            // 1) Старый формат: JSON с rf/dev
            parseJsonFormat(text)?.let { return it }
            // 2) Формат v2: JSON, внутри которого CSV с секциями #GROUPS/#DEVICES
            parseCsvInJson(text)?.let { return it }
            // 3) Просто CSV-текст с секциями
            if (text.contains("#DEVICES", ignoreCase = true)) {
                parseCsvText(text, ppkNameFromCsv(text))?.let { return it }
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    // ---------- Старый JSON-формат ----------

    private fun parseJsonFormat(text: String): Pair<String, List<UsoEntry>>? {
        val config = unwrap(JSONObject(text)) ?: return null
        val rf = config.optJSONObject("rf") ?: return null
        val arr = rf.optJSONArray("dev") ?: rf.optJSONArray("devices") ?: return null

        val devices = ArrayList<UsoEntry>()
        for (i in 0 until arr.length()) {
            val d = arr.optJSONObject(i) ?: continue
            val serial = d.optLong("serial", 0)
            val devType = d.optInt("dev_type", 0)
            if (serial == 0L) continue
            devices.add(
                UsoEntry(
                    slot = i,
                    serialHex = serial.toString(16).padStart(6, '0').uppercase(),
                    devType = devType,
                    name = d.optString("name", ""),
                    group = d.optInt("group", 0)
                )
            )
        }
        if (devices.isEmpty()) return null
        return config.optString("ppk_name", "Без имени") to devices
    }

    private fun unwrap(root: JSONObject): JSONObject? {
        var cur = root
        while (cur.has("\$content")) {
            val c = cur.getJSONObject("\$content")
            cur = c.optJSONObject("\$content") ?: c
        }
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

    // ---------- Формат v2: CSV внутри JSON ----------

    private fun parseCsvInJson(text: String): Pair<String, List<UsoEntry>>? {
        val root = JSONObject(text)
        // Ищем любое строковое поле, внутри которого лежит CSV с секцией #DEVICES
        val names = root.names() ?: return null
        var csv: String? = null
        for (i in 0 until names.length()) {
            val key = names.getString(i)
            val v = root.opt(key)
            if (v is String && v.contains("#DEVICES", ignoreCase = true)) {
                csv = v
                break
            }
        }
        csv ?: return null
        val ppkName = root.optString("ppk_name", "").ifEmpty {
            root.optString("name", "Без имени")
        }
        return parseCsvText(csv, ppkName)
    }

    // ---------- Разбор CSV с секциями ----------

    private fun ppkNameFromCsv(text: String): String {
        text.lines().firstOrNull { it.trimStart().startsWith("#PPK", ignoreCase = true) }?.let {
            return it.substringAfter(":").trim().ifEmpty { "Без имени" }
        }
        return "Без имени"
    }

    private fun parseCsvText(text: String, ppkName: String): Pair<String, List<UsoEntry>>? {
        var header: List<String>? = null
        var col: Map<String, Int> = emptyMap()
        var inDevices = false
        val devices = ArrayList<UsoEntry>()

        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                inDevices = line.equals("#DEVICES", ignoreCase = true)
                header = null
                continue
            }
            if (!inDevices) continue
            if (header == null) {
                header = splitCsv(line)
                col = mapColumns(header)
                // В шапке нет ни слота, ни серийника — это не таблица устройств
                if (!col.containsKey("slot") && !col.containsKey("serial")) {
                    header = null
                    col = emptyMap()
                }
                continue
            }
            val v = splitCsv(line)
            val slot = col["slot"]?.let { v.getOrNull(it)?.trim()?.toIntOrNull() }
            val serialRaw = col["serial"]?.let { v.getOrNull(it)?.trim() } ?: ""
            if (serialRaw.isEmpty() || serialRaw == "0") continue

            val serial = parseSerial(serialRaw) ?: continue
            val devType = col["devType"]?.let { v.getOrNull(it)?.trim()?.toIntOrNull() } ?: 0
            val name = col["name"]?.let { v.getOrNull(it)?.trim() } ?: ""
            val group = col["group"]?.let { v.getOrNull(it)?.trim()?.toIntOrNull() } ?: 0

            devices.add(
                UsoEntry(
                    slot = slot ?: devices.size,
                    serialHex = serial.toString(16).padStart(6, '0').uppercase(),
                    devType = devType,
                    name = name,
                    group = group
                )
            )
        }
        if (devices.isEmpty()) return null
        return ppkName to devices
    }

    private fun mapColumns(header: List<String>): Map<String, Int> {
        val out = HashMap<String, Int>()
        header.forEachIndexed { i, rawCol ->
            val c = rawCol.trim().lowercase()
            when {
                c.contains("slot") || c.contains("слот") -> out.putIfAbsent("slot", i)
                c.contains("serial") || c.contains("серий") || c.contains("зав") ->
                    out.putIfAbsent("serial", i)
                c.contains("dev_type") || c.contains("devtype") || c.contains("тип") ->
                    out.putIfAbsent("devType", i)
                c.contains("name") || c.contains("имя") || c.contains("наимен") ->
                    out.putIfAbsent("name", i)
                c.contains("group") || c.contains("групп") -> out.putIfAbsent("group", i)
            }
        }
        return out
    }

    // Серийник может лежать и как HEX, и как десятичное число
    private fun parseSerial(raw: String): Long? {
        val s = raw.removePrefix("0x").removePrefix("0X").trim()
        s.toLongOrNull(16)?.let { return it }
        return s.toLongOrNull(10)
    }

    // CSV-строка с учётом кавычек (внутри имени может быть запятая)
    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var inQ = false
        for (ch in line) {
            when {
                ch == '"' -> inQ = !inQ
                ch == ',' && !inQ -> { out.add(sb.toString()); sb.clear() }
                else -> sb.append(ch)
            }
        }
        out.add(sb.toString())
        return out
    }
}
