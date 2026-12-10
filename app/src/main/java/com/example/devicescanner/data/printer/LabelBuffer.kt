package com.example.devicescanner.data.printer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color

// Буфер мини-этикеток 20×14: копим 10 фрагментов и печатаем одним листом.
//
// ОРИЕНТАЦИЯ ЛИСТА: у головки Niimbot ширина 384 px (≈48 мм), контроль
// идёт по ШИРИНЕ bitmap. Лента 40 мм = 320 px поперёк головки — влезает.
// Вдоль подачи бумаги идёт ВЫСОТА bitmap: 70 мм = 560 px.
// Итог: bitmap 320×560, на листе 5 рядов (вдоль подачи) × 2 наклейки
// (поперёк). Наклейка №1 выходит из принтера первой
object LabelBuffer {

    const val CAPACITY = 10

    private const val CELL_ACROSS = 160 // поперёк головки: 20 мм
    private const val CELL_ALONG  = 112 // вдоль подачи: 14 мм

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

    // Лист 320×560 px: 5 рядов вдоль подачи × 2 наклейки поперёк.
    // Пустые ячейки остаются белыми. Поворот текста на 90° уже сделан
    // в renderFragment20x14
    private fun composeSheet(frags: List<Fragment>, render: (Fragment) -> Bitmap): Bitmap {
        val sheet = Bitmap.createBitmap(
    CELL_ACROSS * 2, CELL_ALONG * 5, Bitmap.Config.ARGB_8888
) // ширина 320, высота 560
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.WHITE)
        frags.forEachIndexed { i, f ->
            val col = i % 2 // поперёк: левая / правая в ряду
            val row = i / 2 // вдоль подачи: ряды 1..5
            canvas.drawBitmap(
                render(f),
                (col * CELL_ACROSS).toFloat(),
                (row * CELL_ALONG).toFloat(),
                null
            )
        }
        return sheet
    }
}
