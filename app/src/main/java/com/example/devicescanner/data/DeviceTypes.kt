package com.example.devicescanner.data


// Библиотека типов устройств: код модели (цифры 3–6 серийного номера) → короткий тип (ИПД, ИПР, УДП…).
// Источник: «Модели устройств 2026-1.xlsx». Библиотека дополняется по мере появления новых кодов —
// просто добавляйте строки в CODE_TO_TYPE.
object DeviceTypes {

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

    // Код модели → короткий тип (ИПД, ИПР, УДП и т. д.)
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
