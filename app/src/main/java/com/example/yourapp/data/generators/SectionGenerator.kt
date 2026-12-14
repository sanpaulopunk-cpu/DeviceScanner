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

    // ---------- имена ППК/КС ----------

    // Универсальное имя без коллизий: если base свободен — вернёт base,
// иначе «base.N», N = максимальный существующий суффикс + 1
fun uniqueName(base: String, existing: Collection<String>): String {
    if (existing.none { it == base }) return base
    var max = 1
    for (name in existing) {
        if (!name.startsWith("$base.")) continue
        name.removePrefix("$base.").toIntOrNull()?.let { if (it > max) max = it }
    }
    return "$base.${max + 1}"
}

// Имя ППК/КС по умолчанию: «секция.этаж» (секция «0», если не указана)
fun nextPpkName(section: String, floor: Int, existingNames: Collection<String>): String =
    uniqueName("$section.$floor", existingNames)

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
                    no = typicalGroupNames.size + i + 1,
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
        typicalSlots: Map<Int, Set<Int>> = emptyMap(),
        uniqueSlots: Map<Int, Set<Int>> = emptyMap(),
        exceptionFlats: Map<Int, Int> = emptyMap()
    ): Section {
        val (startFloor, endFloor) = parseFloorsRange(params.floors)
        val slots = mutableListOf<Slot>()
        val zones = mutableListOf<Zone>()

        typicalGroupNames.forEachIndexed { idx, name ->
            zones.add(Zone(number = idx + 1, name = name, slotNumbers = emptyList()))
        }

        for (floor in startFloor..endFloor) {
            // Раскладка слотов повторяется на каждом этаже-ППК:
            // нумерация слотов внутри каждого ППК всегда с 1
            val used = mutableSetOf<Int>()

            // 1. Типовые группы — слоты из пикера TypicalGroupsActivity
            typicalSlots.forEach { (groupNo, slotSet) ->
                slotSet.forEach { sn ->
                    used.add(sn)
                    slots.add(
                        Slot(
                            slotNumber = sn,
                            flatNumber = 0,
                            floor = floor,
                            groupId = groupNo,
                            servicePPCNumber = floor
                        )
                    )
                }
            }

            // 2. Квартиры — слоты из пикера UniqueGroupsActivity,
            //    у квартиры без выбора — первый свободный слот ППК
            val flats = flatsOnFloor(floor, params, exceptionFlats)
            val base = firstFlatOnFloor(floor, startFloor, params, exceptionFlats)
            for (i in 0 until flats) {
                val groupId = typicalGroupNames.size + i + 1
                val planned = uniqueSlots[i + 1].orEmpty()
                if (planned.isNotEmpty()) {
                    planned.forEach { sn ->
                        used.add(sn)
                        slots.add(
                            Slot(
                                slotNumber = sn,
                                flatNumber = base + i,
                                floor = floor,
                                groupId = groupId,
                                servicePPCNumber = floor
                            )
                        )
                    }
                } else {
                    var sn = 1
                    while (sn in used && sn < 250) sn++
                    if (sn in used) continue   // все 250 заняты — квартиру пропускаем, дубль не создаём
                    used.add(sn)
                    slots.add(
                        Slot(
                            slotNumber = sn,
                            flatNumber = base + i,
                            floor = floor,
                            groupId = groupId,
                            servicePPCNumber = floor
                        )
                    )
                }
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
