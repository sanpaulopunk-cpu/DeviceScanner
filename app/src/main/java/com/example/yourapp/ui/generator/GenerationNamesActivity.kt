package com.example.yourapp.ui.generator

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.yourapp.data.generators.SectionGenerator

object WizardState {
    var jkName: String = ""
    var params: com.example.yourapp.data.models.GenerationParams? = null
    var ppcNames: List<String> = emptyList()
    var typicalNames: List<String> = emptyList()
    var typicalSlots: MutableMap<Int, Set<Int>> = mutableMapOf()
    var uniqueSuffix: String = "кв"
    var uniqueSlots: MutableMap<Int, Set<Int>> = mutableMapOf()
    var exceptionFlats: MutableMap<Int, Int> = mutableMapOf()
    var exceptionFloorList: MutableList<Int> = mutableListOf()

    // Полный сброс состояния мастера — вызывается при входе в новую генерацию,
    // чтобы слоты и названия прошлой генерации не подмешивались в новую
    fun reset() {
        jkName = ""
        params = null
        ppcNames = emptyList()
        typicalNames = emptyList()
        typicalSlots.clear()
        uniqueSuffix = "кв"
        uniqueSlots.clear()
        exceptionFlats.clear()
        exceptionFloorList.clear()
    }
}
// Экран «Названия ППК/КС по этажам». Вся разметка строится программно,
// чтобы не зависеть от activity_generation_names.xml
class GenerationNamesActivity : AppCompatActivity() {

    // Поле и его этаж держим парой — запасное название берём из этажа,
    // а не из порядкового номера поля
    private class Field(val floor: Int, val et: EditText)

    private val fields = mutableListOf<Field>()

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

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
    setBackgroundColor(Color.parseColor("#121212")) // тот же тёмный фон, что в остальных окнах
    setPadding(px(16), px(16), px(16), px(16))
}
        setContentView(root)

        root.addView(TextView(this).apply {
            text = "Названия ППК/КС по этажам"
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, px(8))
        })
        root.addView(TextView(this).apply {
            text = "Пустое поле = «Этаж N»"
            textSize = 13f
            setTextColor(0xFFAAAAAA.toInt())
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

        val (startFloor, endFloor) = SectionGenerator.parseFloorsRange(params.floors)
        val excluded = SectionGenerator.parseExclusions(params.exclusions)

        for (floor in startFloor..endFloor) {
            if (floor in excluded) continue
            val et = EditText(this).apply {
                hint = "Этаж $floor — название ППК/КС"
                isSingleLine = true
                setTextColor(Color.WHITE)
                setHintTextColor(0xFF888888.toInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(115, 25, 25, 25))
                    cornerRadius = px(14).toFloat()
                }
                setPadding(px(16), px(14), px(16), px(14))
            }
            container.addView(
                et,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, px(8)) }
            )
            fields.add(Field(floor, et))
        }

        // Страховка: этажи не нашлись (некорректный диапазон/исключения) —
        // даём одно общее поле, чтобы мастер не блокировался
        if (fields.isEmpty()) {
            val et = EditText(this).apply {
                hint = "Название ППК/КС"
                isSingleLine = true
                setTextColor(Color.WHITE)
                setHintTextColor(0xFF888888.toInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(115, 25, 25, 25))
                    cornerRadius = px(14).toFloat()
                }
                setPadding(px(16), px(14), px(16), px(14))
            }
            container.addView(
                et,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, px(8)) }
            )
            fields.add(Field(1, et))
        }

        root.addView(
            Button(this).apply {
                text = "Далее"
                isAllCaps = false
                setOnClickListener {
                    val names = mutableListOf<String>()
                    for (f in fields) {
                        val text = f.et.text.toString().trim()
                        names.add(if (text.isEmpty()) "Этаж ${f.floor}" else text)
                    }
                    if (names.distinct().size != names.size) {
                        Toast.makeText(
                            this@GenerationNamesActivity,
                            "Названия ППК/КС должны быть разными",
                            Toast.LENGTH_LONG
                        ).show()
                        return@setOnClickListener
                    }
                    WizardState.ppcNames = names
                    startActivity(
                        Intent(this@GenerationNamesActivity, TypicalGroupsActivity::class.java)
                    )
                }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, px(12), 0, 0) }
        )
    }
}
