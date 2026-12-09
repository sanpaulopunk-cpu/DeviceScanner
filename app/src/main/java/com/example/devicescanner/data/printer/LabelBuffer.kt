package com.example.devicescanner.data.printer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix

// Буфер фрагментов: 10 этикеток 20x14 собираются в один холст 40x70,
// который печатается одним куском. Потом режется на 10 частей.
object LabelBuffer {

    const val COLS = 2   // 2 колонки по 20 мм = 40 мм ширина
    const val ROWS = 5   // 5 рядов по 14 мм = 70 мм высота
    const val CAPACITY = COLS * ROWS // 10 фрагментов на лист

    private const val DPM = 8        // 203 dpi = 8 точек на мм
    private const val FRAG_W = 20 * DPM // 160 точек
    private const val FRAG_H = 14 * DPM // 112 точек

    // Один фрагмент. qr — ТЕКСТ для QR-кода (String, а не готовый Bitmap):
    // отрисовкой QR занимается LabelRenderer.renderFragment20x14
    data class Fragment(val texts: List<String>, val qr: String?)

    private val queue = mutableListOf<Fragment>()

    // Сколько фрагментов сейчас в буфере
    val size: Int get() = synchronized(queue) { queue.size }

    fun clear() = synchronized(queue) { queue.clear() }

    /**
     * Добавить фрагмент в буфер.
     * renderOne — функция, которая рисует ОДНУ мини-этикетку 20x14.
     * Если буфер набрался (10 штук) — вернёт готовый лист 40x70, иначе null.
     */
    fun add(frag: Fragment, renderOne: (Fragment) -> Bitmap): Bitmap? =
        synchronized(queue) {
            queue.add(frag)
            if (queue.size >= CAPACITY) buildLocked(renderOne) else null
        }

    /**
     * Выпустить буфер принудительно — можно даже из 1 фрагмента.
     */
    fun flush(renderOne: (Fragment) -> Bitmap): Bitmap? =
        synchronized(queue) {
            if (queue.isEmpty()) null
            else {
                val sheet = buildLocked(renderOne)
                queue.clear()
                sheet
            }
        }

    // Печатаем лист повёрнутым на 90°: головка принтера не охватывает
    // 560 пикселей (70 мм) по высоте, зато 320 (40 мм) — влезает.
    // При печати разворачивается обратно, на бумаге фрагменты стоят вертикально.
    private const val ROTATE_SHEET = true

    private fun rotate90(src: Bitmap): Bitmap {
        val m = Matrix()
        m.postRotate(90f) // если на оттиске всё вверх ногами — смени на -90f
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    // Собирает лист: фрагменты ложатся по строкам слева направо,
    // порядок на листе = порядок сканирования
    private fun buildLocked(renderOne: (Fragment) -> Bitmap): Bitmap {
        val sheet = Bitmap.createBitmap(COLS * FRAG_W, ROWS * FRAG_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.WHITE)
        for ((i, frag) in queue.withIndex()) {
            val col = i % COLS
            val row = i / COLS
            canvas.drawBitmap(renderOne(frag), (col * FRAG_W).toFloat(), (row * FRAG_H).toFloat(), null)
        }
        return if (ROTATE_SHEET) rotate90(sheet) else sheet
    }
}
