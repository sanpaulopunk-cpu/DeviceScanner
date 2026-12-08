package com.example.yourapp.data.generators

import com.example.yourapp.data.models.GenerationParams
import com.example.yourapp.data.models.PPC
import com.example.yourapp.data.models.Section
import com.example.yourapp.data.models.Slot
import com.example.yourapp.data.models.Zone

object SectionGenerator {

    fun generate(
        params: GenerationParams,
        zoneTemplate: String,
        ppcNames: List<String>
    ): Section {
        val (startFloor, endFloor) = parseFloorsRange(params.floors)
        val excludedFloors = parseExclusions(params.exclusions)

        val zones = generateZones(params.groups, zoneTemplate)
        val ppcs = ppcNames.mapIndexed { index, name ->
            PPC(id = "PPC_${index + 1}", name = name)
        }
        val slots = generateSlots(params.groups, startFloor, endFloor, excludedFloors, params.firstFlat)

        return Section(
            id = "section_${System.currentTimeMillis()}",
            floors = (startFloor..endFloor).filter { it !in excludedFloors },
            zones = zones,
            ppcs = ppcs,
            slots = slots
        )
    }

    private fun parseFloorsRange(floors: String): Pair<Int, Int> {
        val parts = floors.split("-").map { it.trim().toInt() }
        return parts[0] to parts[1]
    }

    private fun parseExclusions(exclusions: String): Set<Int> {
        if (exclusions.isBlank()) return emptySet()
        return exclusions.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
    }

    private fun generateZones(groups: Int, zoneTemplate: String): List<Zone> {
        return (1..groups).map { groupNum ->
            Zone(
                number = groupNum,
                name = zoneTemplate.replace("{N}", groupNum.toString()),
                slotNumbers = emptyList()
            )
        }
    }

    private fun generateSlots(
        groups: Int,
        startFloor: Int,
        endFloor: Int,
        excludedFloors: Set<Int>,
        firstFlat: Int
    ): List<Slot> {
        val slots = mutableListOf<Slot>()
        var currentFlat = firstFlat
        for (floor in startFloor..endFloor) {
            if (floor in excludedFloors) continue
            for (group in 1..groups) {
                slots.add(
                    Slot(
                        slotNumber = slots.size + 1,
                        flatNumber = currentFlat,
                        floor = floor,
                        groupId = group,
                        servicePPCNumber = floor
                    )
                )
                currentFlat++
            }
        }
        return slots
    }
}
