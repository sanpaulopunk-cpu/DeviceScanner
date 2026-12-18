package com.example.devicescanner.data

import org.json.JSONObject

object UsoConfigParser {

    /** Код типа по названию («ИПД», «АМРвход3»…). Подключается из DeviceTypes. */
    var typeCodeOf: ((name: String) -> Int?)? = null

    /** Возвращает (имя ППК, список устройств) или null, если разбор не удался. */
    fun parse(text: String): Pair<String, List<UsoEntry>>? {
        return try {
            parseV2(text) ?: parseJsonFormat(text)
        } catch (e: Exception) {
            null
        }
    }

    // ---------- Формат v2: JSON, внутри которого таблица в CSV ----------

    private fun parseV2(text: String): Pair<String, List<UsoEntry>>? {
        val root = JSONObject(text)
        val csv = findCsv(root) ?: return null
        val jk = root.optString("jk", "").ifEmpty { root.optString("name", "") }
        val tableName = root.optJSONObject("table")?.optString("name", "") ?: ""
        val ppkName = listOf(jk, tableName).filter { it.isNotEmpty() }
            .joinToString(" — ").ifEmpty { "Без имени" }
        return parseCsvText(csv, ppkName)
    }

    // Рекурсивный поиск строкового поля с секцией #DEVICES на любом уровне вложенности
    private fun findCsv(node: Any?): String? = when (node) {
        is String -> if (node.contains("#DEVICES", ignoreCase = true)) node else null
        is JSONObject -> {
            for (k in node.keys()) findCsv(node.opt(k))?.let { return it }
            null
        }
        else -> null
    }

    // ---------- Старый JSON-формат (rf/dev) — для совместимости ----------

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

    // ---------- Разбор CSV с секциями (#GROUPS / #DEVICES) ----------

    private fun parseCsvText(text: String, ppkName: String): Pair<String, List<UsoEntry>>? {
        var inDevices = false
        var col: Map<String, Int> = emptyMap()
        val devices = ArrayList<UsoEntry>()

        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                inDevices = line.equals("#DEVICES", ignoreCase = true)
                col = emptyMap()
                continue
            }
            if (!inDevices) continue
            // Разделитель определяем по строке: у нас таблицы на «;»
            val sep = if (line.contains(';')) ';' else ','
            if (col.isEmpty()) {
                col = mapColumns(line.split(sep))
                continue
            }
            val v = line.split(sep)
            val slotNo = col["slot"]?.let { v.getOrNull(it)?.trim()?.toIntOrNull() }
            val serialRaw = col["serial"]?.let { v.getOrNull(it)?.trim() } ?: ""
            val hexRaw = col["hex"]?.let { v.getOrNull(it)?.trim() } ?: ""
            // Пустая строка таблицы (запланированный свободный слот) — пропускаем
            if (serialRaw.isEmpty() && hexRaw.isEmpty()) continue

            val name = col["name"]?.let { v.getOrNull(it)?.trim() } ?: ""
            val typeRaw = col["devType"]?.let { v.getOrNull(it)?.trim() } ?: ""
            val group = col["group"]?.let { v.getOrNull(it)?.trim()?.toIntOrNull() } ?: 0

            // devType: сначала по названию из словаря типов,
            // затем — код модели из серийника (цифры 4–6: 110ХХХ…)
            val devType = typeCodeOf?.invoke(typeRaw)
                ?: serialRaw.takeIf { it.length >= 6 }?.substring(3, 6)?.toIntOrNull()
                ?: 0

            // Адрес: HEX из таблицы как есть; если пуст — ничего не придумываем
            if (hexRaw.isEmpty()) continue
            devices.add(
                UsoEntry(
                    slot = (slotNo ?: (devices.size + 1)) - 1,
                    serialHex = hexRaw.uppercase(),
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
                c == "№" || c.contains("слот") -> out.putIfAbsent("slot", i)
                c.contains("серий") || c.contains("serial") || c.contains("зав") ->
                    out.putIfAbsent("serial", i)
                c.contains("hex") || c.contains("адрес") -> out.putIfAbsent("hex", i)
                c.contains("тип") -> out.putIfAbsent("devType", i)
                c.contains("наимен") || c.contains("имя") || c.contains("name") ->
                    out.putIfAbsent("name", i)
                c.contains("групп") -> out.putIfAbsent("group", i)
            }
        }
        return out
    }
}
