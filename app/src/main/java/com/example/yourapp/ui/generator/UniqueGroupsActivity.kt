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

    // Имя без коллизий: свободная база остаётся как есть,
    // занятая получает суффикс «.N» (максимальный существующий + 1)
    private fun uniqueName(base: String, existing: Collection<String>): String {
        if (existing.none { it == base }) return base
        var max = 1
        for (name in existing) {
            if (!name.startsWith("$base.")) continue
            name.removePrefix("$base.").toIntOrNull()?.let { if (it > max) max = it }
        }
        return "$base.${max + 1}"
    }

    // Пишем по одному CSV на этаж-ППК. Формат, который читает MainActivity:
    // #TABLE — метаданные секции и этажа, #GROUPS — реестр групп ППК,
    // #DEVICES — слоты: №;Тип;Серийный;HEX;№группы.
    // Тип и серийник пустые — заполняются при сканировании,
    // поэтому счётчик занятых слотов в MainActivity считает только привязанные УСО.
    // Существующие файлы не перезаписываются: имя строится с учётом
    // уже созданных таблиц этого ЖК/Дома
    private fun saveTables(section: Section) {
        val params = WizardState.params ?: return
        val jk = WizardState.jkName.ifBlank { "ЖК" }

        val root = getExternalFilesDir(null) ?: filesDir
        val folder = File(root, jk).apply { mkdirs() }
        val sectionName = WizardState.section.ifEmpty { "0" }

        // Названия вводились по этажам без исключений, в порядке полей экрана
        val (startFloor, endFloor) = SectionGenerator.parseFloorsRange(params.floors)
        val excluded = SectionGenerator.parseExclusions(params.exclusions)
        val floors = (startFloor..endFloor).filter { it !in excluded }

        // Существующие имена ППК/КС дома — источник суффиксов дублей
        val existing = folder.listFiles { f -> f.isFile && f.name.endsWith(".csv") }
            ?.map { it.nameWithoutExtension }?.toMutableList() ?: mutableListOf()

        var created = 0
        var skipped = 0
        floors.forEachIndexed { idx, floor ->
            // Пользовательское имя приоритетнее, иначе «секция.этаж»
            val base = WizardState.ppcNames.getOrNull(idx)?.takeIf { it.isNotBlank() }
                ?: "$sectionName.$floor"
            val name = uniqueName(base, existing)
            val clean = name.trim().replace("/", "_").replace("\\", "_")
            val file = File(folder, "$clean.csv")

            // Двойная страховка: существующий файл не трогаем ни при каком раскладе
            if (file.exists()) {
                android.util.Log.w("Generation", "Таблица «$name» уже существует — пропущена")
                skipped++
                return@forEachIndexed
            }

            val sb = StringBuilder()
            sb.appendLine("#TABLE;Секция=$sectionName;Этаж=$floor")
            sb.append(
                SectionGenerator.groupsCsv(
                    floor, params, WizardState.typicalNames, WizardState.exceptionFlats
                )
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
            existing.add(name)   // следующие этажи этой генерации не столкнутся
            created++
        }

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
}
