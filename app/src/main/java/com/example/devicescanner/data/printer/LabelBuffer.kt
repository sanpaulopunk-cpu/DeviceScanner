package com.example.devicescanner.data.printer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color

// Буфер мини-этикеток 20×14: копим 10 фрагментов и печатаем
// одним листом 40×70. Раскладка листа — 5 РЯДОВ × 2 наклейки в ряду.
object LabelBuffer {

    const val CAPACITY = 10

    // Размер ячейки листа в пикселях (203 dpi)
    private const val CELL_W = 160 // 20 мм
    private const val CELL_H = 112 // 14 мм

    class Fragment(val texts: List<String>, val qr: String?)

    private val queue = ArrayDeque<Fragment>()

    val size: Int get() = queue.size

    fun clear() { queue.clear() }

    // Добавить фрагмент. Когда наберётся CAPACITY — вернёт готовый
    // лист, иначе null
    fun add(f: Fragment, render: (Fragment) -> Bitmap): Bitmap? {
        queue.addLast(f)
        return if (queue.size >= CAPACITY) flush(false, render) else null
    }

    // Выпустить буфер. pad=true — печатать последний неполный лист
    // с добивкой пустыми ячейками; false — только полный
    fun flush(pad: Boolean, render: (Fragment) -> Bitmap): Bitmap? {
        val snapshot = queue.toList()
        if (snapshot.isEmpty()) return null
        if (snapshot.size < CAPACITY && !pad) return null
        queue.clear()
        return composeSheet(snapshot, render)
    }

    // Лист 40×70 мм: 5 рядов по 2 наклейки. Пустые ячейки остаются
    // белыми — отдельная отрисовка не нужна. Поворот текста внутри
    // каждой ячейки уже сделан в renderFragment20x14
    private fun composeSheet(frags: List<Fragment>, render: (Fragment) -> Bitmap): Bitmap {
        val sheet = Bitmap.createBitmap(CELL_W * 2, CELL_H * 5, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.WHITE)
        frags.forEachIndexed { i, f ->
            val col = i % 2
            val row = i / 2
            canvas.drawBitmap(render(f), (col * CELL_W).toFloat(), (row * CELL_H).toFloat(), null)
        }
        return sheet
    }
}
