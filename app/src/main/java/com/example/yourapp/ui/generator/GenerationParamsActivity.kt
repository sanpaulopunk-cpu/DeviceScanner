package com.example.devicescanner.ui.generator


import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R
import com.example.devicescanner.data.models.GenerationParams



class GenerationParamsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_generation_params)
        WizardState.reset() // каждая новая генерация начинается с чистого состояния


        // Находим все поля ввода и задаём им цвета
        val etFloors = findViewById<EditText>(R.id.etFloors)
        val etExclusions = findViewById<EditText>(R.id.etExclusions)
        val etFlatsTypical = findViewById<EditText>(R.id.etFlatsTypical)
        val etTypicalGroups = findViewById<EditText>(R.id.etTypicalGroups)
        val etFirstFlat = findViewById<EditText>(R.id.etFirstFlat)

        // Устанавливаем цвета для полей ввода
        setupEditTextColors(etFloors)
        setupEditTextColors(etExclusions)
        setupEditTextColors(etFlatsTypical)
        setupEditTextColors(etTypicalGroups)
        setupEditTextColors(etFirstFlat)

        findViewById<Button>(R.id.btnNext).apply {
            // Цвета кнопки: белый текст на синем фоне
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(0, 122, 255)) // Яркий синий
            setOnClickListener {
                val typical = etTypicalGroups.text.toString().toIntOrNull() ?: 0
                val flats = etFlatsTypical.text.toString().toIntOrNull() ?: 0
                if (typical <= 0 || flats <= 0) {
                    Toast.makeText(this@GenerationParamsActivity, "Заполните типовые группы и квартиры на этаже", Toast.LENGTH_LONG).show()
            return@setOnClickListener
        }
        if (typical + flats > 32) {
            Toast.makeText(
                this@GenerationParamsActivity,
                "Типовые группы ($typical) + квартир на этаже ($flats) = ${typical + flats}. Максимум 32",
                Toast.LENGTH_LONG
            ).show()
            return@setOnClickListener
        }

        WizardState.jkName = intent.getStringExtra("JK_NAME") ?: ""
        WizardState.params = GenerationParams(
            floors = etFloors.text.toString(),
            exclusions = etExclusions.text.toString(),
            flatsPerTypicalFloor = flats,
            flatsPerExceptionFloors = "",
            typicalGroups = typical,
            firstFlat = etFirstFlat.text.toString().toIntOrNull() ?: 1
        )

        // Список этажей-исключений для второго окна:
        // количества вводятся в ExceptionFlatsActivity, не здесь
        WizardState.exceptionFloorList.clear()
        WizardState.exceptionFloorList.addAll(parseFloors(etExclusions.text.toString()))
        startActivity(Intent(this@GenerationParamsActivity, ExceptionFlatsActivity::class.java))
    }
}

// Функция для настройки цветов полей ввода
private fun setupEditTextColors(editText: EditText) {
    // Белый фон
    editText.setBackgroundColor(Color.WHITE)
    // Чёрный текст
    editText.setTextColor(Color.BLACK)
    // Цвет курсора — синий (по умолчанию)
    editText.highlightColor = Color.rgb(0, 122, 255)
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
