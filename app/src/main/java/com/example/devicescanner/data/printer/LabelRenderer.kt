package com.example.devicescanner.data.printer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

// Рендер этикетки: текстовые строки + опциональный QR.
// Белое поле, чёрный текст; QR — из zxing
object LabelRenderer {

    private const val DPM = 8f // 203 dpi ≈ 8 точек на мм

    // Обычная этикетка: видимая высота цифр ~6 мм
    fun render(size: LabelSize, textLines: List<String>, qrText: String?): Bitmap =
        renderCanvas(size.widthPx, size.heightPx, textLines, qrText, 6f)

    // Мини-фрагмент 20x14 для буфера: шрифт мельче, ~5 мм
    fun renderFragment20x14(textLines: List<String>, qrText: String?): Bitmap =
        renderCanvas(160, 112, textLines, qrText, 5f)

    private fun renderCanvas(
        w: Int, h: Int, textLines: List<String>, qrText: String?, visibleMm: Float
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
            isAntiAlias = false // монохром: сглаживание даёт серые пиксели
            textSize = visibleMm * DPM / 0.7f // Paint.textSize больше видимой высоты
        }

        // Строки НЕ переносятся: если не влезает в ширину — шрифт плавно поджимается
        val lines = textLines.filter { it.isNotBlank() }
        if (lines.isNotEmpty()) {
            while (paint.textSize > 4f && lines.any { paint.measureText(it) > textW }) {
                paint.textSize *= 0.92f
            }
            val fm = paint.fontMetrics
            val lineH = fm.descent - fm.ascent
            // Блок строк по центру вертикали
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
