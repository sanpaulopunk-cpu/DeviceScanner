package com.example.devicescanner.data

// ===== Составные УСО =====
// Часть составного УСО: занимает свой слот внутри блока.
// offset — смещение HEX части от базового HEX блока (HEX части = baseHex - offset).
// required — обязательная часть (у АМР-4 это сам АМР, привязывается всегда).
// devType — dev_type части для типовой конфигурации ППК/КС.
data class SubDevice(
    val title: String,
    val offset: Int,
    val required: Boolean = false,
    val devType: Int? = null
)

// Составной тип устройства (без изменений, как было)
data class DeviceType(
    val code: Int?,
    val title: String,
    val slotCount: Int,
    val subDevices: List<SubDevice> = emptyList(),
    val hexPerSub: Boolean = false
)

object DeviceTypes {

    // ---------- АМР-4: блок из 10 слотов ----------
    val AMR4: DeviceType = DeviceType(
        code = 62,
        title = "АМР-4",
        slotCount = 10,
        hexPerSub = true,
        subDevices = listOf(
            SubDevice("АМР",         0, required = true, devType = 58),
            SubDevice("АМРреле",    1, devType = 57),
            SubDevice("АМРвыход4", 2, devType = 56),
            SubDevice("АМРвыход3", 3, devType = 56),
            SubDevice("АМРвыход2", 4, devType = 56),
            SubDevice("АМРвыход1", 5, devType = 56),
            SubDevice("АМРвход4",  6, devType = 55),
            SubDevice("АМРвход3",  7, devType = 55),
            SubDevice("АМРвход2",  8, devType = 55),
            SubDevice("АМРвход1",  9, devType = 55)
        )
    )

    // ---------- МДА-201-*: комплект из N единиц, у каждой свой HEX ----------
    fun mda201(units: Int, code: Int?): DeviceType = DeviceType(
        code = code,
        title = "МДА-201-$units",
        slotCount = units,
        hexPerSub = false,
        subDevices = (1..units).map {
            SubDevice("МДА-201-$units №$it", it - 1, devType = 87)
        }
    )

    private val COMPOSITE_BY_CODE: Map<Int, DeviceType> = mapOf(
        62  to AMR4,
        657 to mda201(1, 657),   // МДА-201-1
        8   to mda201(3, 8),     // МДА-201-3
        // 1007 (МДА-201-2) — недостижим, пока не подтверждено окно 4-значных кодов,
        // см. TODO в codeOf
    )

    fun compositeOf(serial: String): DeviceType? {
        val code = codeOf(serial) ?: return null
        return COMPOSITE_BY_CODE[code]
    }

    // ---------- HEX блока АМР-4 (без изменений) ----------
    fun hexToInt(hex: String): Int? =
        hex.trim().removePrefix("0x").removePrefix("0X").toIntOrNull(16)

    fun intToHex(value: Int): String = value.toString(16).uppercase()

    fun partHex(baseHex: String, offset: Int): String? {
        val base = hexToInt(baseHex) ?: return null
        return intToHex(base - offset)
    }

    fun blockHexes(type: DeviceType, baseHex: String): List<Pair<SubDevice, String>> {
        if (!type.hexPerSub) return emptyList()
        return type.subDevices.mapNotNull { sub ->
            partHex(baseHex, sub.offset)?.let { sub to it }
        }
    }

    fun findPart(type: DeviceType, baseHex: String, scannedHex: String): SubDevice? {
        if (!type.hexPerSub) return null
        val base = hexToInt(baseHex) ?: return null
        val scanned = hexToInt(scannedHex) ?: return null
        val offset = base - scanned
        return if (offset in 0 until type.slotCount) type.subDevices[offset] else null
    }

    fun missingParts(type: DeviceType, baseHex: String, boundHexes: Collection<String>): List<SubDevice> {
        if (!type.hexPerSub) return emptyList()
        val bound = boundHexes.map { it.trim().uppercase() }.toSet()
        return blockHexes(type, baseHex)
            .filter { (_, hex) -> hex !in bound }
            .map { (sub, _) -> sub }
    }

    fun candidateBases(scannedHex: String, type: DeviceType = AMR4): List<Int> {
        val h = hexToInt(scannedHex) ?: return emptyList()
        return (0 until type.slotCount).map { h + it }
    }

    // ---------- Обычные УСО ----------

    // Коды нового поколения: 4-значный код модели, тип — по трём последним
    // цифрам (8026 → 026, 8972 → 972, 8974 → 974, 8976 → 976).
    // Решение по ревью 17.12: 4-значную форму нигде не используем,
    // во всех местах берём только 3 цифры после «/»
    private val NEW_GEN_CODES = setOf("8026", "8972", "8974", "8976")

    // Извлекает код модели.
    // Старые модели: цифры 4–6 (1010622412001052 → 062 → 62).
    // Новое поколение: предполагаю, что 4-значный код стоит на тех же
    // позициях 4–7, и беру его последние 3 цифры. ПОДТВЕРДИТЬ ПО РЕАЛЬНОМУ
    // СЕРИЙНИКУ (см. вопросы ниже) — при другой раскладке меняется одна строка
    fun codeOf(serial: String): Int? {
        if (serial.length < 6) return null
        if (serial.length >= 7) {
            val four = serial.take(7).takeLast(4)
            if (four in NEW_GEN_CODES) return four.takeLast(3).toIntOrNull()
        }
        return serial.take(6).takeLast(3).toIntOrNull()
    }

