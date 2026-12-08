package com.example.yourapp.ui.generator

// Параметры мастера генерации ППК — заполняются на экране GenerationParamsActivity
data class GenerationParams(
    val jkName: String = "",
    val floors: String = "1-5",            // диапазон этажей, напр. «2-14»
    val typicalGroups: Int = 0,            // число типовых групп
    val flatsPerTypicalFloor: Int = 0,     // квартир на типовом этаже
    val ppcCount: Int = 1                  // число создаваемых ППК/КС
)

// Общее состояние мастера генерации — живёт в памяти процесса,
// передавать через Intent не нужно: экраны идут последовательно
object WizardState {

    // Параметры, введённые на первом шаге мастера
    var params: GenerationParams? = null

    // Названия типовых групп (КОР1, МГН, ЛХ…) — с экрана TypicalGroupsActivity
    var typicalNames: List<String> = emptyList()

    // Назначенные слоты типовых групп: ключ = номер группы (1..typicalGroups)
    var typicalSlots: MutableMap<Int, Set<Int>> = mutableMapOf()

    // Назначенные слоты квартир: ключ = позиция квартиры (1..flatsPerTypicalFloor)
    var uniqueSlots: MutableMap<Int, Set<Int>> = mutableMapOf()

    // Суффикс уникальных групп («кв» по умолчанию)
    var uniqueSuffix: String = "кв"

    // Имя ЖК/Дома, куда пишем таблицы
    var jkName: String = ""

    // Названия создаваемых ППК/КС
    var ppcNames: List<String> = emptyList()

    // Сброс мастера перед новым прогоном — вызывайте при входе в GenerationParamsActivity
    fun reset() {
        params = null
        typicalNames = emptyList()
        typicalSlots = mutableMapOf()
        uniqueSlots = mutableMapOf()
        uniqueSuffix = "кв"
        ppcNames = emptyList()
    }
}
