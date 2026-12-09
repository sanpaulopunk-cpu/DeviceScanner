package com.example.devicescanner.ui.generator

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

// Второй шаг исключений: показывает ТОЛЬКО этажи, введённые на экране
// параметров, напротив каждого — поле «квартир». Пустое поле = 0.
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

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            setPadding(px(16), px(16), px(16), px(16))
        }
        setContentView(root)

        root.addView(TextView(this).apply {
            text = "Количество квартир на этажах-исключениях"
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, px(8))
        })
        root.addView(TextView(this).apply {
            text = "Пустое поле = 0 квартир (на этаже нет УСО)."
            textSize = 13f
            setTextColor(Color.parseColor("#AAAAAA"))
            setPadding(0, 0, 0, px(12))
        })

        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(container)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        val sortedFloors = floors.sorted()
        sortedFloors.forEach { floor ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(
                TextView(this).apply {
                    text = "Этаж $floor"
                    textSize = 16f
                    // БЫЛО #212121 (невидимо на тёмном фоне) — стало белым
                    setTextColor(Color.WHITE)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            val et = EditText(this).apply {
                hint = "Квартир (пусто = 0)"
                inputType = InputType.TYPE_CLASS_NUMBER
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#888888"))
                background = GradientDrawable().apply {
                    setColor(Color.argb(115, 25, 25, 25))
                    cornerRadius = px(14).toFloat()
                }
                setPadding(px(16), px(14), px(16), px(14))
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

        root.addView(
            Button(this).apply {
                text = "Далее"
                isAllCaps = false
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.rgb(0, 122, 255))
                setOnClickListener {
                    WizardState.exceptionFlats = mutableMapOf()
                    rows.forEach { r ->
                        WizardState.exceptionFlats[r.floor] =
                            r.etCount.text.toString().trim().toIntOrNull() ?: 0
                    }
                    startActivity(
                        Intent(this@ExceptionFlatsActivity, GenerationNamesActivity::class.java)
                    )
                    finish()
                }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, px(12), 0, 0) }
        )
    }
}
