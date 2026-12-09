package com.example.devicescanner.ui.generator

// Общее состояние мастера генерации между экранами.
// Живёт, пока работает приложение; сбрасывается при входе в новую генерацию
object WizardState {
    var jkName: String = ""
    var params: com.example.yourapp.data.models.GenerationParams? = null
    var ppcNames: List<String> = emptyList()
    var typicalNames: List<String> = emptyList()
    var typicalSlots: MutableMap<Int, Set<Int>> = mutableMapOf()
    var uniqueSuffix: String = "кв"
    var uniqueSlots: MutableMap<Int, Set<Int>> = mutableMapOf()
    var exceptionFlats: MutableMap<Int, Int> = mutableMapOf()
    var exceptionFloorList: MutableList<Int> = mutableListOf()

    // Полный сброс состояния мастера — вызывается при входе в новую генерацию,
    // чтобы слоты и названия прошлой генерации не подмешивались в новую
    fun reset() {
        jkName = ""
        params = null
        ppcNames = emptyList()
        typicalNames = emptyList()
        typicalSlots.clear()
        uniqueSuffix = "кв"
        uniqueSlots.clear()
        exceptionFlats.clear()
        exceptionFloorList.clear()
    }
}
