package com.example.devicescanner.data

// Логика привязки составных УСО (АМР-4): распознавание, привязка подряд, допривязка.
// Файл не знает про UI: экраны вызывают его функции и получают готовые решения.

object CompositeBinding {

    // ===== Точка входа для отсканированного HEX =====

    // Результат анализа отсканированного HEX части АМР-4
    data class ScanDecision(
        val type: DeviceType,          // всегда AMR4 (для МДА-201 добавим позже)
        val baseHex: String,           // базовый HEX блока (HEX самогО АМР)
        val blockFound: Boolean,       // есть ли блок в таблице привязок
        val part: SubDevice?,          // какая часть отсканирована (null — не удалось определить)
        val missing: List<SubDevice>   // непривязанные части (пусто, если всё привязано)
    )

    // Что делать с отсканированным HEX:
    //  - blockFound = false и part == null  → не АМР-4, обычное УСО (старый сценарий)
    //  - blockFound = false                 → первый запуск: полный мастер
    //  - blockFound = true, part == null    → отсканирован сам АМР: карточка блока или «Допривязать»
    //  - blockFound = true, part != null    → отсканирована часть: меню части
    fun analyze(hex: String, boundHexes: Collection<String>): ScanDecision? {
        val h = DeviceTypes.hexToInt(hex) ?: return null   // не HEX → обычное УСО
        val type = DeviceTypes.AMR4

        // 1. Ищем блок в таблице: у составного блока в таблице лежат все 10 HEX частей.
        //    Перебираем возможные базы и ищем совпадение с уже привязанными HEX.
        val boundSet = boundHexes.map { DeviceTypes.hexToInt(it) }.filterNotNull().toSet()
        var knownBase: Int? = null
        for (candidate in DeviceTypes.candidateBases(hex, type)) {
            if (boundSet.contains(candidate)) { knownBase = candidate; break }
        }

        val base = knownBase ?: run {
            // Блока в таблице нет. Если отсканировали что-то в диапазоне HEX, похожем на АМР-семейство,
            // считаем это частью нового блока; иначе — обычное УСО.
            // TODO: если у производителя есть точные вилки HEX/серийников для АМР —
            //  заменить проверку на них. Пока: любой HEX считается допустимой базой,
            //  различение делается по коду модели серийника (compositeOf).
            return ScanDecision(type, DeviceTypes.intToHex(h), false,
                part = DeviceTypes.findPart(type, DeviceTypes.intToHex(h), hex)
                        ?: type.subDevices[0],   // первый запуск: считаем, что отсканирован АМР
                missing = type.subDevices.drop(1)   // всё, кроме обязательного АМР
            )
        }

        val baseHex = DeviceTypes.intToHex(base)
        return ScanDecision(
            type = type,
            baseHex = baseHex,
            blockFound = true,
            part = DeviceTypes.findPart(type, baseHex, hex),
            missing = DeviceTypes.missingParts(type, baseHex, boundHexes)
        )
    }

    // ===== Привязка подряд со слота N =====
    // Части раскладываются по порядку offset (АМР → реле → выходы → входы),
    // занятые слоты перескакиваются. Возвращает список подготовленных записей.

    data class SlotRecord(
        val slot: Int,
        val hex: String,
        val title: String,      // «АМР», «АМР-реле», …
        val deviceType: String, // «АМР-4»
        val parentCode: String  // базовый HEX блока — общий для всех частей
    )

    fun planConsecutive(
        baseHex: String,
        picked: List<SubDevice>,
        startSlot: Int,
        occupied: (Int) -> Boolean
    ): List<SlotRecord> {
        val offline = baseHex.isBlank()   // офлайн: HEX неизвестен, запишем пустым
        val records = mutableListOf<SlotRecord>()
        var slot = startSlot
        for (sub in picked.sortedBy { it.offset }) {
            while (occupied(slot)) slot++
            val hex = if (offline) "" else DeviceTypes.partHex(baseHex, sub.offset) ?: continue
            records += SlotRecord(
                slot = slot,
                hex = hex,
                title = sub.title,
                deviceType = DeviceTypes.AMR4.title,
                parentCode = baseHex.uppercase()
            )
            slot++
        }
        return records
    }
}
