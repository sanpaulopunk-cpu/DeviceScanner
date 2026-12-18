package com.example.devicescanner.ui

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.data.DeviceTypes
import com.example.devicescanner.data.PpkNetwork
import com.example.devicescanner.data.UsoConfigWriter
import com.example.devicescanner.data.UsoEntry
import java.io.File

// Экран выбора таблицы для заливки: ЖК/Дом → ППК/КС → подтверждение → заливка.
// Читает таблицы приложения напрямую (CSV), без промежуточных файлов.
class PpkPickActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 32)
        }
        scroll.addView(listContainer)
        setContentView(scroll)
        showFolders()
    }

    // ---------- Уровень 1: список ЖК/Дом ----------

    private fun showFolders() {
        title = "Выбор ЖК/Дома"
        listContainer.removeAllViews()
        val root = getExternalFilesDir(null) ?: return
        val folders = root.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: return

        listContainer.addView(
            button("← Назад") { finish() }
        )

        if (folders.isEmpty()) {
            listContainer.addView(
                label("Нет ЖК/Домов. Сначала создайте их в главном меню.")
            )
            return
        }
        folders.forEach { f ->
            val tables = tablesIn(f)
            listContainer.addView(
                button("${f.name} — ППК/КС: ${tables.size}", big = true) { showTables(f) }
            )
        }
    }

    // ---------- Уровень 2: список ППК/КС внутри ЖК ----------

    private fun showTables(folder: File) {
        title = folder.name
        listContainer.removeAllViews()
        listContainer.addView(button("← Назад к ЖК/Домам") { showFolders() })

        val tables = tablesIn(folder)
        if (tables.isEmpty()) {
            listContainer.addView(label("В этом ЖК/Доме нет ППК/КС"))
            return
        }
        tables.forEach { t ->
            val d = parseTable(t)
            if (d == null) return@forEach
            val meta = buildString {
                if (d.section.isNotBlank() || d.floor.isNotBlank()) {
                    append("секция ${d.section}, этаж ${d.floor} — ")
                }
                append("залить: ${d.devices.size}")
                if (d.skippedNoHex > 0) append(", без HEX пропущено: ${d.skippedNoHex}")
            }
            listContainer.addView(
                button("${t.nameWithoutExtension} — $meta", big = true) { confirmAndWrite(t, d) }
            )
        }
    }

    // ---------- Разбор таблицы (тот же формат, что в loadTable) ----------

    private class TableData(
        val section: String,
        val floor: String,
        val devices: List<UsoEntry>,
        val skippedNoHex: Int
    )

    private fun parseTable(file: File): TableData? {
        return try {
            var section = ""
            var floor = ""
            var mode = "DEVICES"
            var headerSeen = false
            val groupNames = HashMap<Int, String>()
            val devices = ArrayList<UsoEntry>()
            var skipped = 0

            file.readLines().forEach { raw ->
                val t = raw.trim()
                when {
                    t.startsWith("#TABLE") -> {
                        val p = t.split(";")
                        section = p.firstOrNull { it.startsWith("Секция=") }
                            ?.removePrefix("Секция=")?.trim() ?: ""
                        floor = p.firstOrNull { it.startsWith("Этаж=") }
                            ?.removePrefix("Этаж=")?.trim() ?: ""
                        return@forEach
                    }
                    t.startsWith("#GROUPS") -> { mode = "GROUPS"; return@forEach }
                    t.startsWith("#DEVICES") -> { mode = "DEVICES"; return@forEach }
                    t.isEmpty() -> return@forEach
                }
                if (mode == "GROUPS") {
                    val p = t.split(";")
                    if (p.size >= 2) {
                        val no = p[0].trim().toIntOrNull() ?: return@forEach
                        groupNames[no] = p[1].trim()
                    }
                    return@forEach
                }
                val p = t.split(";")
                if (p[0].trim() == "№") { headerSeen = true; return@forEach }
                val num = p[0].trim().toIntOrNull() ?: return@forEach

                val type: String
                val serial: String
                val group: Int
                when {
                    // Новый формат: №;Тип;Серийный;HEX;№группы;Блок
                    headerSeen && p.size >= 5 -> {
                        type = p[1].trim()
                        serial = p[3].trim()
                        group = p[4].trim().toIntOrNull() ?: 0
                    }
                    // Старая раскладка: №;Этаж;Квартира;Группа;Тип;Серийный
                    p.size >= 6 -> {
                        type = p[4].trim()
                        serial = p[5].trim()
                        group = 0
                    }
                    // Старый devices: №;Тип;HEX
                    p.size >= 3 -> {
                        type = p[1].trim()
                        serial = p[2].trim()
                        group = 0
                    }
                    else -> return@forEach
                }
                // Заливать можно только записи с HEX: плановые строки и
                // офлайн-привязки (HEX придёт после обновления) пропускаем
                if (serial.isBlank() || serial == "0") { skipped++; return@forEach }

                devices.add(
                    UsoEntry(
                        slot = num - 1,
                        serialHex = serial.uppercase(),
                        devType = DeviceTypes.devTypeFor(serial, type) ?: 0,
                        name = groupNames[group]?.takeIf { it.isNotBlank() } ?: type,
                        group = group
                    )
                )
            }
            if (devices.isEmpty()) null
            else TableData(section, floor, devices, skipped)
        } catch (e: Exception) {
            null
        }
    }

    // ---------- Подтверждение и заливка ----------

    private fun confirmAndWrite(table: File, d: TableData) {
        val meta = buildString {
            if (d.section.isNotBlank() || d.floor.isNotBlank()) {
                append("секция ${d.section}, этаж ${d.floor}\n")
            }
            append("Устройств: ${d.devices.size}")
            if (d.skippedNoHex > 0) append("\nБез HEX (плановые) пропущено: ${d.skippedNoHex}")
        }
        AlertDialog.Builder(this)
            .setTitle("Залить в ППК: ${table.nameWithoutExtension}?")
            .setMessage(meta)
            .setPositiveButton("Залить") { _, _ -> startWrite(d.devices) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun startWrite(devices: List<UsoEntry>) {
        val writer = UsoConfigWriter(
            onProgress = { done, total ->
                runOnUiThread { title = "Заливка: $done из $total" }
            },
            onError = { msg ->
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
            }
        )
        writer.writeUso(devices, socketFactory = PpkNetwork.network?.socketFactory)
    }

    // ---------- Вспомогательное ----------

    private fun tablesIn(folder: File): List<File> =
        folder.listFiles { f -> f.isFile && f.extension == "csv" }
            ?.sortedBy { it.name } ?: emptyList()

    private fun label(text: String) = TextView(this).apply {
        text = text
        textSize = 14f
        setPadding(0, 24, 0, 24)
    }

    private fun button(text: String, big: Boolean = false, onClick: () -> Unit) =
        TextView(this).apply {
            this.text = text
            textSize = if (big) 16f else 16f
            setPadding(0, if (big) 32 else 20, 0, if (big) 32 else 20)
            setOnClickListener { onClick() }
        }
}
