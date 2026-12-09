package com.example.devicescanner.data.printer

import android.content.Context

// Части наклейки в автоматизированном режиме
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
    private const val K_AUTO = "auto_print"    // always / ask / never
    private const val K_PARTS = "auto_parts"   // порядок частей через запятую
    private const val K_DENSITY = "density"

    // Имя буферного режима в настройках. Отдельно от LabelSize,
    // чтобы не менять enum — диалог просто пишет это значение в K_SIZE
    const val BUFFER_SIZE_NAME = "40x70_buffer"

    fun size(ctx: Context): LabelSize {
        val raw = ctx.getSharedPreferences(PREFS, 0).getString(K_SIZE, null)
        // Буферный режим — не обычный размер: принтер печатает лист 40x70,
        // а фрагменты 20x14 рендерятся отдельно. Возвращаем безопасный
        // обычный размер, чтобы чужие вызовы size() не падали
        if (raw == BUFFER_SIZE_NAME) return LabelSize.S25x15
        return raw?.let { LabelSize.byName(it) } ?: LabelSize.S25x15
    }

    fun setSize(ctx: Context, s: LabelSize) =
        ctx.getSharedPreferences(PREFS, 0).edit().putString(K_SIZE, s.shortName).apply()

    // Выбор «40x70 буфер» из диалога настроек
    fun setBufferMode(ctx: Context) =
        ctx.getSharedPreferences(PREFS, 0).edit().putString(K_SIZE, BUFFER_SIZE_NAME).apply()

    // true, если выбран буферный режим: копим 10 фрагментов 20x14
    // и печатаем одним листом 40x70
    fun isBufferMode(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, 0).getString(K_SIZE, null) == BUFFER_SIZE_NAME

    fun autoMode(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, 0).getString(K_AUTO, "ask") ?: "ask"

    fun setAutoMode(ctx: Context, m: String) =
        ctx.getSharedPreferences(PREFS, 0).edit().putString(K_AUTO, m).apply()

    // Ровно 4 строки состава; null — строка пустая
    fun parts(ctx: Context): List<LabelPart?> {
        val raw = ctx.getSharedPreferences(PREFS, 0).getString(K_PARTS, null)
            ?: return listOf(LabelPart.SLOT, LabelPart.TYPE, LabelPart.SERIAL, null)
        return raw.split(",").take(4).map {
            if (it.isBlank()) null
            else try { LabelPart.valueOf(it) } catch (e: Exception) { null }
        } + List(maxOf(0, 4 - raw.split(",").size)) { null }
    }

    fun setParts(ctx: Context, ps: List<LabelPart?>) =
        ctx.getSharedPreferences(PREFS, 0).edit()
            .putString(K_PARTS, ps.joinToString(",") { it?.name ?: "" }).apply()

    // Плотность печати 1..5. Дефолт 4: тёмный чёткий оттиск без
    // повышенного износа головки. Внимание: если в настройках уже
    // сохранена старая цифра (3), дефолт не сработает — выставь 4 в диалоге
    fun density(ctx: Context): Int =
        ctx.getSharedPreferences(PREFS, 0).getInt(K_DENSITY, 4)

    fun setDensity(ctx: Context, d: Int) =
        ctx.getSharedPreferences(PREFS, 0).edit().putInt(K_DENSITY, d).apply()
}
