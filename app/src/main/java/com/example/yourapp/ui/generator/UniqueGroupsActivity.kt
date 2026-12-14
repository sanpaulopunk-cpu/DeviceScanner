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
import com.example.devicescanner.MainActivity
import com.example.yourapp.data.generators.SectionGenerator
import com.example.yourapp.data.models.Section
import java.io.File
import com.example.yourapp.data.generators.GeneratedTablesWriter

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
        val (startFloor, endFloor) = SectionGenerator.parseFloorsRange(params.floors)

        for (i in 1..params.flatsPerTypicalFloor) {
            val groupId = params.typicalGroups + i
            val name = SectionGenerator.uniqueGroupName(
                groupId, startFloor, endFloor, params, currentSuffix(),
                WizardState.exceptionFlats
            )
            val button = Button(this).apply {
                text = "$name — слотов: 0"
                isAllCaps = false
                setOnClickListener { askSlots(groupId, i, this) }
            }
            container.addView(button)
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
            groupId, startFloor, startFloor, params, currentSuffix(),
            WizardState.exceptionFlats
        )
        val occupied = WizardState.typicalSlots.values.flatten().toSet() +
                WizardState.uniqueSlots
                    .filterKeys { it != position }
                    .values.flatten().toSet()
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
            params = params,
            typicalGroupNames = WizardState.typicalNames,
            uniqueSuffix = WizardState.uniqueSuffix,
            typicalSlots = WizardState.typicalSlots,
            uniqueSlots = WizardState.uniqueSlots,
            exceptionFlats = WizardState.exceptionFlats
        )
        saveTables(section)
    }

    private fun saveTables(section: Section) {
        val params = WizardState.params ?: return
        val jk = WizardState.jkName.ifBlank { "ЖК" }

        // Имена могут быть и пустыми (все поля по умолчанию) — важно,
        // что список существует; пустые значения = имя «секция.этаж»
        if (WizardState.ppcNames.isEmpty() && WizardState.ppcNameByFloor.isEmpty()) {
            Toast.makeText(
                this,
                "Названия ППК/КС не заданы — генерация прервана. Проверьте шаг названий",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val root = getExternalFilesDir(null) ?: filesDir
        val folder = File(root, jk).apply { mkdirs() }

        val (created, skipped) = GeneratedTablesWriter.create(
            section = section,
            folder = folder,
            params = params,
            typicalNames = WizardState.typicalNames,
            exceptionFlats = WizardState.exceptionFlats,
            sectionName = WizardState.section,
            nameByFloor = WizardState.ppcNameByFloor
        )

        Toast.makeText(
            this,
            "Создано ППК/КС: $created, пропущено (уже есть): $skipped в ЖК/Дом «$jk»",
            Toast.LENGTH_LONG
        ).show()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("OPEN_JK", jk)
        }
        startActivity(intent)
        finish()
    }
