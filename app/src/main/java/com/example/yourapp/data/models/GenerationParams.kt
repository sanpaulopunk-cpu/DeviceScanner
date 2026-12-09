package com.example.yourapp.data.models

data class GenerationParams(
    val floors: String,
    val exclusions: String,
    val flatsPerTypicalFloor: Int,
    val flatsPerExceptionFloors: String,
    val typicalGroups: Int,
    val firstFlat: Int,
    // Приписка динамической группы; по умолчанию «кв», можно стереть
    val dynamicPrefix: String = "кв",
    val dynamicSuffix: String = "",
    val dynamicAtEnd: Boolean = false
)

// Имя динамической группы: приписка + номер квартиры без пробелов.
// Если приписку стёрли — имя состоит только из числа ("105")
fun dynamicGroupName(flat: Int, p: GenerationParams): String =
    if (p.dynamicAtEnd) "$flat${p.dynamicSuffix}"
    else "${p.dynamicPrefix}$flat"
