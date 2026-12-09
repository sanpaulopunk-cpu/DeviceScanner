package com.example.devicescanner.data.printer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

// Рендер этикетки: текстовые строки + опциональный QR.
// Текст центрирован по обеим осям, размер задан видимой высотой цифр в мм
object LabelRenderer {

    private const val DPM = 8f // 203 dpi ≈ 8 точек на мм

    // Обычная этикетка: видимая высота цифр ~6 мм
    fun render(size: LabelSize, textLines: List<String>, qrText: String?): Bitmap =
        renderSized(size.widthPx, size.heightPx, textLines, qrText, 6f)

    // Мини-этикетка 20x14 для буфера: цифры ~5 мм, QR — половина высоты
    fun renderFragment20x14(textLines: List<String>, qrText: String?): Bitmap =
        renderSized(160, 112, textLines, qrText, 5f)

    private fun renderSized(
        w: Int, h: Int, textLines: List<String>, qrText: String?, visibleMm: Float
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        val qrSide = if (!qrText.isNullOrBlank()) (h * 0.55f).toInt().coerceAtLeast(24) else 0
        val textW = if (qrSide > 0) w - qrSide - 4 else w - 4

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textAlign = Paint.Align.CENTER // центрирование по горизонтали
            textSize = visibleMm * DPM / 0.7f // запас на зону выносных элементов
        }

        var lines = textLines.flatMap { wrap(it, paint, textW) }
        if (lines.isEmpty()) lines = listOf("")

        // Автоподбор: пока блок строк не влезает по высоте — плавно уменьшаем
        while (true) {
            val fm = paint.fontMetrics
            val lineH = fm.descent - fm.ascent
            if (lineH * lines.size <= h * 0.92f || paint.textSize <= 8f) break
            paint.textSize *= 0.9f
            lines = textLines.flatMap { wrap(it, paint, textW) }
            if (lines.isEmpty()) lines = listOf("")
        }

        val fm = paint.fontMetrics
        val lh = fm.descent - fm.ascent
        var y = (h - lh * lines.size) / 2f - fm.ascent // центрирование по вертикали
        for (line in lines) {
            canvas.drawText(line, w / 2f, y, paint)
            y += lh
        }

        if (qrSide > 0) {
            val qr = qrBitmap(qrText!!, qrSide)
            canvas.drawBitmap(qr, (w - qr.width).toFloat(), (h - qr.height) / 2f, null)
        }
        return bmp
    }

    private fun wrap(text: String, paint: Paint, maxW: Int): List<String> {
        if (paint.measureText(text) <= maxW) return listOf(text)
        val out = mutableListOf<String>()
        var cur = ""
        for (ch in text) {
            if (paint.measureText(cur + ch) > maxW) { out.add(cur); cur = ch.toString() }
            else cur += ch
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
