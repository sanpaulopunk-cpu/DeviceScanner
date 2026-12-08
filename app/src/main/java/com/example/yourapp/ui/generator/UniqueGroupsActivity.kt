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
import android.content.Intent
import com.example.devicescanner.MainActivity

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
        // Слоты, занятые типовыми группами и другими квартирами, —
        // они тёмно-серые и некликабельные, пересечения невозможны
        val occupied = WizardState.typicalSlots.values.flatten().toSet() +
                WizardState.uniqueSlots
                    .filterKeys { it != position }
                    .values.flatten().toSet()
        // Если квартира уже сохранялась — возвращаем её выбор для правки
        val current = WizardState.uniqueSlots[position]
            ?.toMutableSet() ?: mutableSetOf()

        val picker = SlotPicker.build(this, occupied, current)
        AlertDialog.Builder(this)
            .setTitle("$name — назначение слотов")
            .setView(picker)
            .setPositiveButton("Сохранить") { _, _ ->
                WizardState.uniqueSlots[position] = current.toSet()
                button.text = "$name — слотов: ${current.size}"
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
        Toast.makeText(this, "Создано ППК/КС: $created в ЖК/Дом «$jk»", Toast.LENGTH_LONG).show()
        // Возвращаемся в MainActivity с очисткой стека мастера:
        // GenerationParams и TypicalGroups закроются, а не встретят нас при «Назад»
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("OPEN_JK", jk)
        }
        startActivity(intent)
        finish()
    }
}
