package com.example.devicescanner.ui.generator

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
                groupId, startFloor, startFloor, params, currentSuffix(),
                WizardState.exceptionFlats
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

    // Пишем по одному CSV на этаж-ППК. Формат, который читает MainActivity:
    // #GROUPS — реестр групп ППК (типовые + «квN»),
    // #DEVICES — слоты: №;Тип;Серийный;HEX;№группы.
    // Тип и серийник пустые — заполняются при сканировании,
    // поэтому счётчик занятых слотов в MainActivity считает только привязанные УСО
    private fun saveTables(section: Section) {
        val params = WizardState.params ?: return
        val jk = WizardState.jkName.ifBlank { "ЖК" }

        if (WizardState.ppcNames.isEmpty()) {
            Toast.makeText(
                this,
                "Названия ППК/КС не заданы — генерация прервана. Проверьте шаг названий",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        // Восстанавливаем пары «этаж → название ППК»: имена вводились
        // по этажам без исключений, в том же порядке
        val (startFloor, endFloor) = SectionGenerator.parseFloorsRange(params.floors)
        val excluded = SectionGenerator.parseExclusions(params.exclusions)
        val floorNames = mutableListOf<Pair<Int, String>>()
        var idx = 0
        for (floor in startFloor..endFloor) {
            if (floor in excluded) continue
            if (idx >= WizardState.ppcNames.size) break
            floorNames.add(floor to WizardState.ppcNames[idx])
            idx++
        }

        val folder = File(getExternalFilesDir(null) ?: filesDir, jk).apply { mkdirs() }
        var created = 0
        floorNames.forEach { (floor, name) ->
            val clean = name.trim().replace("/", "_").replace("\\", "_")
            if (clean.isBlank()) return@forEach
            val file = File(folder, "$clean.csv")
            val sb = StringBuilder()
            sb.append(
                SectionGenerator.groupsCsv(floor, params, WizardState.typicalNames, WizardState.exceptionFlats)
            )
            sb.appendLine("#DEVICES")
            sb.appendLine("№;Тип;Серийный;HEX;№группы")
            section.slots
                .filter { it.floor == floor }
                .sortedBy { it.slotNumber }
                .forEach { s ->
                    sb.appendLine("${s.slotNumber};;;;${s.groupId}")
                }
            file.writeText(sb.toString())
            created++
        }
        Toast.makeText(this, "Создано ППК/КС: $created в ЖК/Дом «$jk»", Toast.LENGTH_LONG).show()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("OPEN_JK", jk)
        }
        startActivity(intent)
        finish()
    }
}
