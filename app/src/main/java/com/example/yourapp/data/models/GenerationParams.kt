package com.example.yourapp.data.models

import java.io.Serializable

data class GenerationParams(
    val floors: String,
    val exclusions: String,
    val groups: Int,
    val firstFlat: Int,
    val zoneDistribution: String
) : Serializable
