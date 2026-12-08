package com.example.devicescanner.data.printer

// Размеры этикеток. 203 dpi ≈ 8 пикселей на мм
enum class LabelSize(val widthMm: Int, val heightMm: Int) {
    S20x20(20, 20),
    S25x15(25, 15),
    S30x15(30, 15);

    val widthPx: Int get() = widthMm * 8      // 160 / 200 / 240
    val heightPx: Int get() = heightMm * 8    // 160 / 120 / 120
    val shortName: String get() = "${widthMm}×${heightMm}"

    companion object {
        fun byName(s: String): LabelSize? = values().firstOrNull { it.shortName == s }
    }
}