    fun shortType(serial: String): String? {
        val code = codeOf(serial) ?: return null
        return CODE_TO_TYPE[code]
    }

    fun identify(serial: String): String? = shortType(serial)

    fun hexOf(serial: String): String =
        serial.toLongOrNull()?.toString(16)?.uppercase() ?: serial

    // Код модели → короткий тип. Дополнены: 120, 226, 658 (не было в карте),
    // 26/972/974/976 — трёхзначные коды нового поколения.
    // Убраны мёртвые 4-значные ключи (7969, 8026, 8972, 8974, 8976, 1007, 1062) —
    // codeOf не может их вернуть
    private val CODE_TO_TYPE: Map<Int, String> = mapOf(
        8 to "МДА",      // МДА-201-3
        19 to "ИПД",     // ИП 212-01
        26 to "ИПДЛ",    // ИП 212-75 (исп.60), из 8026
        30 to "УДП",     // УДП 513-01-П
        34 to "ИПР",     // ИП 513-01-В
        35 to "ОР",      // ОР-101
        58 to "АР",      // АР-1
        62 to "АМР",     // АМР-4
        111 to "МДА",    // МДА-101-1
        113 to "ИПД",    // ИП 212-102/Wh (аналоговый)
        117 to "УДП",    // УДП 513-102А
        118 to "УДП",    // УДП 513-102П
        119 to "УДП",    // УДП 513-02П
        120 to "ИПД",    // ИП 212-02/Wh
        124 to "ИПР",    // ИП 513-102
        125 to "ИПР",    // ИП 513-02
        126 to "ИПТ",    // ИП 101-02-A1R/Wh
        127 to "ИПТ",    // ИП 101-102-A1R/Wh
        128 to "УДП",    // УДП 513-102Д
        129 to "УДП",    // УДП 513-02Д
        130 to "УДП",    // УДП 513-02А
        148 to "МР",     // МР-1
        149 to "МР",     // МР-4
        213 to "ИПД",    // ИП 212-03/Wh
        226 to "ОР",     // ОР-Р-01
        225 to "ИПД",    // ИП 212-103/Wh (аналоговый)
        246 to "ОР",     // ОР-102
        294 to "БИ",     // БИ-04 — не УСО, в конфигурацию не попадает
        501 to "МДА",
        656 to "КС",
        657 to "МДА",    // МДА-201-1
        658 to "РР",     // РР-03-250
        972 to "МДА",    // МДА-201-1ДР
        974 to "МДА",    // МДА-201-2ДР
        976 to "МДА"     // МДА-201-3ДР
    )

    // ---------- Слой 1 типовой конфигурации: dev_type по коду модели ----------
    // БИ-04 и МПИ-20 здесь нет осознанно: это не УСО, слотов не имеют.
    private val DEV_TYPE_BY_CODE: Map<Int, Int> = mapOf(
        19 to 46,   // ИП 212-01
        26 to 88,   // ИП 212-75 (исп.60)
        30 to 37,   // УДП 513-01-П
        34 to 36,   // ИП 513-01-В
        35 to 53,   // ОР-101
        58 to 54,   // АР-1
        111 to 62,  // МДА-101-1
        113 to 71,  // ИП 212-102/Wh
        117 to 70,  // УДП 513-102А
        118 to 68,  // УДП 513-102П
        119 to 50,  // УДП 513-02П
        120 to 59,  // ИП 212-02/Wh
        124 to 67,  // ИП 513-102
        125 to 49,  // ИП 513-02
        126 to 78,  // ИП 101-02-A1R/Wh
        127 to 73,  // ИП 101-102-A1R/Wh
        128 to 69,  // УДП 513-102Д
        129 to 51,  // УДП 513-02Д
        130 to 52,  // УДП 513-02А
        148 to 65,  // МР-1
        149 to 66,  // МР-4
        213 to 71,  // ИП 212-03/Wh (реакции идентичны 102 — единый dev_type)
        225 to 85,  // ИП 212-103/Wh
        226 to 40,  // ОР-Р-01 (исправлено с 53)
        246 to 86,  // ОР-102
        657 to 87,  // МДА-201-1
        658 to 44,  // РР-03-250
        8 to 87,    // МДА-201-3
        972 to 91,  // МДА-201-1ДР
        974 to 93,  // МДА-201-2ДР
        976 to 92   // МДА-201-3ДР
        // 62 (АМР-4) — dev_type берётся по субдевайсу, см. AMR4.subDevices
    )

    // dev_type для строки таблицы ППК/КС: сначала части составных блоков
    // (по имени субдевайса), затем обычные УСО по коду из серийника.
    // null — нет маппинга: генератор не пропускает молча, а собирает в отчёт
    fun devTypeFor(serial: String, rowType: String): Int? {
        for (t in COMPOSITE_BY_CODE.values) {
            t.subDevices.firstOrNull { it.title == rowType }?.let { return it.devType }
        }
        val code = codeOf(serial) ?: return null
        return DEV_TYPE_BY_CODE[code]
    }
}
