package com.example.devicescanner.data.printer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix

// Буфер мини-этикеток 20×14: копим 10 фрагментов и печатаем одним листом.
//
// ГЕОМЕТРИЯ (проверена на печати): лента 70 мм идёт ПОПЕРЁК головки,
// подача — вдоль длинной стороны. 8 точек/мм: 70 мм = 560 px поперёк,
// 40 мм = 320 px вдоль подачи. Раскладка: 5 наклеек поперёк
// (5 × 14 мм = 70 мм) × 2 группы вдоль подачи (2 × 20 мм = 40 мм).
// Текст повёрнут на 90° — строки идут вдоль подачи бумаги
object LabelBuffer {

    const val CAPACITY = 10

    private const val CELL_ACROSS = 112 // 14 мм поперёк ленты
    private const val CELL_ALONG  = 160 // 20 мм вдоль подачи
    private const val COLS = 5          // наклеек поперёк ленты
    private const val ROWS = 2          // групп вдоль подачи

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

    // Лист 560×320: 5 наклеек поперёк × 2 группы вдоль подачи.
    // Поворот текста выполняется ЗДЕСЬ, единственным местом
    private fun composeSheet(frags: List<Fragment>, render: (Fragment) -> Bitmap): Bitmap {
        val sheet = Bitmap.createBitmap(
            CELL_ACROSS * COLS, CELL_ALONG * ROWS, Bitmap.Config.ARGB_8888
        ) // 560 × 320
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.WHITE)
        frags.forEachIndexed { i, f ->
            val col = i % COLS  // поперёк: 1..5
            val row = i / COLS  // первая пятёрка, затем вторая
            canvas.drawBitmap(
                normalize(render(f)),
                (col * CELL_ACROSS).toFloat(),
                (row * CELL_ALONG).toFloat(),
                null
            )
        }
        return sheet
    }

    // Приводим фрагмент к ячейке 112×160 (поперёк × вдоль подачи):
    // если рендер отдал 160×112 (текст вдоль длинной стороны) —
    // поворачиваем на 90°; если уже 112×160 — кладём как есть.
    // Если на отпечатке текст окажется «вверх ногами» относительно
    // эталона — поменяй 90f на -90f, это единственный переключатель
    private fun normalize(src: Bitmap): Bitmap =
        if (src.width == CELL_ALONG && src.height == CELL_ACROSS) {
            val m = Matrix()
            m.postRotate(90f)
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        } else src
}
