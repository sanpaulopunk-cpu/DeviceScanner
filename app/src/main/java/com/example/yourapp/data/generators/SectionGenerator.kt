package com.example.yourapp.data.generators

import com.example.yourapp.data.models.GenerationParams
import com.example.yourapp.data.models.Section
import com.example.yourapp.data.models.Slot
import com.example.yourapp.data.models.Zone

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
    
    // Проходимся по всем этажам от startFloor до floor
    for (f in startFloor..(floor - 1)) {
        // Добавляем количество квартир на текущем этаже
        val flats = flatsOnFloor(f, params, exceptionFlats)
        flat += flats
    }
    
    return flat
}

    fun generate(
        params: GenerationParams,
        typicalGroupNames: List<String>,
        uniqueSuffix: String,
        exceptionFlats: Map<Int, Int> = emptyMap()
    ): Section {
        val (startFloor, endFloor) = parseFloorsRange(params.floors)
        val slots = mutableListOf<Slot>()
        val zones = mutableListOf<Zone>()

        typicalGroupNames.forEachIndexed { idx, name ->
            zones.add(Zone(number = idx + 1, name = name, slotNumbers = emptyList()))
        }

        for (floor in startFloor..endFloor) {
            val flats = flatsOnFloor(floor, params, exceptionFlats)
            val base = firstFlatOnFloor(floor, startFloor, params, exceptionFlats)
            for (i in 0 until flats) {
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
        return "$flat$suffix"
    }
}
