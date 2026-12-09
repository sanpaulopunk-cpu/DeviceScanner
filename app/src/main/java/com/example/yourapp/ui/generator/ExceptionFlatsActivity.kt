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
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R

// Второй шаг исключений: показывает ТОЛЬКО этажи, введённые на экране
// параметров, напротив каждого — поле «квартир». Пустое поле = 0.
// После этого окна — названия ППК/КС, затем типовые группы.
class ExceptionFlatsActivity : AppCompatActivity() {

    private class Row(val floor: Int, val etCount: EditText)

    private val rows = mutableListOf<Row>()

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val floors: List<Int> = WizardState.exceptionFloorList
        if (floors.isEmpty()) {
            // Исключений нет — сразу к названиям ППК/КС
            startActivity(
                Intent(this@ExceptionFlatsActivity, GenerationNamesActivity::class.java)
            )
            finish()
            return
        }

        val root = LinearLayout(this@ExceptionFlatsActivity).apply {
    orientation = LinearLayout.VERTICAL
    setBackgroundColor(Color.parseColor("#121212")) // тот же тёмный фон, что в остальных окнах
    setPadding(px(16), px(16), px(16), px(16))
}
        setContentView(root)

        root.addView(TextView(this@ExceptionFlatsActivity).apply {
            text = "Количество квартир на этажах-исключениях"
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, px(8))
        })
        root.addView(TextView(this@ExceptionFlatsActivity).apply {
            text = "Пустое поле = 0 квартир (на этаже нет УСО)."
            textSize = 13f
            setTextColor(0xFFAAAAAA.toInt())
            setPadding(0, 0, 0, px(12))
        })

        val scroll = ScrollView(this@ExceptionFlatsActivity)
        val container = LinearLayout(this@ExceptionFlatsActivity).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(container)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        val sortedFloors: List<Int> = floors.sorted()
        sortedFloors.forEach { floor: Int ->
            val row = LinearLayout(this@ExceptionFlatsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(
                TextView(this@ExceptionFlatsActivity).apply {
                    text = "Этаж $floor"
                    textSize = 16f
                    setTextColor(Color.parseColor("#212121"))
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            val et = EditText(this@ExceptionFlatsActivity).apply {
                hint = "Квартир (пусто = 0)"
                inputType = InputType.TYPE_CLASS_NUMBER
                WizardState.exceptionFlats[floor]?.let { setText(it.toString()) }
            }
            row.addView(
                et,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(px(8), 0, 0, 0) }
            )
            container.addView(row)
            rows.add(Row(floor, et))
        }

        val ctx = this@ExceptionFlatsActivity
        root.addView(
            Button(this@ExceptionFlatsActivity).apply {
                text = "Далее"
                isAllCaps = false
                setOnClickListener {
                    WizardState.exceptionFlats = mutableMapOf()
                    rows.forEach { r: Row ->
                        WizardState.exceptionFlats[r.floor] =
                            r.etCount.text.toString().trim().toIntOrNull() ?: 0
                    }
                    ctx.startActivity(Intent(ctx, GenerationNamesActivity::class.java))
                    ctx.finish()
                }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, px(12), 0, 0) }
        )
    }
}
