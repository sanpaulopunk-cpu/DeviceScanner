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

    // Один фрагмент. qr — ТЕКСТ для QR-кода (String, а не готовый Bitmap)
    data class Fragment(val texts: List<String>, val qr: String?)

    private val queue = mutableListOf<Fragment>()

    val size: Int get() = synchronized(queue) { queue.size }

    fun clear() = synchronized(queue) { queue.clear() }

    /**
     * Добавить фрагмент в буфер.
     * Если буфер набрался (10 штук) — вернёт готовый лист 40x70
     * и очистит очередь. Иначе вернёт null.
     */
    fun add(frag: Fragment, renderOne: (Fragment) -> Bitmap): Bitmap? =
        synchronized(queue) {
            queue.add(frag)
            if (queue.size >= CAPACITY) {
                val sheet = buildLocked(renderOne, padEmpty = false)
                queue.clear() // важно: без этого лист бы печатался повторно
                sheet
            } else null
        }

    /**
     * Выпустить буфер принудительно — можно даже из 1 фрагмента.
     * padEmpty = true — недостающие ячейки заполняются пустыми,
     * чтобы лист был полным и резался штатно (пустышки — в мусор).
     */
    fun flush(padEmpty: Boolean, renderOne: (Fragment) -> Bitmap): Bitmap? =
        synchronized(queue) {
            if (queue.isEmpty()) null
            else {
                val sheet = buildLocked(renderOne, padEmpty)
                queue.clear()
                sheet
            }
        }

    // Поворот выключен: 40 мм (320 точек) проходят по головке,
    // а 70 мм (560 точек) — нет, отсюда ошибка «выходит за рамки головки»
    private const val ROTATE_SHEET = false

    private fun rotate90(src: Bitmap): Bitmap {
        val m = Matrix()
        m.postRotate(90f)
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    // Фрагменты ложатся по строкам слева направо, порядок = порядок подачи
    private fun buildLocked(renderOne: (Fragment) -> Bitmap, padEmpty: Boolean): Bitmap {
        val sheet = Bitmap.createBitmap(COLS * FRAG_W, ROWS * FRAG_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.WHITE)
        val n = if (padEmpty) CAPACITY else queue.size
        for (i in 0 until n) {
            val frag = queue.getOrNull(i) ?: Fragment(emptyList(), null)
            val col = i % COLS
            val row = i / COLS
            canvas.drawBitmap(renderOne(frag), (col * FRAG_W).toFloat(), (row * FRAG_H).toFloat(), null)
        }
        return if (ROTATE_SHEET) rotate90(sheet) else sheet
    }
}
