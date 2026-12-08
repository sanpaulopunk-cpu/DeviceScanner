package com.example.yourapp.ui.generator

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R
import com.example.yourapp.data.generators.SectionGenerator

// Экран этажей с исключительным количеством квартир.
// Каждая строка: номер этажа + квартир (пусто = 0). Пустой список = все этажи типовые.
class ExceptionFlatsActivity : AppCompatActivity() {

    private class Row(val etFloor: EditText, val etCount: EditText)

    private val rows = mutableListOf<Row>()
    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val params = WizardState.params
        if (params == null) {
            Toast.makeText(this, "Параметры не заданы — начните заново", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(16))
        }
        setContentView(root)

        root.addView(TextView(this).apply {
            text = "Этажи с исключительным количеством квартир"
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, px(8))
        })
        root.addView(TextView(this).apply {
            text = "Оставьте список пустым, если все этажи типовые. Пустое поле «квартир» = 0."
            textSize = 13f
            setTextColor(0xFFAAAAAA.toInt())
            setPadding(0, 0, 0, px(12))
        })

        val scroll = ScrollView(this)
        container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(container)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        // Ранее введённые этажи-исключения возвращаем на экран
        WizardState.exceptionFlats.forEach { (floor, count) -> addRow(floor, count) }

        root.addView(
            Button(this).apply {
                text = "＋ Добавить этаж"
                isAllCaps = false
                setOnClickListener { addRow(null, null) }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, px(12), 0, 0) }
        )

        root.addView(
            Button(this).apply {
                text = "Далее"
                isAllCaps = false
                setOnClickListener { onNext() }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, px(8), 0, 0) }
        )
    }

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    private fun addRow(floor: Int?, count: Int?) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val etFloor = EditText(this).apply {
            hint = "Этаж"
            inputType = InputType.TYPE_CLASS_NUMBER
            floor?.let { setText(it.toString()) }
        }
        val etCount = EditText(this).apply {
            hint = "Квартир (пусто = 0)"
            inputType = InputType.TYPE_CLASS_NUMBER
            count?.let { setText(it.toString()) }
        }
        row.addView(
            etFloor,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(
            etCount,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f)
                .apply { setMargins(px(8), 0, 0, 0) }
        )
        row.addView(Button(this).apply {
            text = "✕"
            isAllCaps = false
            setOnClickListener {
                container.removeView(row)
                rows.removeAll { it.etFloor === etFloor }
            }
        })
        container.addView(row)
        rows.add(Row(etFloor, etCount))
    }

    private fun onNext() {
        val params = WizardState.params ?: return
        val (lo, hi) = SectionGenerator.parseFloorsRange(params.floors)

        val map = mutableMapOf<Int, Int>()
        for (r in rows) {
            val floor = r.etFloor.text.toString().toIntOrNull()
            if (floor == null) {
                Toast.makeText(this, "Укажите номер этажа во всех строках", Toast.LENGTH_LONG).show()
                return
            }
            if (floor < lo || floor > hi) {
                Toast.makeText(this, "Этаж $floor вне диапазона $lo–$hi", Toast.LENGTH_LONG).show()
                return
            }
            if (map.containsKey(floor)) {
                Toast.makeText(this, "Этаж $floor указан дважды", Toast.LENGTH_LONG).show()
                return
            }
            // Пустое значение = 0 квартир на этаже
            map[floor] = r.etCount.text.toString().trim().toIntOrNull() ?: 0
        }
        WizardState.exceptionFlats = map
        startActivity(Intent(this, TypicalGroupsActivity::class.java))
    }
}
