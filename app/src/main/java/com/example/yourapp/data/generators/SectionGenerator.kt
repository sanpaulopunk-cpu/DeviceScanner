object SectionGenerator {
    fun generate(
        params: GenerationParams,
        zoneTemplate: String,
        ppcNames: List<String>
    ): Section {
        // Парсим диапазон этажей
        val (startFloor, endFloor) = parseFloorsRange(params.floors)
        
        // Парсим исключения
        val excludedFloors = parseExclusions(params.exclusions)
        
        // Генерируем секции, этажи и слоты
        val sections = generateSections(startFloor, endFloor, excludedFloors, params.groups, zoneTemplate)
        // Создаём ППК с заданными именами
        val ppcs = ppcNames.mapIndexed { index, name ->
            PPC(id = "PPC_${index + 1}", name = name)
        }
        
        return Section(
            id = "section_${System.currentTimeMillis()}",
            floors = (startFloor..endFloor).filter { it !in excludedFloors },
            zones = generateZones(params.groups, zoneTemplate),
            ppcs = ppcs,
            slots = generateSlots(params.groups, startFloor, endFloor, excludedFloors, params.firstFlat)
        )
    }

    private fun parseFloorsRange(floors: String): Pair<Int, Int> {
        val parts = floors.split("-").map { it.trim().toInt() }
        return parts[0] to parts[1]
    }

    private fun parseExclusions(exclusions: String): Set<Int> {
        return exclusions.split(",").map { it.trim().toInt() }.toSet()
    }

    private fun generateSections(
        startFloor: Int,
        endFloor: Int,
        excludedFloors: Set<Int>,
        groups: Int,
        zoneTemplate: String
    ): List<Section> {
        // Здесь логика генерации секций
        return emptyList() // заглушка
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
            currentFlat++
        }
    }
    return slots
}
}
