package com.example.yourapp.ui.generator

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// Визуальный пикер слотов 1..250: сетка 10 колонок.
// Цвета: зелёный — выбран для текущей группы,
// тёмно-серый — занят другой группой (некликабелен),
// светло-серый — свободен, жёлтый — нажатие (аналог наведения).
object SlotPicker {

    private const val COLOR_SELECTED = 0xFF00FF00.toInt()
    private const val COLOR_TAKEN = 0xFF808080.toInt()
    private const val COLOR_FREE = 0xFFD3D3D3.toInt()
    private const val COLOR_HOVER = 0xFFFFFF00.toInt()

    // Возвращает готовый вид (сетка в прокрутке + счётчик).
    // selected мутируется при нажатии — снаружи его же читаем на «Сохранить»
    fun build(context: Context, occupied: Set<Int>, selected: MutableSet<Int>): View {
        fun px(dp: Int) = (dp * context.resources.displayMetrics.density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(4), px(12), px(4))
        }

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, px(340)
            )
        }
        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val counter = TextView(context).apply {
            textSize = 15f
            setPadding(0, px(8), 0, px(8))
            text = "Выбрано слотов: ${selected.size}"
        }

        var slot = 1
        while (slot <= 250) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            repeat(10) {
                val s = slot
                val cell = TextView(context).apply {
                    text = s.toString()
                    textSize = 10f
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        0, px(38), 1f
                    ).apply { setMargins(px(1), px(1), px(1), px(1)) }

                    if (s in occupied) {
                        // Занят другой группой — показываем, но не даём нажать
                        setBackgroundColor(COLOR_TAKEN)
                        setTextColor(0xFF404040.toInt())
                        isEnabled = false
                    } else {
                        applyState(this, s in selected)
                        setOnClickListener {
                            if (s in selected) {
                                selected.remove(s)
                            } else {
                                selected.add(s)
                            }
                            applyState(this, s in selected)
                            counter.text = "Выбрано слотов: ${selected.size}"
                        }
                        // Подсветка касания — аналог наведения курсора
                        setOnTouchListener { v, ev ->
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN ->
                                    if (s !in selected) v.setBackgroundColor(COLOR_HOVER)
                                MotionEvent.ACTION_UP,
                                MotionEvent.ACTION_CANCEL ->
                                    applyState(v as TextView, s in selected)
                            }
                            false // не съедаем клик
                        }
                    }
                }
                row.addView(cell)
                slot++
            }
            grid.addView(row)
        }

        scroll.addView(grid)
        root.addView(scroll)
        root.addView(counter)
        return root
    }

    private fun applyState(cell: TextView, isSelected: Boolean) {
        if (isSelected) {
            cell.setBackgroundColor(COLOR_SELECTED)
            cell.setTextColor(Color.BLACK)
        } else {
            cell.setBackgroundColor(COLOR_FREE)
            cell.setTextColor(Color.BLACK)
        }
    }
}
