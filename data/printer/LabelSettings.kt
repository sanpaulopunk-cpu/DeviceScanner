package com.example.devicescanner.data.printer

import android.content.Context

// Настройки печати Niimbot: размер этикетки, режим буфера, плотность,
// состав наклейки (4 строки), режим авто-печати и разделитель частей.
// Всё хранится в SharedPreferences приложения.
object LabelSettings {

    private const val PREFS = "label_settings"

    // size_index = -1 — режим буфера 40×70 (10 фрагментов 20×14)
    private const val BUFFER_INDEX = -1

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------- размер ----------

    fun size(ctx: Context): LabelSize {
        val idx = prefs(ctx).getInt("size_index", 0)
        val all = LabelSize.values()
        return all[idx.coerceIn(0, all.size - 1)]
    }

    fun setSize(ctx: Context, size: LabelSize) {
        prefs(ctx).edit().putInt("size_index", LabelSize.values().indexOf(size)).apply()
    }

    fun isBufferMode(ctx: Context): Boolean =
        prefs(ctx).getInt("size_index", 0) == BUFFER_INDEX

    fun setBufferMode(ctx: Context) {
        prefs(ctx).edit().putInt("size_index", BUFFER_INDEX).apply()
    }

    // ---------- плотность 1..5 ----------

    fun density(ctx: Context): Int =
        prefs(ctx).getInt("density", 3).coerceIn(1, 5)

    fun setDensity(ctx: Context, d: Int) {
        prefs(ctx).edit().putInt("density", d.coerceIn(1, 5)).apply()
    }

    // ---------- состав наклейки: 4 строки ----------

    fun parts(ctx: Context): List<LabelPart?> {
    val raw = prefs(ctx).getString("parts", "SLOT,TYPE,GROUP,") ?: "SLOT,TYPE,GROUP,"
    val out = mutableListOf<LabelPart?>()
    raw.split(",").take(4).forEach { token ->
        if (token.isBlank()) {
            out.add(null)
        } else {
            // Используем fromTitle для поиска по title — поддерживает новые SECTION/FLOOR
            val part = LabelPart.fromTitle(token.trim())
            out.add(part)
        }
    }
    // Дополнение до 4 элементов, если нужно
    while (out.size < 4) out.add(null)
    return out
}

    fun setParts(ctx: Context, parts: List<LabelPart?>) {
    // Берём первые 4 элемента, заменяем null на пустую строку
    val s = parts.take(4).joinToString(",") { part ->
        part?.title ?: ""  // сохраняем title, например «Секция», «Этаж»
    }
    prefs(ctx).edit().putString("parts", s).apply()
}

    // ---------- авто-печать после скана: always / ask / never ----------

    fun autoMode(ctx: Context): String =
        prefs(ctx).getString("auto_mode", "ask") ?: "ask"

    fun setAutoMode(ctx: Context, mode: String) {
        prefs(ctx).edit().putString("auto_mode", mode).apply()
    }

    // ---------- разделитель между частями наклейки ----------

    fun separator(ctx: Context): String =
        prefs(ctx).getString("separator", " ") ?: " "

    fun setSeparator(ctx: Context, sep: String) {
        prefs(ctx).edit().putString("separator", sep.ifBlank { " " }).apply()
    }
}
