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
        spec.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()

    fun parseExceptionCounts(spec: String): Map<Int, Int> =
        spec.split(",").mapNotNull { part ->
            val p = part.trim()
            if (p.isEmpty()) return@mapNotNull null
            val kv = p.split(":")
            val floor = kv.getOrNull(0)?.trim()?.toIntOrNull() ?: return@mapNotNull null
            val count = kv.getOrNull(1)?.trim()?.toIntOrNull() ?: return@mapNotNull null
            floor to count
        }.toMap()

    fun flatsOnFloor(floor: Int, params: GenerationParams): Int {
        if (floor in parseExclusions(params.exclusions)) {
            val counts = parseExceptionCounts(params.flatsPerExceptionFloors)
            return counts[floor] ?: params.flatsPerTypicalFloor
        }
        return params.flatsPerTypicalFloor
    }

    // Формула: база этажа F = firstFlat + Σ квартир этажей от начала до F-1.
    // Квартира с порядковым номером i (с 1): база + i - 1 — см. generate() и uniqueGroupName().
    fun firstFlatOnFloor(floor: Int, startFloor: Int, params: GenerationParams): Int {
        var flat = params.firstFlat
        for (f in startFloor until floor) {
            flat += flatsOnFloor(f, params)
        }
        return flat
    }

    fun generate(
        params: GenerationParams,
        typicalGroupNames: List<String>,
        uniqueSuffix: String
    ): Section {
        val (startFloor, endFloor) = parseFloorsRange(params.floors)
        val slots = mutableListOf<Slot>()
        val zones = mutableListOf<Zone>()

        typicalGroupNames.forEachIndexed { idx, name ->
            zones.add(Zone(number = idx + 1, name = name, slotNumbers = emptyList()))
        }

        for (floor in startFloor..endFloor) {
            val flats = flatsOnFloor(floor, params)
            val base = firstFlatOnFloor(floor, startFloor, params)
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
        suffix: String
    ): String {
        val position = groupId - params.typicalGroups
        val flat = firstFlatOnFloor(floor, startFloor, params) + position - 1
        return "$flat$suffix"
    }
}
