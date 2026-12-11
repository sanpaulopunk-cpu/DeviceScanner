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

    // Единый стартовый кегль фрагментов буфера — все наклейки на листе
    // с одинаковыми цифрами
    private const val FRAGMENT_FONT_MM = 4f

    // Разделитель между частями состава: «1.1.7» = служебный номер,
    // точка, слот. Точка вшивается в строку и печатается всегда
    const val FRAGMENT_SEPARATOR = "."

    // Обычная этикетка: видимая высота цифр ~6 мм, без поворота
    fun render(size: LabelSize, textLines: List<String>, qrText: String?): Bitmap =
        renderUpright(size.widthPx, size.heightPx, textLines, qrText)

    // Мини-фрагмент 20×14 для буфера: все части склеены в ОДНУ строку,
    // текст повёрнут на 90°. Содержимое рисуется в читаемой ориентации
    // (14×20 мм), затем поворачивается в ячейку 20×14.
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
            // Финальный дожим: одиночная строка гарантированно влезает
            if (lines.size == 1) {
                val measured = paint.measureText(lines[0])
                if (measured > textW) paint.textSize = paint.textSize * textW / measured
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
    // текст под ним. ПЕРЕНОСА НЕТ: шрифт поджимается до тех пор, пока
    // строка не влезет в ширину целиком, и рисуется одной строкой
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

            // Обычный шаг поджатия
            while (ts > 4f && paint.measureText(text) > maxW) ts *= 0.92f

            // Последний пропорциональный дожим: строка гарантированно
            // влезает целиком, каким бы длинной она ни была
            paint.textSize = ts
            val measured = paint.measureText(text)
            if (measured > maxW) ts = ts * maxW / measured

            paint.textSize = ts
            val fm = paint.fontMetrics
            val lineH = fm.descent - fm.ascent
            val y = textTop + (textH - lineH) / 2f - fm.ascent
            canvas.drawText(text, w / 2f, y, paint)
        }
        return bmp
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
