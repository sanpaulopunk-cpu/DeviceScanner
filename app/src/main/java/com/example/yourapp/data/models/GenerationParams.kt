package com.example.yourapp.data.models

import java.io.Serializable

data class GenerationParams(
    val floors: String,                  // "1-25"
    val exclusions: String,              // "2,13"
    val flatsPerTypicalFloor: Int,       // квартир на типовом этаже
    val flatsPerExceptionFloors: String, // "2:15,13:3" — этаж:количество
    val typicalGroups: Int,              // типовые группы (названия на след. экране)
    val firstFlat: Int                   // № первой квартиры ПЕРВОГО этажа диапазона
     // Приписка динамической группы: по умолчанию "кв"
    val dynamicPrefix: String = "кв",   // стоит перед числом
    val dynamicSuffix: String = "",     // стоит после числа
    val dynamicAtEnd: Boolean = false   // false = приписка спереди, true = сзади
) : Serializable
