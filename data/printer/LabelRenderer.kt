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

    fun render(size: LabelSize, textLines: List<String>, qrText: String?): Bitmap {
        val w = size.widthPx
        val h = size.heightPx
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        val textSize = when {
            w >= 240 -> 14f
            w >= 200 -> 12f
            else -> 10f
        }
        val paint = Paint().apply {
            color = Color.BLACK
            this.textSize = textSize
            isAntiAlias = false // монохром: сглаживание даёт серые пиксели
        }

        val qrSide = if (qrText != null && qrText.isNotBlank())
            (minOf(w, h) * 0.55f).toInt().coerceAtLeast(56) else 0
        val textW = if (qrSide > 0) w - qrSide - 6 else w - 4

        var y = textSize + 2
        for (line in textLines.flatMap { wrap(it, paint, textW) }) {
            if (y > h - 2) break
            canvas.drawText(line, 2f, y, paint)
            y += textSize + 2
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
