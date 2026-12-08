package com.example.devicescanner.data.printer

import android.content.Context

// Части наклейки в автоматизированном режиме.
// Поле title, НЕ name — name конфликтует со встроенным полем Enum
enum class LabelPart(val title: String) {
    SLOT("Слот"),
    TYPE("Тип УСО"),
    GROUP("Группа УСО"),
    PPK("Служебный номер ППК"),
    QR_SERIAL("QR серийного номера"),
    QR_HEX("QR hex"),
    SERIAL("Серийный номер"),
    CUSTOM("Пользовательская подпись");
}

object LabelSettings {
    private const val PREFS = "printer_settings"
    private const val K_SIZE = "label_size"
    private const val K_AUTO = "auto_print"
    private const val K_PARTS = "auto_parts"
    private const val K_DENSITY = "density"

    fun size(ctx: Context): LabelSize =
        ctx.getSharedPreferences(PREFS, 0).getString(K_SIZE, null)
            ?.let { LabelSize.byName(it) } ?: LabelSize.S25x15

    fun setSize(ctx: Context, s: LabelSize) =
        ctx.getSharedPreferences(PREFS, 0).edit().putString(K_SIZE, s.shortName).apply()

    fun autoMode(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, 0).getString(K_AUTO, "ask") ?: "ask"

    fun setAutoMode(ctx: Context, m: String) =
        ctx.getSharedPreferences(PREFS, 0).edit().putString(K_AUTO, m).apply()

    // Ровно 4 строки состава; null — строка пустая
    fun parts(ctx: Context): List<LabelPart?> {
        val raw = ctx.getSharedPreferences(PREFS, 0).getString(K_PARTS, null)
            ?: return listOf(LabelPart.SLOT, LabelPart.TYPE, LabelPart.SERIAL, null)
        val parsed = raw.split(",").take(4).map {
            if (it.isBlank()) null
            else try { LabelPart.valueOf(it) } catch (e: Exception) { null }
        }
        return parsed + List(4 - parsed.size) { null }
    }

    fun setParts(ctx: Context, ps: List<LabelPart?>) =
        ctx.getSharedPreferences(PREFS, 0).edit()
            .putString(K_PARTS, ps.joinToString(",") { it?.name ?: "" }).apply()

    fun density(ctx: Context): Int =
        ctx.getSharedPreferences(PREFS, 0).getInt(K_DENSITY, 3)

    fun setDensity(ctx: Context, d: Int) =
        ctx.getSharedPreferences(PREFS, 0).edit().putInt(K_DENSITY, d).apply()
}
