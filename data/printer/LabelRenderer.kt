package com.example.devicescanner.data.printer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

object LabelRenderer {
    private const val DPM = 8f // 203 dpi = 8 точек на мм


    fun render(
        size: LabelSize,
        textLines: List<String>,
        qrText: String?,
        separator: String = " "
    ): Bitmap =
        renderPx(size.widthPx, size.heightPx, textLines, qrText, 6f, 0.55f, separator)

    fun renderFragment20x14(
        textLines: List<String>,
        qrText: String?,
        separator: String = " "
    ): Bitmap =
        renderPx(160, 112, textLines, qrText, 5f, 0.5f, separator)

    // НОВЫЙ МЕТОД: 70x40 мм = 560x320 px
    fun render70x40(
        textLines: List<String>,
        qrText: String?,
        separator: String = " | "
    ): Bitmap =
        renderPx(560, 320, textLines, qrText, 8f, 0.7f, separator)

    fun renderPx(
        w: Int,
        h: Int,
        textLines: List<String>,
        qrText: String?,
        visibleMm: Float,
        qrFraction: Float,
        separator: String
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        val qrSide = if (qrText != null && qrText.isNotBlank())
            (h * qrFraction).toInt().coerceAtLeast(40)
        else 0
        val textW = if (qrSide > 0) w - qrSide - 8 else w - 8

        val paint = Paint().apply {
            color = Color.BLACK
            isAntiAlias = false
            textAlign = Paint.Align.CENTER
        }

        // Объединение строк с разделителем перед разбиением
        val combinedText = textLines.joinToString(separator)
        val wrapped = wrap(combinedText, paint, textW)

        val maxTotal = h * 0.92f
        var ts = visibleMm * DPM / 0.7f
        var tries = 0

        while (true) {
            paint.textSize = ts
            val fm = paint.fontMetrics
            val lineH = fm.descent - fm.ascent
            val need = lineH * wrapped.size
            if (need <= maxTotal || tries >= 8) break
            ts *= (maxTotal / need) * 0.98f
            tries++
        }

        val fm = paint.fontMetrics
        val lineH = fm.descent - fm.ascent
        var y = (h - lineH * wrapped.size) / 2f - fm.ascent
        val cx = textW / 2f

        for (line in wrapped) {
            canvas.drawText(line, cx, y, paint)
            y += lineH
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
