package com.example.yourapp.ui.generator

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.devicescanner.R
import com.example.yourapp.data.models.GenerationParams

class GenerationParamsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_generation_params)
        WizardState.reset() // каждая новая генерация начинается с чистого состояния

        val etSection = findViewById<EditText>(R.id.etSection)
        val etFloors = findViewById<EditText>(R.id.etFloors)
        val etExclusions = findViewById<EditText>(R.id.etExclusions)
        val etFlatsTypical = findViewById<EditText>(R.id.etFlatsTypical)
        val etTypicalGroups = findViewById<EditText>(R.id.etTypicalGroups)
        val etFirstFlat = findViewById<EditText>(R.id.etFirstFlat)

        setupEditTextColors(etSection)
        setupEditTextColors(etFloors)
        setupEditTextColors(etExclusions)
        setupEditTextColors(etFlatsTypical)
        setupEditTextColors(etTypicalGroups)
        setupEditTextColors(etFirstFlat)

        findViewById<Button>(R.id.btnNext).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(0, 122, 255))
            setOnClickListener {
                val section = etSection.text.toString().trim()
                val typical = etTypicalGroups.text.toString().toIntOrNull() ?: 0
                val flats = etFlatsTypical.text.toString().toIntOrNull() ?: 0

                // Секция обязательна — без неё мастер не идёт дальше
                if (section.isEmpty()) {
                    Toast.makeText(this@GenerationParamsActivity,
                        "Укажите секцию — генерация без неё запрещена", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                if (typical <= 0 || flats <= 0) {
                    Toast.makeText(this@GenerationParamsActivity,
                        "Заполните типовые группы и квартиры на этаже", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                if (typical + flats > 32) {
                    Toast.makeText(this@GenerationParamsActivity,
                        "Типовые группы ($typical) + квартир на этаже ($flats) = ${typical + flats}. Максимум 32",
                        Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }

                val floorsRaw = etFloors.text.toString()
                val floorList = parseFloors(floorsRaw)
                if (floorList.isEmpty()) {
                    Toast.makeText(this@GenerationParamsActivity,
                        "Укажите хотя бы один этаж", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val exclusions = parseFloors(etExclusions.text.toString())
                // Исключения не должны ссылаться на этажи вне диапазона
                val unknown = exclusions.filter { it !in floorList }
                if (unknown.isNotEmpty()) {
                    Toast.makeText(this@GenerationParamsActivity,
                        "Исключения ${unknown.joinToString(", ")} не входят в этажи: «$floorsRaw»",
                        Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }

                WizardState.jkName = intent.getStringExtra("JK_NAME") ?: ""
                WizardState.section = section
                WizardState.typicalFloorCount = floorList.size
                WizardState.params = GenerationParams(
                    floors = floorsRaw,
                    exclusions = etExclusions.text.toString(),
                    flatsPerTypicalFloor = flats,
                    flatsPerExceptionFloors = "",
                    typicalGroups = typical,
                    firstFlat = etFirstFlat.text.toString().toIntOrNull() ?: 1
                )

                WizardState.exceptionFloorList.clear()
                WizardState.exceptionFloorList.addAll(exclusions)
                startActivity(Intent(this@GenerationParamsActivity, ExceptionFlatsActivity::class.java))
            }
        }
    }

    private fun setupEditTextColors(editText: EditText) {
        editText.setBackgroundColor(ContextCompat.getColor(this, R.color.surfaceRaised))
        editText.setTextColor(ContextCompat.getColor(this, R.color.textPrimary))
        editText.setHintTextColor(ContextCompat.getColor(this, R.color.textSecondary))
    }

    // Разбор строки этажей: "3, 7, 10-12" → [3, 7, 10, 11, 12]
    private fun parseFloors(raw: String): List<Int> {
        val result = mutableListOf<Int>()
        raw.split(",", ";", " ").map { it.trim() }.filter { it.isNotEmpty() }.forEach { token ->
            val range = token.split("-")
            if (range.size == 2) {
                val a = range[0].trim().toIntOrNull()
                val b = range[1].trim().toIntOrNull()
                if (a != null && b != null) for (f in a..b) result.add(f)
            } else {
                token.toIntOrNull()?.let { result.add(it) }
            }
        }
        return result.distinct().sorted()
    }
}
