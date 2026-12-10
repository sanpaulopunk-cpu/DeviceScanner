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
        color = 0xAA000000.toInt() // тот же полупрозрачный чёрный, что был
        style = Paint.Style.FILL
    }

    // Прямоугольник «дырки» в координатах этого View
    private var hole: RectF? = null

    fun setHole(left: Float, top: Float, right: Float, bottom: Float) {
        hole = RectF(left, top, right, bottom)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = hole
        if (h == null) {
            canvas.drawColor(0xAA000000.toInt())
            return
        }
        // четыре полосы вокруг окна: сверху, снизу, слева, справа
        canvas.drawRect(0f, 0f, width.toFloat(), h.top, paint)
        canvas.drawRect(0f, h.bottom, width.toFloat(), height.toFloat(), paint)
        canvas.drawRect(0f, h.top, h.left, h.bottom, paint)
        canvas.drawRect(h.right, h.top, width.toFloat(), h.bottom, paint)

        // лёгкая вуаль внутри окна: приглушает блики, не затемняя всерьёз
        val veil = Paint().apply {
            color = 0x33000000 // ~20% затемнения внутри квадрата
            style = Paint.Style.FILL
        }
        canvas.drawRect(h, veil)
    }
}

