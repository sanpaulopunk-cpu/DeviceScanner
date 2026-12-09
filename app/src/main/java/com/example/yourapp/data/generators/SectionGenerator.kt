package com.example.yourapp.data.generators

import com.example.yourapp.data.models.GenerationParams
import com.example.yourapp.data.models.Section
import com.example.yourapp.data.models.Slot
import com.example.yourapp.data.models.Zone
import com.example.yourapp.data.models.dynamicGroupName

object SectionGenerator {

    fun parseFloorsRange(spec: String): Pair<Int, Int> {
        val parts = spec.split("-").map { it.trim().toIntOrNull() }
        val a = parts.getOrNull(0) ?: 1
        val b = parts.getOrNull(1) ?: a
        return if (a <= b) a to b else b to a
    }

    fun parseExclusions(spec: String): Set<Int> =
        spec.split(",", ";", " ").mapNotNull { it.trim().toIntOrNull() }.toSet()

    // Квартир на этаже: для этажей-исключений берём значение из карты
    // (0 = на этаже нет УСО), иначе типовое
    fun flatsOnFloor(
        floor: Int,
        params: GenerationParams,
        exceptionFlats: Map<Int, Int> = emptyMap()
    ): Int {
        if (floor in parseExclusions(params.exclusions)) {
            if (exceptionFlats.containsKey(floor)) return exceptionFlats[floor] ?: 0
            return params.flatsPerTypicalFloor
        }
        return params.flatsPerTypicalFloor
    }

    // Формула: база этажа F = firstFlat + Σ квартир этажей от начала до F-1.
    // Квартира с порядковым номером i (с 1): база + i - 1.
    fun firstFlatOnFloor(
        floor: Int,
        startFloor: Int,
        params: GenerationParams,
        exceptionFlats: Map<Int, Int> = emptyMap()
    ): Int {
        var flat = params.firstFlat
        for (f in startFloor..(floor - 1)) {
            val flats = flatsOnFloor(f, params, exceptionFlats)
            flat += flats
        }
        return flat
    }

    // ---------- реестр групп ППК (нумерация с 1 на каждом этаже) ----------

    // Группа одного ППК (этажа): номер всегда с 1 внутри этажа.
    // Сначала типовые (имя одинаково на любом этаже),
    // затем по одной динамической на квартиру (имя = приписка + № квартиры)
    data class PpkGroup(val no: Int, val name: String, val isDynamic: Boolean)

    fun groupsForFloor(
        floor: Int,
        params: GenerationParams,
        typicalGroupNames: List<String>,
        exceptionFlats: Map<Int, Int> = emptyMap()
    ): List<PpkGroup> {
        val (startFloor, _) = parseFloorsRange(params.floors)
        val list = mutableListOf<PpkGroup>()

        typicalGroupNames.forEachIndexed { idx, name ->
            list.add(PpkGroup(no = idx + 1, name = name, isDynamic = false))
        }

        val flats = flatsOnFloor(floor, params, exceptionFlats)
        val base = firstFlatOnFloor(floor, startFloor, params, exceptionFlats)
        for (i in 0 until flats) {
            list.add(
                PpkGroup(
                    no = params.typicalGroups + i + 1,
                    name = dynamicGroupName(base + i, params), // «кв105» без пробелов
                    isDynamic = true
                )
            )
        }
        return list
    }

    // Имя группы по её номеру внутри ППК этажа — единая точка правды.
    // Движок, экспорт и печать этикеток зовут именно её
    fun groupNameFor(
        floor: Int,
        groupNo: Int,
        params: GenerationParams,
        typicalGroupNames: List<String>,
        exceptionFlats: Map<Int, Int> = emptyMap()
    ): String =
        groupsForFloor(floor, params, typicalGroupNames, exceptionFlats)
            .firstOrNull { it.no == groupNo }?.name.orEmpty()

    // Секция #GROUPS одного ППК в формате CSV приложения
    fun groupsCsv(
        floor: Int,
        params: GenerationParams,
        typicalGroupNames: List<String>,
        exceptionFlats: Map<Int, Int> = emptyMap()
    ): String {
        val sb = StringBuilder()
        sb.appendLine("#GROUPS")
        groupsForFloor(floor, params, typicalGroupNames, exceptionFlats).forEach { g ->
            sb.appendLine("${g.no};${g.name};${if (g.isDynamic) "Д" else "Т"}")
        }
        return sb.toString()
    }

    // ---------- генерация секции ----------

    fun generate(
    params: GenerationParams,
    typicalGroupNames: List<String>,
    uniqueSuffix: String,
    exceptionFlats: Map<Int, Int> = emptyMap()
): Section {
    val (startFloor, endFloor) = parseFloorsRange(params.floors)
    val slots = mutableListOf<Slot>()
    val zones = mutableListOf<Zone>()

    // Типовые группы — общие для всей секции, их имена не зависят от этажа
    typicalGroupNames.forEachIndexed { idx, name ->
        zones.add(Zone(number = idx + 1, name = name, slotNumbers = emptyList()))
    }

    // Добавляем слоты для типовых групп
    val typicalSlotStart = 1
    typicalGroupNames.forEachIndexed { idx, _ ->
        val slotsForGroup = WizardState.typicalSlots[idx + 1] ?: return@forEachIndexed
        slotsForGroup.forEach { slotNumber ->
            slots.add(Slot(slotNumber = slotNumber, flatNumber = 0, floor = 0, groupId = idx + 1, servicePPCNumber = 0))
        }
    }

    for (floor in startFloor..endFloor) {
        val flats = flatsOnFloor(floor, params, exceptionFlats)
        val base = firstFlatOnFloor(floor, startFloor, params, exceptionFlats)
        for (i in 0 until flats) {
            // groupId — номер группы ВНУТРИ ППК этажа: типовые 1..typicalGroups,
            // динамические дальше. На следующем этаже счётчик снова с 1 —
            // это выполняется само, т.к. i стартует с нуля на каждом этаже
            slots.add(
                Slot(
                    slotNumber = slots.size + 1,
                    flatNumber = base + i,
                    floor = floor,
                    groupId = params.typicalGroups + i + 1,
                    servicePPCNumber = floor
                )
            )
        }
    }

    return Section(
        id = "section_${System.currentTimeMillis()}",
        floors = (startFloor..endFloor).toList(),
        zones = zones,
        ppcs = emptyList(),
        slots = slots
    )
}

    // Имя динамической группы (сохранено для совместимости со старыми вызовами).
    // Теперь приписка стоит СПЕРЕДИ: «кв105», без пробелов —
    // независимо от того, что передано в suffix
    fun uniqueGroupName(
        groupId: Int,
        floor: Int,
        startFloor: Int,
        params: GenerationParams,
        suffix: String,
        exceptionFlats: Map<Int, Int> = emptyMap()
    ): String {
        val position = groupId - params.typicalGroups
        val flat = firstFlatOnFloor(floor, startFloor, params, exceptionFlats) + position - 1
        return dynamicGroupName(flat, params)
    }
}
