package com.example.devicescanner.data


// ===== Составные УСО =====
// Часть составного УСО: занимает свой слот внутри блока.
// offset — смещение HEX части от базового HEX блока (HEX части = baseHex - offset).
// required — обязательная часть (у АМР-4 это сам АМР, привязывается всегда).
data class SubDevice(
    val title: String,
    val offset: Int,
    val required: Boolean = false
)

// Составной тип устройства.
// subDevices — части, HEX которых вычисляется от базового (АМР-4: 10 HEX подряд по убыванию).
// Для комплектов, где каждая единица имеет свой собственный HEX/серийник (МДА-201-*),
// части перечисляются только как справочник «что входит в комплект»:
// каждая единица привязывается своим отсканированным HEX в любой слот.
data class DeviceType(
    val code: Int?,                 // код модели из серийника (null — если определяется иначе)
    val title: String,
    val slotCount: Int,             // сколько слотов занимает весь блок/комплект
    val subDevices: List<SubDevice> = emptyList(),
    val hexPerSub: Boolean = false  // true — HEX части = базовый HEX минус offset (АМР-4)
)


// Библиотека типов устройств: код модели (цифры 3–6 серийного номера) → короткий тип (ИПД, ИПР, УДП…).
// Источник: «Модели устройств 2026-1.xlsx». Библиотека дополняется по мере появления новых кодов —
// просто добавляйте строки в CODE_TO_TYPE.
object DeviceTypes {

    // ---------- АМР-4: блок из 10 слотов, HEX частей идут по убыванию от базового ----------
    // Пример: АМР = 642b9, реле = 642b8, … , АМР-вход 1 = 642b0
    val AMR4: DeviceType = DeviceType(
        code = 62,                  // код «АМР» из справочника ниже; если у АМР-4 другой код — поправить здесь
        title = "АМР-4",
        slotCount = 10,
        hexPerSub = true,
        subDevices = listOf(
            SubDevice("АМР",         0, required = true),
            SubDevice("АМР-реле",    1),
            SubDevice("АМР-выход 4", 2),
            SubDevice("АМР-выход 3", 3),
            SubDevice("АМР-выход 2", 4),
            SubDevice("АМР-выход 1", 5),
            SubDevice("АМР-вход 4",  6),
            SubDevice("АМР-вход 3",  7),
            SubDevice("АМР-вход 2",  8),
            SubDevice("АМР-вход 1",  9)
        )
    )

    // ---------- МДА-201-1/-2/-3: комплект из 1/2/3 единиц, у каждой свой HEX/серийник ----------
    fun mda201(units: Int): DeviceType = DeviceType(
        code = null,                // коды моделей МДА-201-* пока не известны — см. COMPOSITE_BY_CODE
        title = "МДА-201-$units",
        slotCount = units,
        hexPerSub = false,
        subDevices = (1..units).map { SubDevice("МДА-201-$units №$it", it - 1) }
    )

    // Реестр составных УСО: код модели → тип.
    // TODO: вписать коды моделей МДА-201-1/-2/-3 (и МДА-101-*) из «Модели устройств 2026-1.xlsx»:
    //   put(<код>, mda201(1)); put(<код>, mda201(2)); put(<код>, mda201(3))
    private val COMPOSITE_BY_CODE: Map<Int, DeviceType> = mapOf(
        62 to AMR4
    )

    // Возвращает составной тип по серийнику (код модели) или null для обычных УСО
    fun compositeOf(serial: String): DeviceType? {
        val code = codeOf(serial) ?: return null
        return COMPOSITE_BY_CODE[code]
    }


    // ---------- Работа с HEX блока АМР-4 ----------

    private fun hexToInt(hex: String): Int? =
        hex.trim().removePrefix("0x").removePrefix("0X").toIntOrNull(16)

    private fun intToHex(value: Int): String = value.toString(16).uppercase()

    // HEX части блока: базовый HEX (сам АМР) минус смещение.
    // partHex("642b9", 2) → "642B7"
    fun partHex(baseHex: String, offset: Int): String? {
        val base = hexToInt(baseHex) ?: return null
        return intToHex(base - offset)
    }

