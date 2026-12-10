package com.example.devicescanner.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

// Затемнение по краям с прозрачным «окном» под прицел.
// Если окно не задано — закрашивает весь экран (старое поведение).
class ScanOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint().apply {
        color = 0xAA000000.toInt()
        style = Paint.Style.FILL
    }

    private var hole: RectF? = null
    private var showVeil = true // опция для отключения вуали

    fun setHole(left: Float, top: Float, right: Float, bottom: Float) {
        hole = RectF(left, top, right, bottom)
        invalidate()
    }

    fun setVeilVisible(visible: Boolean) {
        showVeil = visible
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = hole
        if (h == null) {
            canvas.drawColor(0xAA000000.toInt())
            return
        }
        // полосы вокруг окна
        canvas.drawRect(0f, 0f, width.toFloat(), h.top, paint)
        canvas.drawRect(0f, h.bottom, width.toFloat(), height.toFloat(), paint)
        canvas.drawRect(0f, h.top, h.left, h.bottom, paint)
        canvas.drawRect(h.right, h.top, width.toFloat(), h.bottom, paint)

        // вуаль внутри окна (опционально)
        if (showVeil) {
            val veil = Paint().apply {
                color = 0x33000000
                style = Paint.Style.FILL
            }
            canvas.drawRect(h, veil)
        }
    }
}

