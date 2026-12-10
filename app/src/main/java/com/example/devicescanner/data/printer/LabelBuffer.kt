package com.example.devicescanner.data.printer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color

// Буфер мини-этикеток 20×14: копим 10 фрагментов и печатаем одним листом.
// ОРИЕНТАЦИЯ ЛИСТА: bitmap 560×320 — ШИРИНА 560 px (70 мм) идёт ВДОЛЬ
// подачи бумаги ( Printhead Niimbot печатает колонками поперёк ленты ),
// ВЫСОТА 320 px (40 мм) — поперёк, по ширине головки. На выходе этикетка
// выходит стороной 40 мм вперёд, раскладка на листе — 5 рядов × 2 наклейки
object LabelBuffer {

    const val CAPACITY = 10

    // Ячейка наклейки: 160 px (20 мм) вдоль подачи × 112 px (14 мм) поперёк
    private const val CELL_ALONG = 160 // вдоль подачи ленты
    private const val CELL_ACROSS = 112 // поперёк, по ширине головки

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

    // Лист в печатной ориентации: 560×320 px.
    // 5 колонок по 160 px вдоль подачи, 2 ряда по 112 px поперёк.
    // Наклейка №1 выходит из принтера первой — она в самом начале ленты
    private fun composeSheet(frags: List<Fragment>, render: (Fragment) -> Bitmap): Bitmap {
        val sheet = Bitmap.createBitmap(
            CELL_ALONG * 5, CELL_ACROSS * 2, Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.WHITE)
        frags.forEachIndexed { i, f ->
            val col = i % 5   // вдоль подачи
            val row = i / 5   // поперёк
            canvas.drawBitmap(
                render(f),
                (col * CELL_ALONG).toFloat(),
                (row * CELL_ACROSS).toFloat(),
                null
            )
        }
        return sheet
    }
}
