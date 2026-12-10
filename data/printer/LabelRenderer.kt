package com.example.devicescanner.data.printer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

// Рендер этикетки: текстовые строки + опциональный QR.
object LabelRenderer {

    private const val DPM = 8f // 203 dpi ≈ 8 точек на мм

    // Единый размер шрифта фрагментов буфера — у наклеек на листе
    // больше не будет разной высоты цифр
    private const val FRAGMENT_FONT_MM = 4f
    private const val FRAGMENT_MIN_FONT_MM = 2f

    // Разделитель между частями состава: «слот · тип · hex»
    const val FRAGMENT_SEPARATOR = " · "

    // Обычная этикетка: видимая высота цифр ~6 мм, без поворота
    fun render(size: LabelSize, textLines: List<String>, qrText: String?): Bitmap =
        renderUpright(size.widthPx, size.heightPx, textLines, qrText)

    // Мини-фрагмент 20×14 для буфера: строки склеены разделителем,
    // текст повёрнут на 90°. Содержимое рендерится в читаемой
    // ориентации (14×20 мм), затем поворачивается в ячейку 20×14.
    // Если текст на листе читается «не в ту сторону» — поменяй 90f на -90f
    fun renderFragment20x14(textLines: List<String>, qrText: String?): Bitmap {
        val text = textLines.filter { it.isNotBlank() }.joinToString(FRAGMENT_SEPARATOR)
        val raw = renderFragmentContent(112, 160, text, qrText) // 14×20 мм
        return Bitmap.createBitmap(
            raw, 0, 0, raw.width, raw.height,
            Matrix().apply { postRotate(90f) }, true
        ) // после поворота — 160×112 (20×14 мм)
    }

    // Обычная этикетка: строки рисуются построчно, шрифт поджимается
    private fun renderUpright(
        w: Int, h: Int, textLines: List<String>, qrText: String?
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        val qrSide = if (!qrText.isNullOrBlank())
            (h * 0.55f).toInt().coerceAtLeast(40) else 0
        val textW = if (qrSide > 0) w - qrSide - 6 else w - 8

        val paint = Paint().apply {
            color = Color.BLACK
            textAlign = Paint.Align.CENTER
            isAntiAlias = false
            textSize = 6f * DPM / 0.7f
        }

        val lines = textLines.filter { it.isNotBlank() }
        if (lines.isNotEmpty()) {
            while (paint.textSize > 4f && lines.any { paint.measureText(it) > textW }) {
                paint.textSize *= 0.92f
            }
            val fm = paint.fontMetrics
            val lineH = fm.descent - fm.ascent
            var y = (h - lineH * lines.size) / 2f - fm.ascent
            for (l in lines) {
                canvas.drawText(l, w / 2f, y, paint)
                y += lineH
            }
        }

        if (qrSide > 0) {
            val qr = qrBitmap(qrText!!, qrSide)
            canvas.drawBitmap(qr, (w - qr.width).toFloat(), (h - qr.height) / 2f, null)
        }
        return bmp
    }

    // Содержимое фрагмента в читаемой ориентации: QR сверху по центру,
    // текст под ним. Строка сначала поджимается шрифтом, если не влезает
    // в ширину; ниже минимума — переносится на несколько строк
    private fun renderFragmentContent(
        w: Int, h: Int, text: String, qrText: String?
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        var textTop = 6f
        if (!qrText.isNullOrBlank()) {
            val qrSide = 80 // 10 мм
            canvas.drawBitmap(qrBitmap(qrText, qrSide), (w - qrSide) / 2f, 4f, null)
            textTop = 4f + qrSide + 4f
        }
        val textH = h - 4f - textTop

        if (text.isNotBlank()) {
            val paint = Paint().apply {
                color = Color.BLACK
                textAlign = Paint.Align.CENTER
                isAntiAlias = false
            }
            val maxW = w - 8f
            var ts = FRAGMENT_FONT_MM * DPM / 0.7f
            val minTs = FRAGMENT_MIN_FONT_MM * DPM / 0.7f
            while (ts > minTs && paint.measureText(text) > maxW) ts *= 0.92f
            paint.textSize = ts

            var lines = if (paint.measureText(text) <= maxW) listOf(text)
            else wrap(text, paint, maxW.toInt())

            // Если и в переносе не влезает по высоте — поджимаем дальше
            var lineH = paint.fontMetrics.descent - paint.fontMetrics.ascent
            var tries = 0
            while (lineH * lines.size > textH && tries < 8) {
                ts *= 0.9f
                paint.textSize = ts
                lineH = paint.fontMetrics.descent - paint.fontMetrics.ascent
                lines = wrap(text, paint, maxW.toInt())
                tries++
            }

            var y = textTop + (textH - lineH * lines.size) / 2f - paint.fontMetrics.ascent
            for (l in lines) {
                canvas.drawText(l, w / 2f, y, paint)
                y += lineH
            }
        }
        return bmp
    }

    private fun wrap(text: String, paint: Paint, maxW: Int): List<String> {
        if (paint.measureText(text) <= maxW) return listOf(text)
        val out = mutableListOf<String>()
        var cur = ""
        for (ch in text) {
            if (paint.measureText(cur + ch) > maxW) {
                out.add(cur)
                cur = ch.toString()
            } else {
                cur += ch
            }
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    fun qrBitmap(text: String, sidePx: Int): Bitmap {
        val matrix = QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, sidePx, sidePx,
            mapOf(EncodeHintType.MARGIN to 0)
        )
        val bmp = Bitmap.createBitmap(sidePx, sidePx, Bitmap.Config.ARGB_8888)
        for (yy in 0 until sidePx) for (xx in 0 until sidePx)
            bmp.setPixel(xx, yy, if (matrix[xx, yy]) Color.BLACK else Color.WHITE)
        return bmp
    }

    // Преобразование в монохром: чёрный пиксель = true
    fun toMonochrome(src: Bitmap): BooleanArray {
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val out = BooleanArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            val lum = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            out[i] = lum < 128
        }
        return out
    }
}
