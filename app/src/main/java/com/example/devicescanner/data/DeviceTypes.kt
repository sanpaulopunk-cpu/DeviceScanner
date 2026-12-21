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

data class DeviceType(
    val code: Int?,
    val title: String,
    val slotCount: Int,
    val subDevices: List<SubDevice> = emptyList(),
    val hexPerSub: Boolean = false
)

object DeviceTypes {

    // ---------- АМР-4: блок из 10 слотов, HEX частей по убыванию от базового ----------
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

    // ---------- МДА-201-1/-2/-3: комплект из N единиц, у каждой свой HEX ----------
    fun mda201(units: Int, code: Int?): DeviceType = DeviceType(
        code = code,
        title = "МДА-201-$units",
        slotCount = units,
        hexPerSub = false,
        subDevices = (1..units).map {
            SubDevice("МДА-201-$units №$it", it - 1, devType = 87)
        }
    )

    // ---------- МДА-201-хДР: составные, как АМР, но пока один слот на комплект ----------
    // Решение 17.12: до выяснения раскладки HEX (уменьшение как у АМР или +1)
    // комплект регистрируем одним слотом. Когда направление HEX подтвердится —
    // меняем slotCount на units, включаем hexPerSub и раскладываем части.
    private fun mda201dr(title: String, devType: Int): DeviceType = DeviceType(
        code = null,
        title = title,
        slotCount = 1,
        hexPerSub = false,
        subDevices = listOf(SubDevice(title, 0, required = true, devType = devType))
    )

    private val COMPOSITE_BY_CODE: Map<Int, DeviceType> = mapOf(
        62  to AMR4,
        7   to mda201(2, 7),      // МДА-201-2 (код модели 1007 → читаем 007)
        657 to mda201(1, 657),    // МДА-201-1
        8   to mda201(3, 8),      // МДА-201-3
        972 to mda201dr("МДА-201-1ДР", 91),
        974 to mda201dr("МДА-201-2ДР", 93),
        976 to mda201dr("МДА-201-3ДР", 92)
    )

    fun compositeOf(serial: String): DeviceType? {
        val code = codeOf(serial) ?: return null
        return COMPOSITE_BY_CODE[code]
    }

    // ---------- Работа с HEX блока АМР-4 (без изменений) ----------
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

    // ---------- Обычные (несоставные) УСО ----------

    // Код модели: всегда и везде ТОЛЬКО цифры 4–6 серийника.
    // 4-значные коды нового поколения лежат на позициях 3–6, поэтому чтение
    // позиций 4–6 автоматически даёт их «хвост»: 8026 → 026, 7969 → 969,
    // 1007 → 007, 8972/8974/8976 → 972/974/976. Отдельных правил не нужно.
    fun codeOf(serial: String): Int? =
        if (serial.length < 6) null
        else serial.take(6).takeLast(3).toIntOrNull()

    fun shortType(serial: String): String? {
        val code = codeOf(serial) ?: return null
        return CODE_TO_TYPE[code]
    }

    fun identify(serial: String): String? = shortType(serial)

    fun hexOf(serial: String): String =
        serial.toLongOrNull()?.toString(16)?.uppercase() ?: serial

    // Код модели → короткий тип. Все ключи трёхзначные (позиции 4–6 серийника).
    // 294 (БИ) и 107 (МПИ) — не УСО, слотов не имеют: в конфигурацию не попадают,
    // оставлены только чтобы тип опознавался и не ругался «неизвестный серийник».
    private val CODE_TO_TYPE: Map<Int, String> = mapOf(
        7 to "МДА",      // МДА-201-2 (из 1007)
        8 to "МДА",      // МДА-201-3
        19 to "ИПД",     // ИП 212-01
        26 to "ИПДЛ",    // ИП 212-75 (исп.60), из 8026
        30 to "УДП",
        34 to "ИПР",     // ИП 513-01-В
        35 to "ОР",      // ОР-101
        58 to "АР",
        62 to "АМР",     // АМР-4 (и варианты с кодом 1062 → читается как 062)
        107 to "МПИ",    // не УСО
        111 to "МДА",    // МДА-101-1
        113 to "ИПД",    // ИП 212-102/Wh
        117 to "УДП",
        118 to "УДП",
        119 to "УДП",
        120 to "ИПД",    // ИП 212-02/Wh
        124 to "ИПР",    // ИП 513-102
        125 to "ИПР",    // ИП 513-02
        126 to "ИПТ",
        127 to "ИПТ",
        128 to "УДП",
        129 to "УДП",
        130 to "УДП",
        148 to "МР",
        149 to "МР",
        213 to "ИПД",    // ИП 212-03/Wh
        225 to "ИПД",    // ИП 212-103/Wh
        226 to "ОР",     // ОР-Р-01
        246 to "ОР",     // ОР-102
        294 to "БИ",     // не УСО
        501 to "МДА",
        656 to "КС",
        657 to "МДА",    // МДА-201-1
        658 to "РР",     // РР-03-250
        969 to "ИПП",    // ИП 329/330-101-1 (из 7969)
        972 to "МДА",    // МДА-201-1ДР
        974 to "МДА",    // МДА-201-2ДР
        976 to "МДА"     // МДА-201-3ДР
    )

    // ---------- Слой 1 типовой конфигурации: dev_type по коду модели ----------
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
        213 to 71,  // ИП 212-03/Wh — единый dev_type с 102 (реакции идентичны)
        225 to 85,  // ИП 212-103/Wh
        226 to 40,  // ОР-Р-01
        246 to 86,  // ОР-102
        657 to 87,  // МДА-201-1
        658 to 44,  // РР-03-250
        7 to 87,    // МДА-201-2
        8 to 87,    // МДА-201-3
        969 to 89,  // ИП 329/330-101-1
        972 to 91,  // МДА-201-1ДР
        974 to 93,  // МДА-201-2ДР
        976 to 92   // МДА-201-3ДР
        // 62 (АМР-4) — dev_type берётся по субдевайсу из AMR4.subDevices
    )

    // dev_type для строки таблицы ППК/КС: сначала части составных блоков
    // (по имени субдевайса), затем обычные УСО по коду из серийника.
    // null — нет маппинга: генератор не пропускает молча, а собирает в отчёт.
    //
    // ВНИМАНИЕ (P1 ревью): serial здесь — ТОЛЬКО заводской серийник прибора.
    // Передавать HEX устройства запрещено: HEX вида «123119» — это десятичное
    // число, и codeOf() разберёт его как код модели 119 → несуществующий тип
    // 50. Если заводской серийник в строке пуст — возвращаем null (тип 0),
    // такую строку отсечёт validate() в UsoConfigWriter с внятной причиной.
    fun devTypeFor(serial: String, rowType: String): Int? {
        for (t in COMPOSITE_BY_CODE.values) {
            t.subDevices.firstOrNull { it.title == rowType }?.let { return it.devType }
        }
        val code = codeOf(serial) ?: return null
        return DEV_TYPE_BY_CODE[code]
    }
}
