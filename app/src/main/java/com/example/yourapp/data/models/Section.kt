package com.example.yourapp.data.models

data class Section(
    val id: String,
    val floors: List<Int>,
    val zones: List<Zone>,
    val ppcs: List<PPC>,
    val slots: List<Slot>
)
