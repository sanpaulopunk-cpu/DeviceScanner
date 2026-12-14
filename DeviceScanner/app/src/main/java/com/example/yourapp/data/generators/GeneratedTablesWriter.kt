package com.example.yourapp.data.generators

import com.example.yourapp.data.models.GenerationParams
import com.example.yourapp.data.models.Section
import java.io.File

// Создание CSV-таблиц ППК/КС из результата генерации.
// Ничего не перезаписывает: каждое имя уникально по построению.
// Вызывается финальной активностью мастера — хранилище остаётся в MainActivity
object GeneratedTablesWriter {

    private fun sanitizeName(name: String): String =
        name.trim().replace("/", "_").replace("\\", "_")

    fun create(
        section: Section,
        folder: File,
        params: GenerationParams,
        typicalNames: List<String>,
        exceptionFlats: Map<Int, Int>,
        sectionName: String,
        nameByFloor: Map<Int, String>
    ): Pair<Int, Int> {
        // Существующие имена ППК/КС этого ЖК/Дома — источник суффиксов дублей
        val existing = folder.listFiles { f -> f.isFile && f.name.endsWith(".csv") }
            ?.map { it.nameWithoutExtension }?.toMutableList() ?: mutableListOf()

        var created = 0
        var skipped = 0

        section.slots.groupBy { it.floor }.forEach { (floor, slotList) ->
            // Пользовательское имя приоритетнее, иначе «секция.этаж» (+суффикс при дубле)
            val base = nameByFloor[floor]?.takeIf { it.isNotBlank() }
                ?: "${sectionName.ifEmpty { "0" }}.$floor"
            val name = SectionGenerator.uniqueName(base, existing)

            val file = File(folder, "${sanitizeName(name)}.csv")
            // Двойная страховка: файл с таким именем не трогаем ни при каком раскладе
            if (file.exists()) {
                android.util.Log.w("Generation", "Таблица «$name» уже существует — пропущена")
                skipped++
                return@forEach
            }

            val sb = StringBuilder()
            sb.appendLine("#TABLE;Секция=$sectionName;Этаж=$floor")
            sb.append(
                SectionGenerator.groupsCsv(
                    floor, params, typicalNames, exceptionFlats = exceptionFlats
                )
            )
            sb.appendLine("#DEVICES")
            sb.appendLine("№;Тип;Серийный;HEX;№группы")
            slotList.sortedBy { it.slotNumber }.forEach { s ->
                sb.appendLine("${s.slotNumber};;;;${s.groupId}")
            }
            file.writeText(sb.toString())
            existing.add(name)   // чтобы следующие этажи этой же генерации не столкнулись
            created++
        }
        return created to skipped
    }
}
