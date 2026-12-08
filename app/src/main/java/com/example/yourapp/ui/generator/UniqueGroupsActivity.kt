package com.example.yourapp.ui.generator

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R
import com.example.yourapp.data.generators.SectionGenerator
import com.example.yourapp.data.models.Section
import java.io.File

class UniqueGroupsActivity : AppCompatActivity() {

    private lateinit var etSuffix: EditText

    private fun currentSuffix(): String = etSuffix.text.toString().ifBlank { "кв" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_unique_groups)

        val params = WizardState.params
        if (params == null) {
            Toast.makeText(this, "Параметры не заданы — начните заново", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        etSuffix = findViewById(R.id.etUniqueSuffix)
        val container = findViewById<LinearLayout>(R.id.uniqueGroupsContainer)
        val (startFloor, _) = SectionGenerator.parseFloorsRange(params.floors)

        for (i in 1..params.flatsPerTypicalFloor) {
            val groupId = params.typicalGroups + i
            val name = SectionGenerator.uniqueGroupName(
                groupId, startFloor, startFloor, params, currentSuffix()
            )
            val b = Button(this).apply {
                text = "$name — слотов: 0"
                isAllCaps = false
                setOnClickListener { askSlots(groupId, i, this) }
            }
            container.addView(b)
        }

        findViewById<Button>(R.id.btnGenerate).setOnClickListener {
            WizardState.uniqueSuffix = currentSuffix()
            generate()
        }
    }

    private fun askSlots(groupId: Int, position: Int, button: Button) {
        val params = WizardState.params ?: return
        val startFloor = SectionGenerator.parseFloorsRange(params.floors).first
        val name = SectionGenerator.uniqueGroupName(
            groupId, startFloor, startFloor, params, currentSuffix()
        )
        val input = EditText(this).apply {
            hint = "Слоты через запятую"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Группа «$name»")
            .setMessage("Введите номера слотов УСО этой группы:")
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val slots = input.text.toString().split(",")
                    .mapNotNull { it.trim().toIntOrNull() }
                    .filter { it in 1..250 }
                    .toSet()
                WizardState.uniqueSlots[position] = slots
                button.text = "$name — слотов: ${slots.size}"
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun generate() {
        val params = WizardState.params ?: return
        val section = SectionGenerator.generate(
            params, WizardState.typicalNames, WizardState.uniqueSuffix
        )
        saveTables(section)
    }

    // Пишем таблицы ППК/КС в папку ЖК: одна строка на слот
    private fun saveTables(section: Section) {
        val jk = WizardState.jkName.ifBlank { "ЖК" }
        val folder = File(getExternalFilesDir(null) ?: filesDir, jk).apply { mkdirs() }
        var created = 0
        WizardState.ppcNames.forEach { name ->
            val clean = name.trim().replace("/", "_").replace("\\", "_")
            val file = File(folder, "$clean.csv")
            val sb = StringBuilder()
            sb.appendLine("№;Этаж;Квартира;Группа")
            section.slots.forEach { s ->
                sb.appendLine("${s.slotNumber};${s.floor};${s.flatNumber};${s.groupId}")
            }
            file.writeText(sb.toString())
            created++
        }
        Toast.makeText(this, "Создано таблиц: $created в ЖК/Дом «$jk»", Toast.LENGTH_LONG).show()
        finish()
    }
}