    // Все части блока с их HEX (для проверки таблицы привязок и сводки)
    fun blockHexes(type: DeviceType, baseHex: String): List<Pair<SubDevice, String>> {
        if (!type.hexPerSub) return emptyList()
        return type.subDevices.mapNotNull { sub ->
            partHex(baseHex, sub.offset)?.let { sub to it }
        }
    }

    // Определяет часть блока по отсканированному HEX.
    // baseHex — HEX самоѓо АМР (из таблицы привязок). Возвращает null, если HEX не из этого блока.
    fun findPart(type: DeviceType, baseHex: String, scannedHex: String): SubDevice? {
        if (!type.hexPerSub) return null
        val base = hexToInt(baseHex) ?: return null
        val scanned = hexToInt(scannedHex) ?: return null
        val offset = base - scanned
        return if (offset in 0 until type.slotCount) type.subDevices[offset] else null
    }

    // Непривязанные части блока: сравниваем все 10 HEX блока с HEX из таблицы привязок.
    // boundHexes — HEX всех привязанных записей (лучше передавать все записи секции/проекта,
    // а не только блок: HEX части не может принадлежать другому УСО).
    fun missingParts(type: DeviceType, baseHex: String, boundHexes: Collection<String>): List<SubDevice> {
        if (!type.hexPerSub) return emptyList()
        val bound = boundHexes.map { it.trim().uppercase() }.toSet()
        return blockHexes(type, baseHex)
            .filter { (_, hex) -> hex !in bound }
            .map { (sub, _) -> sub }
    }

    // Возможные базовые HEX блока для отсканированного HEX, когда блока ещё нет в таблице:
    // отсканированной частью мог быть любой из 10 слотов блока.
    // Использование: перебрать кандидатов и проверить, есть ли записи с таким HEX в таблице —
    // совпадение = блок уже привязан, и тогда findPart скажет, какая это часть.
    fun candidateBases(scannedHex: String, type: DeviceType = AMR4): List<Int> {
        val h = hexToInt(scannedHex) ?: return emptyList()
        return (0 until type.slotCount).map { h + it }
    }


    // ---------- Обычные (несоставные) УСО — как было ----------

    // Извлекает код модели (цифры 3–6 серийного номера)
    // Пример: 1101292602000337 → 0129 → код 129
    fun codeOf(serial: String): Int? =
        serial.take(6).takeLast(4).toIntOrNull()

    // Возвращает короткий тип по серийнику
    fun shortType(serial: String): String? {
        val code = codeOf(serial) ?: return null
        return CODE_TO_TYPE[code]
    }

    // HEX‑представление серийного номера
    fun hexOf(serial: String): String =
        serial.toLongOrNull()?.toString(16)?.uppercase() ?: serial

    // Код модели → короткий тип (ИПД, ИПР, УДП и т. д.)
    private val CODE_TO_TYPE: Map<Int, String> = mapOf(
        8 to "МДА",
        19 to "ИПД",
        30 to "УДП",
        34 to "ИПР",
        35 to "ОР",
        58 to "АР",
        62 to "АМР",
        111 to "МДА",
        113 to "ИПД",
        117 to "УДП",
        118 to "УДП",
        119 to "УДП",
        124 to "ИПР",
        125 to "ИПР",
        126 to "ИПТ",
        127 to "ИПТ",
        128 to "УДП",
        129 to "УДП",
        130 to "УДП",
        148 to "МР",
        149 to "МР",
        213 to "ИПД",
        225 to "ИПД",
        246 to "ОР",
        294 to "БИ",
        501 to "МДА",
        656 to "КС",
        657 to "МДА",
        985 to "РР",
        1007 to "МДА",
        7969 to "ИПП",
        8026 to "ИПДЛ",
        8972 to "МДА",
        8974 to "МДА",
        8976 to "МДА"
    )

    // Функция идентификации: возвращает тип или null для неизвестных серийников
    fun identify(serial: String): String? {
        if (serial.length < 6 || !serial.startsWith("110")) return null
        val code = codeOf(serial) ?: return null
        return CODE_TO_TYPE[code] // тип или null = «неизв.»
    }
}
