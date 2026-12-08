package com.example.yourapp.ui.generator

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R

class TypicalGroupsActivity : AppCompatActivity() {

    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_typical_groups)

        val params = WizardState.params
        if (params == null) {
            Toast.makeText(this, "Параметры не заданы — начните заново", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        container = findViewById(R.id.typicalNamesContainer)

        // Ровно столько полей, сколько типовых групп
        for (i in 1..params.typicalGroups) {
            val et = EditText(this).apply {
                hint = "Группа $i — название (КОР1, МГН, ЛХ…)"
                isSingleLine = true
            }
            container.addView(et)
        }

        findViewById<Button>(R.id.btnNextTypical).setOnClickListener {
            val names = mutableListOf<String>()
            for (i in 0 until container.childCount) {
                val et = container.getChildAt(i) as EditText
                names.add(et.text.toString().trim())
            }
            if (names.any { it.isEmpty() }) {
                Toast.makeText(this, "Заполните названия всех групп", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (names.distinct().size != names.size) {
                Toast.makeText(this, "Названия групп должны быть разными", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            WizardState.typicalNames = names
            askSlotsForGroups(0, names.size)
        }
    }

    // Последовательные диалоги: для каждой типовой группы вводим слоты датчиков
    // Последовательно показываем пикер для каждой типовой группы.
    // Занятые слоты (другие группы) тёмно-серые и некликабельные —
    // пересечения физически невозможны
    private fun askSlotsForGroups(index: Int, total: Int) {
        if (index >= total) {
            startActivity(Intent(this, UniqueGroupsActivity::class.java))
            return
        }
        val occupied = WizardState.typicalSlots
            .filterKeys { it != index + 1 }
            .values.flatten()
            .toSet()
        // Если группа уже сохранялась — возвращаем её выбор для правки
        val current = WizardState.typicalSlots[index + 1]
            ?.toMutableSet() ?: mutableSetOf()

        val picker = SlotPicker.build(this, occupied, current)
        AlertDialog.Builder(this)
            .setTitle("Группа ${index + 1}: ${WizardState.typicalNames[index]} — назначение слотов")
            .setView(picker)
            .setPositiveButton("Сохранить") { _, _ ->
                WizardState.typicalSlots[index + 1] = current.toSet()
                askSlotsForGroups(index + 1, total)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
