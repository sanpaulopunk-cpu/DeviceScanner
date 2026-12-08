package com.example.yourapp.ui.generator

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R
import com.example.yourapp.data.models.GenerationParams

class TypicalGroupsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_typical_groups)

        val etNames = findViewById<EditText>(R.id.etTypicalNames)

        findViewById<Button>(R.id.btnNextTypical).setOnClickListener {
            val params = WizardState.params
            if (params == null) {
                Toast.makeText(this, "Параметры не заданы — начните заново", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val names = etNames.text.toString()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (names.size != params.typicalGroups) {
                Toast.makeText(
                    this,
                    "Нужно ${params.typicalGroups} названий, введено ${names.size}",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            WizardState.typicalNames = names
            askSlotsForGroups(0, names.size)
        }
    }

    // Последовательные диалоги: для каждой типовой группы вводим слоты датчиков
    private fun askSlotsForGroups(index: Int, total: Int) {
        if (index >= total) {
            startActivity(Intent(this, UniqueGroupsActivity::class.java))
            return
        }
        val input = EditText(this).apply {
            hint = "Слоты через запятую, например 3,7,12"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Группа ${index + 1}: ${WizardState.typicalNames[index]}")
            .setMessage("Введите номера слотов УСО, входящих в группу:")
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val slots = input.text.toString().split(",")
                    .mapNotNull { it.trim().toIntOrNull() }
                    .filter { it in 1..250 }
                    .toSet()
                WizardState.typicalSlots[index + 1] = slots
                askSlotsForGroups(index + 1, total)
            }
            .setNegativeButton("Пропустить") { _, _ ->
                WizardState.typicalSlots[index + 1] = emptySet()
                askSlotsForGroups(index + 1, total)
            }
            .show()
    }
}
