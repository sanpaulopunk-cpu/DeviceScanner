package com.example.devicescanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.Bitmap
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Bundle
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.example.devicescanner.data.SiteArchiveImport
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject
import com.example.devicescanner.ui.printer.PrinterActivity
import com.example.devicescanner.data.printer.LabelPart
import com.example.devicescanner.data.printer.LabelRenderer
import com.example.devicescanner.data.printer.LabelSettings
import com.example.devicescanner.data.printer.LabelSize
import com.example.devicescanner.data.printer.LabelBuffer
import com.example.devicescanner.data.printer.NiimbotPrinter
import com.example.devicescanner.data.DeviceTypes
import com.example.devicescanner.BuildConfig
import com.example.yourapp.ui.generator.GenerationParamsActivity
import com.example.devicescanner.ui.ScanOverlayView
import com.example.devicescanner.ui.printer.PrintSettingsDialog
import com.example.devicescanner.data.naturalCompare
import com.example.devicescanner.data.Updater
import com.example.devicescanner.data.CompositeBinding
import android.os.Handler
import android.os.Looper
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.SurfaceOrientedMeteringPointFactory




class MainActivity : AppCompatActivity() {

    // Группа ППК: типовая (имя одинаково на любом этаже) или динамическая.
    // (имя = приписка + номер квартиры, напр. «кв105»).
    data class GroupDef(val no: Int, val name: String, val isDynamic: Boolean)

    // serial — HEX устройства (радио-ID), он нужен для привязки к ППК.
    // prodSerial — производственный серийник 1106…, сохраняется отдельно.
    // groupNo — номер группы внутри ППК (нумерация всегда с 1).
    data class DeviceRow(
        val num: Int,                 // № слота
        val type: String,             // тип УСО
        val serial: String,           // HEX
        val prodSerial: String = "",  // серийник 1106…
        val groupNo: Int = 0,         // № группы (из реестра #GROUPS)
        val label: String = "",       // подпись (старые таблицы)
        val legacyGroupName: String = "", // имя группы из старой раскладки
        val parentCode: String = ""   // код блока АМР-4; пусто у обычных и плановых строк
    )

    companion object {
        const val MAX_FOLDERS = 10
        const val MAX_TABLES = 250
        const val MAX_ROWS = 250     // максимум УСО в одной ППК/КС
        const val CAMERA_REQUEST_CODE = 100
        private const val REQ_AMR = 4101   // запрос мастера привязки АМР-4
        const val IMPORT_REQUEST_CODE = 101
        const val SCAN_FRAME_SIDE_CM = 4f // Размер прицела 4×4 см
    }

    private lateinit var previewView: PreviewView
    private lateinit var logoView: ImageView
    private lateinit var scanFrame: View
    private lateinit var overlayBackground: View
    private lateinit var manualInputButton: Button
    private lateinit var resultText: TextView
    private lateinit var scanButton: Button
    private lateinit var tableButton: Button
    private lateinit var filesButton: Button
    private lateinit var btnTorch: Button
    private lateinit var viewTableButton: Button

    // Экран со списками (создаётся программно)
    private lateinit var listScroll: ScrollView
    private lateinit var listContent: LinearLayout

    private val rows = mutableListOf<DeviceRow>()
    private val groups = mutableListOf<GroupDef>()
    private var currentTable: File? = null
    private var currentFolder: File? = null // ЖК/Дом, в котором мы сейчас находимся
    private var currentSection: String = ""  // секция текущей ППК/КС
    private var currentFloor: String = ""    // этаж текущей ППК/КС
    private var siteDialog: AlertDialog? = null
    private val sitePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) previewSites(files.distinct())
    }
    private var importTarget: File? = null  // ЖК/Дом, в который идёт импорт
    private var amrBaseHex: String? = null   // HEX базы блока АМР-4, открытого в мастере

    @Volatile private var scanning = false
    @Volatile private var lastScanned: String? = null
    private var cameraBound = false
    private var pendingScan = false

    private var camera: Camera? = null
    private var torchOn = false
    private val autoFocusHandler = Handler(Looper.getMainLooper())
    private val autoFocusRunnable = object : Runnable {
        override fun run() {
            if (cameraBound && scanning) startAutoFocusLoop()
        }
    }

    private val analyzerExecutor = Executors.newSingleThreadExecutor()
    private val printExecutor = Executors.newSingleThreadExecutor()
    // Отдельный поток для экспорта файлов, чтобы камера его не блокировала
    private val exportExecutor = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .build()
    )

    // ---------- утилиты ----------

    private fun px(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun sanitizeName(name: String): String =
        name.trim().replace("/", "_").replace("\\", "_")

    // Пункт списка: основная кнопка + кнопка «⋯» с меню (если меню задано)
    private fun listItemRow(
        text: String,
        onClick: () -> Unit,
        onMenu: (() -> Unit)? = null
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(px(12), px(6), px(12), px(6)) }
        }

        val b = Button(this).apply {
            this.text = text
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.argb(115, 25, 25, 25))
                cornerRadius = px(14).toFloat()
            }
            setPadding(px(16), px(14), px(16), px(14))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }
        row.addView(b)

        if (onMenu != null) {
            val menu = Button(this).apply {
                this.text = "⋯"
                isAllCaps = false
                setTextColor(Color.WHITE)
                textSize = 20f
                background = GradientDrawable().apply {
                    setColor(Color.argb(115, 25, 25, 25))
                    cornerRadius = px(14).toFloat()
                }
                setPadding(0, px(8), 0, px(8))
                layoutParams = LinearLayout.LayoutParams(
                    px(44), LinearLayout.LayoutParams.MATCH_PARENT
                ).apply { setMargins(px(6), 0, 0, 0) }
                setOnClickListener { onMenu() }
            }
            row.addView(menu)
        }
        return row
    }

    // Пункт списка без меню (кнопки «＋», «← Назад» и т.п.)
    private fun listItemButton(text: String, onClick: () -> Unit): LinearLayout =
        listItemRow(text, onClick, null)

    private fun sectionHeader(text: String): TextView {
        val t = TextView(this)
        t.text = text
        t.setTextColor(Color.WHITE)
        t.textSize = 18f
        t.setPadding(px(16), px(8), px(16), px(8))
        return t
    }

    // ---------- хранилище ----------

    private fun filesRoot(): File = getExternalFilesDir(null) ?: filesDir

    // Служебные папки, которые не являются ЖК/Дом
    private val serviceDirs = setOf("export")

    private fun allFolders(): List<File> =
        filesRoot().listFiles { f -> f.isDirectory && f.name !in serviceDirs }
            ?.sortedWith { a, b -> naturalCompare(a.name, b.name) }
            ?: emptyList()

    private fun tablesIn(folder: File): List<File> =
        folder.listFiles { f -> f.isFile && f.name.endsWith(".csv") }
            ?.sortedWith { a, b -> naturalCompare(a.nameWithoutExtension, b.nameWithoutExtension) }
            ?: emptyList()

    private fun countRows(file: File): Int = try {
        var section = "DEVICES"
        var headerSeen = false
        var parentCol = -1          // колонка «Блок» (метка офлайн-привязки)
        var count = 0
        file.readLines().forEach { line ->
            val t = line.trim()
            when {
                t.startsWith("#TABLE") -> return@forEach
                t.startsWith("#GROUPS") -> { section = "GROUPS"; return@forEach }
                t.startsWith("#DEVICES") -> { section = "DEVICES"; return@forEach }
                t.isEmpty() -> return@forEach
            }
            if (section == "GROUPS") return@forEach
            val p = t.split(";")
            if (p[0].trim() == "№") {
                headerSeen = true
                parentCol = p.indexOfFirst { it.trim() == "Блок" }
                return@forEach
            }
            if (p[0].trim().toIntOrNull() == null) return@forEach
            val hex = if (headerSeen)
                p.getOrNull(3)?.trim().orEmpty()          // HEX
            else
                p.getOrNull(2)?.trim().orEmpty()          // старые форматы
            val parent = if (parentCol >= 0)
                p.getOrNull(parentCol)?.trim().orEmpty()
            else ""
            if (hex.isNotEmpty() || parent.isNotEmpty()) count++
        }
        count
    } catch (e: Exception) {
        0
    }

    // ---------- метаданные ППК/КС (секция, этаж) ----------

    // Первая строка CSV: #TABLE;Секция=1;Этаж=2
    private fun tableMetaLine(section: String, floor: String): String =
        "#TABLE;Секция=$section;Этаж=$floor"

    private fun tableMeta(file: File): Pair<String, String> {
        return try {
            val line = file.readLines().firstOrNull { it.startsWith("#TABLE") }
                ?: return "" to ""
            val p = line.split(";")
            val section = p.firstOrNull { it.startsWith("Секция=") }
                ?.removePrefix("Секция=")?.trim() ?: ""
            val floor = p.firstOrNull { it.startsWith("Этаж=") }
                ?.removePrefix("Этаж=")?.trim() ?: ""
            section to floor
        } catch (e: Exception) {
            "" to ""
        }
    }

        // Сохранение текущей таблицы. true — успех, false — сбой записи.
    // Запись атомарная: сначала во временный файл, затем rename. Если
    // процесс оборвётся (разряд батареи, нехватка места) — оригинал не пострадает
    private fun saveCurrent(): Boolean {
        val file = currentTable ?: return false
        val tmp = File(file.parentFile, file.name + ".tmp")
        return try {
            val sb = StringBuilder()
            if (currentSection.isNotBlank() || currentFloor.isNotBlank()) {
                sb.appendLine(tableMetaLine(currentSection, currentFloor))
            }
            sb.appendLine("#GROUPS")
            groups.sortedBy { it.no }.forEach {
                sb.appendLine("${it.no};${it.name};${if (it.isDynamic) "Д" else "Т"}")
            }
            sb.appendLine("#DEVICES")
            sb.appendLine("№;Тип;Серийный;HEX;№группы;Блок")
            sb.append(
                rows.sortedBy { it.num }.joinToString("\n") { r ->
                    listOf(r.num, r.type, r.prodSerial, r.serial, r.groupNo, r.parentCode)
                        .joinToString(";")
                }
            )
            tmp.writeText(sb.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(sb.toString()) // rename не взял — пишем напрямую
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            tmp.delete()
            Toast.makeText(this, "Ошибка сохранения: ${e.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

        private fun loadTable(file: File) {
        rows.clear()
        groups.clear()
        currentSection = ""
        currentFloor = ""
        try {
            var section = "DEVICES"
            var headerSeen = false // новый формат опознаём по строке-шапке
            file.readLines().forEach { line ->
                val t = line.trim()
                when {
                    t.startsWith("#TABLE") -> {
                        val p = t.split(";")
                        currentSection = p.firstOrNull { it.startsWith("Секция=") }
                            ?.removePrefix("Секция=")?.trim() ?: ""
                        currentFloor = p.firstOrNull { it.startsWith("Этаж=") }
                            ?.removePrefix("Этаж=")?.trim() ?: ""
                        return@forEach
                    }
                    t.startsWith("#GROUPS") -> { section = "GROUPS"; return@forEach }
                    t.startsWith("#DEVICES") -> { section = "DEVICES"; return@forEach }
                    t.isEmpty() -> return@forEach
                }
                if (section == "GROUPS") {
                    val p = t.split(";")
                    if (p.size >= 2) groups.add(
                        GroupDef(
                            no = p[0].trim().toIntOrNull() ?: (groups.size + 1),
                            name = p[1].trim(),
                            isDynamic = p.getOrNull(2)?.trim() == "Д"
                        )
                    )
                    return@forEach
                }
                val p = t.split(";")
                if (p[0].trim() == "№") { headerSeen = true; return@forEach }
                val num = p[0].trim().toIntOrNull() ?: return@forEach
                when {
                    // Новый формат: №;Тип;Серийный;HEX;№группы;Блок
                    headerSeen && p.size >= 5 -> rows.add(
                        DeviceRow(
                            num, p[1].trim(), p[3].trim(),
                            prodSerial = p[2].trim(),
                            groupNo = p[4].trim().toIntOrNull() ?: 0,
                            parentCode = p.getOrNull(5)?.trim() ?: ""
                        )
                    )
                    // Старая раскладка: №;Этаж;Квартира;Группа;Тип;Серийный
                    p.size >= 6 -> rows.add(
                        DeviceRow(num, p[4].trim(), p[5].trim(),
                            legacyGroupName = p[3].trim())
                    )
                    // Старый devices: №;Тип;HEX[;подпись]
                    p.size >= 3 -> rows.add(
                        DeviceRow(num, p[1].trim(), p[2].trim(),
                            label = p.getOrNull(3)?.trim() ?: "")
                    )
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Ошибка чтения: ${e.message}", Toast.LENGTH_LONG).show()
        }
        rows.sortBy { it.num }
        groups.sortBy { it.no }
        currentTable = file
        enableScanButton()
        val occupied = rows.count { it.serial.isNotBlank() || it.parentCode.isNotBlank() }
        Toast.makeText(
            this,
            "Открыт ППК/КС «${file.nameWithoutExtension}»: слотов ${rows.size}, занято $occupied",
            Toast.LENGTH_SHORT
        ).show()
    }

    // ---------- редактирование, удаление, перенос ----------

    private fun confirmDelete(message: String, onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Удаление")
            .setMessage(message)
            .setPositiveButton("Удалить") { _, _ -> onYes() }
            .setNegativeButton("Отмена", null)
            .show()
    }
    

    // Меню для ЖК/Дома: переименовать / экспорт zip / импорт / удалить
    private fun showFolderMenu(folder: File) {
        val items = arrayOf(
            "✏ Переименовать",
            "📤 Экспорт ЖК (zip, выбор ППК/КС)",
            "📥 Импорт ППК/КС (JSON или zip)",
            "🗑 Удалить ЖК/Дом"
        )
        AlertDialog.Builder(this)
            .setTitle("ЖК/Дом «${folder.name}»")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> renameFolder(folder)
                    1 -> exportFolderZip(folder)
                    2 -> importInto(folder)
                    3 -> deleteFolder(folder)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // Меню для ППК/КС: переименовать / переместить / печать / Wi-Fi / экспорты / обновить HEX / удалить
    private fun showTableMenu(folder: File, table: File) {
        // P0-02: меню может быть открыто для таблицы, отличной от текущей
        // (из списка ЖК/Домов). Счётчик и все действия ниже работают с
        // rows/currentTable — сначала переключаемся на выбранную таблицу
        if (currentTable !== table) loadTable(table)

        // Теперь считаем строки без HEX уже по загруженной таблице
        val noHex = rows.count { it.serial.isBlank() }

        // Пары: подпись пункта -> действие
        val menu = mutableListOf<Pair<String, () -> Unit>>(
            "✏ Переименовать" to { renameTable(folder, table) },
            "📦 Переместить в другой ЖК/Дом" to { moveTable(folder, table) },
            "🖨 Печать на принтер (через буфер)" to { printTableToBuffer(table) },
            "📶 Подключиться по Wi-Fi (залить УСО)" to {
                try {
                    startActivity(Intent(this, com.example.devicescanner.ui.WifiConnectActivity::class.java))
                } catch (e: Exception) {
                    try {
                        java.io.File(getExternalFilesDir(null), "crash_log.txt")
                            .appendText("${java.util.Date()}: ${e.stackTraceToString()}\n\n")
                    } catch (_: Exception) {}
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            },
            "📤 Экспорт в Excel (для загрузки в ППК)" to { exportToExcel(table) },
            "📤 Экспорт для передачи (JSON)" to { exportTableJson(folder, table) }
        )
        if (noHex > 0) {
            menu.add("🔄 Обновить HEX ($noHex)" to { refreshMissingHex() })
        }
        menu.add("🧹 Очистить слот" to { promptClearSlot() })
        menu.add("🗑 Удалить ППК/КС" to { deleteTable(folder, table) })
        menu.add("🧾 Лог ошибок" to { showCrashLog() })

        AlertDialog.Builder(this)
            .setTitle("ППК/КС «${table.nameWithoutExtension}»")
            .setItems(menu.map { it.first }.toTypedArray()) { _, which ->
                menu[which].second()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun renameFolder(folder: File) {
        askName(
            "Переименовать ЖК/Дом",
            "Новое название",
            prefill = folder.name
        ) { name ->
            val clean = sanitizeName(name)
            if (clean == folder.name) {
                showFolderList()
                return@askName
            }
            val target = File(filesRoot(), clean)
            if (target.exists()) {
                Toast.makeText(this, "ЖК/Дом «$clean» уже есть", Toast.LENGTH_SHORT).show()
                showFolderList()
            } else if (folder.renameTo(target)) {
                if (currentFolder == folder) currentFolder = target
                currentTable?.let { t ->
                    if (t.parentFile == folder) currentTable = File(target, t.name)
                }
                Toast.makeText(this, "Переименовано в «$clean»", Toast.LENGTH_SHORT).show()
                showFolderList()
            } else {
                Toast.makeText(this, "Не удалось переименовать", Toast.LENGTH_LONG).show()
                showFolderList()
            }
        }
    }

    private fun renameTable(folder: File, table: File) {
        askName(
            "Переименовать ППК/КС",
            "Новое название",
            prefill = table.nameWithoutExtension
        ) { name ->
            val clean = sanitizeName(name)
            if (clean == table.nameWithoutExtension) {
                showTableList(folder)
                return@askName
            }
            val target = File(folder, "$clean.csv")
            if (target.exists()) {
                Toast.makeText(this, "ППК/КС «$clean» уже есть", Toast.LENGTH_SHORT).show()
                showTableList(folder)
            } else if (table.renameTo(target)) {
                if (currentTable == table) currentTable = target
                Toast.makeText(this, "Переименовано в «$clean»", Toast.LENGTH_SHORT).show()
                showTableList(folder)
            } else {
                Toast.makeText(this, "Не удалось переименовать", Toast.LENGTH_LONG).show()
                showTableList(folder)
            }
        }
    }

    private fun deleteFolder(folder: File) {
        val tables = tablesIn(folder)
        val extra = if (tables.isNotEmpty())
            "\n\nВнутри ${tables.size} ППК/КС — они будут удалены вместе с ЖК/Дом."
        else ""
        confirmDelete(
            "Удалить ЖК/Дом «${folder.name}»?$extra"
        ) {
            if (currentTable?.parentFile == folder) {
                currentTable = null
                rows.clear()
                currentSection = ""
                currentFloor = ""
                scanButton.isEnabled = false
            }
            if (currentFolder == folder) currentFolder = null
            if (folder.deleteRecursively()) {
                Toast.makeText(this, "ЖК/Дом «${folder.name}» удалён", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Не удалось удалить", Toast.LENGTH_LONG).show()
            }
            showFolderList()
        }
    }

    private fun deleteTable(folder: File, table: File) {
        confirmDelete(
            "Удалить ППК/КС «${table.nameWithoutExtension}»?\nЗаписей внутри: ${countRows(table)}"
        ) {
            if (currentTable == table) {
                currentTable = null
                rows.clear()
                currentSection = ""
                currentFloor = ""
                scanButton.isEnabled = false
            }
            if (table.delete()) {
                Toast.makeText(this, "ППК/КС удалена", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Не удалось удалить", Toast.LENGTH_LONG).show()
            }
            showTableList(folder)
        }
    }

    private fun moveTable(folder: File, table: File) {
        val others = allFolders().filter { it.absolutePath != folder.absolutePath }
        if (others.isEmpty()) {
            Toast.makeText(this, "Нет других ЖК/Дом для переноса", Toast.LENGTH_LONG).show()
            return
        }
        val names = others.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Куда переместить «${table.nameWithoutExtension}»?")
            .setItems(names) { _, which ->
                val target = others[which]
                val dest = File(target, table.name)
                if (dest.exists()) {
                    Toast.makeText(
                        this,
                        "В ЖК/Доме «${target.name}» уже есть ППК/КС с таким названием",
                        Toast.LENGTH_LONG
                    ).show()
                } else if (table.renameTo(dest)) {
                    if (currentTable == table) currentTable = dest
                    Toast.makeText(
                        this,
                        "Перемещено в ЖК/Дом «${target.name}»",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(this, "Не удалось переместить", Toast.LENGTH_LONG).show()
                }
                showTableList(folder)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
        // Лог крашей: читаем и показываем текстом, чтобы не зависеть
    // от доступа проводника к папкам приложения
    private fun showCrashLog() {
        val f = File(filesRoot(), "crash_log.txt")
        if (!f.exists()) {
            Toast.makeText(this, "Лог пуст — падений не зафиксировано", Toast.LENGTH_LONG).show()
            return
        }
        val text = try {
            f.readText().takeLast(6000)
        } catch (e: Exception) {
            "Не удалось прочитать лог: ${e.message}"
        }
        AlertDialog.Builder(this)
            .setTitle("crash_log.txt (последние записи)")
            .setMessage(text)
            .setPositiveButton("Закрыть", null)
            .show()
    }


   // ---------- экспорт в Excel ----------

    private data class ExportRow(
        val num: Int, val name: String, val groupNo: Int, val hex: String
    )

    private fun xmlEsc(s: String) = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    // Номер колонки 0-based в буквенный вид: 0 -> A, 25 -> Z, 26 -> AA
    private fun colLetter(index: Int): String {
        var n = index
        val sb = StringBuilder()
        while (n >= 0) {
            sb.insert(0, ('A' + n % 26))
            n = n / 26 - 1
        }
        return sb.toString()
    }

    private fun writeXlsx(out: File, data: List<ExportRow>) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { zip ->
            fun put(path: String, content: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            put("[Content_Types].xml", """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                <Default Extension="xml" ContentType="application/xml"/>
                <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                </Types>
            """.trimIndent())

            put("_rels/.rels", """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>
            """.trimIndent())

            put("xl/workbook.xml", """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                <sheets><sheet name="${xmlEsc("Данные")}" sheetId="1" r:id="rId1"/></sheets>
                </workbook>
            """.trimIndent())

            put("xl/_rels/workbook.xml.rels", """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                </Relationships>
            """.trimIndent())

            val sb = StringBuilder()
            sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
            fun row(r: Int, values: List<Pair<Any, Boolean>>) {
                sb.append("<row r=\"$r\">")
                values.forEachIndexed { i, (v, numeric) ->
                    val ref = "${colLetter(i)}$r"
                    if (numeric) sb.append("<c r=\"$ref\"><v>$v</v></c>")
                    else sb.append("<c r=\"$ref\" t=\"inlineStr\"><is><t>${xmlEsc(v.toString())}</t></is></c>")
                }
                sb.append("</row>")
            }
            row(1, listOf("№" to false, "Название" to false, "Группа" to false, "HEX" to false))
            data.sortedBy { it.num }.forEachIndexed { idx, r ->
                row(idx + 2, listOf(r.num to true, r.name to false, r.groupNo to true, r.hex to false))
            }
            sb.append("</sheetData></worksheet>")
            put("xl/worksheets/sheet1.xml", sb.toString())
        }
    }

        // Экспорт одной ППК/КС в Excel (для загрузки в ППК)
    private fun exportToExcel(table: File) {
        val groupNames = mutableMapOf<Int, String>()
        val data = mutableListOf<ExportRow>()
        var truncated = 0
        try {
            var section = "DEVICES"
            var headerSeen = false
            table.readLines().forEach { line ->
                val t = line.trim()
                when {
                    t.startsWith("#TABLE") -> return@forEach
                    t.startsWith("#GROUPS") -> { section = "GROUPS"; return@forEach }
                    t.startsWith("#DEVICES") -> { section = "DEVICES"; return@forEach }
                    t.isEmpty() -> return@forEach
                }
                if (section == "GROUPS") {
                    val p = t.split(";")
                    if (p.size >= 2) p[0].trim().toIntOrNull()?.let { groupNames[it] = p[1].trim() }
                    return@forEach
                }
                val p = t.split(";")
                if (p[0].trim() == "№") { headerSeen = true; return@forEach }
                val num = p[0].trim().toIntOrNull() ?: return@forEach
                val type: String
                val hex: String
                val groupNo: Int
                when {
                    headerSeen && p.size >= 5 -> {
                        type = p[1].trim()
                        hex = p[3].trim()
                        groupNo = p[4].trim().toIntOrNull() ?: 0
                    }
                    p.size >= 6 -> {
                        type = p[4].trim()
                        hex = p[5].trim()
                        groupNo = 0
                    }
                    p.size >= 3 -> {
                        type = p[1].trim()
                        hex = p[2].trim()
                        groupNo = 0
                    }
                    else -> return@forEach
                }
                if (hex.isEmpty()) return@forEach
                val groupName = groupNames[groupNo] ?: ""
                val name = buildString {
                    append(num)
                    if (type.isNotEmpty()) append(type)
                    if (groupName.isNotEmpty()) append(groupName)
                }
                    .replace(" ", "")
                    .replace("-", "")
                if (name.length > 16) truncated++
                data.add(ExportRow(num, name.take(16), if (groupNo > 0) groupNo else 0, hex))
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Ошибка чтения: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        if (data.isEmpty()) {
            Toast.makeText(this, "ППК/КС пуста — экспортировать нечего", Toast.LENGTH_SHORT).show()
            return
        }
        if (truncated > 0) {
            Toast.makeText(this, "$truncated названий длиннее 16 символов — обрезаны", Toast.LENGTH_LONG).show()
        }

        val ctx = this
        exportExecutor.execute {
            try {
                val exportDir = File(filesRoot(), "export").apply { mkdirs() }
                val out = File(exportDir, "${table.nameWithoutExtension}.xlsx")
                writeXlsx(out, data)

                runOnUiThread {
                    if (out.exists() && out.length() > 0L) {
                        shareFile(
                            out,
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                            "Отправить ППК/КС"
                        )
                    } else {
                        Toast.makeText(
                            ctx,
                            "Файл не создан или пуст: ${out.absolutePath}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (t: Throwable) {
                android.util.Log.e("ExportExcel", "Сбой экспорта ${table.name}", t)
                runOnUiThread {
                    Toast.makeText(
                        ctx,
                        "Сбой: ${t.javaClass.simpleName}: ${t.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // Очистка слота из таблицы
    private fun promptClearSlot() {
        val input = android.widget.EditText(this).apply {
            hint = "Номер слота"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Очистить слот")
            .setMessage("Тип, серийник и HEX будут стёрты, название вернётся к виду «№слота + тип + группа»")
            .setView(input)
            .setPositiveButton("Очистить") { _, _ ->
                val num = input.text.toString().trim().toIntOrNull()
                if (num == null || num < 1) {
                    Toast.makeText(this, "Некорректный номер слота", Toast.LENGTH_SHORT).show()
                } else {
                    clearSlot(num)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun clearSlot(num: Int) {
        val row = rows.firstOrNull { it.num == num } ?: run {
            Toast.makeText(this, "Слот $num пуст — очищать нечего", Toast.LENGTH_SHORT).show()
            return
        }
        if (row.prodSerial.isBlank() && row.serial.isBlank()) {
            Toast.makeText(this, "Слот $num уже чистый", Toast.LENGTH_SHORT).show()
            return
        }
        rows[rows.indexOf(row)] = row.copy(
            type = "",
            prodSerial = "",
            serial = ""
        )
        if (currentTable != null) saveCurrent()
        showTable()   // перерисовка открытой таблицы
        Toast.makeText(this, "Слот $num очищен", Toast.LENGTH_SHORT).show()
    }

   // ---------- экспорт JSON (для передачи на другое устройство) ----------

    // Сериализация одной ППК/КС в JSON. Формат v2: CSV кладётся целиком,
    // включая #GROUPS, #DEVICES и шапку колонок — при импорте на другом
    // устройстве содержимое восстанавливается байт в байт.
    //
    // P1 ревью 21.12: ОБА экспорта (одиночный и ZIP) обязаны писать ОДНУ
    // версию — 2. Раньше ZIP помечался версией 1, а старый импортёр для
    // версии 1 ищет ключ "rows", не находил его и создавал ПУСТУЮ таблицу,
    // засчитывая импорт как успешный. Теперь версия 1 в файлах не появится:
    // если старое приложение попытается импортировать такой файл, оно
    // откажет с понятной ошибкой, а не молча создаст пустышку.
    private fun tableJson(table: File): JSONObject {
        val obj = JSONObject()
        obj.put("name", table.nameWithoutExtension)
        val (sec, fl) = tableMeta(table)
        if (sec.isNotBlank()) obj.put("section", sec)
        if (fl.isNotBlank()) obj.put("floor", fl)
        obj.put("csv", table.readText())
        return obj
    }

    // Экспорт одной ППК/КС в JSON для передачи на другое устройство
    private fun exportTableJson(folder: File, table: File) {
        exportExecutor.execute {
            try {
                val root = JSONObject()
                root.put("app", "DeviceScanner")
                root.put("version", 2)   // версия ЕДИНАЯ для всех экспортов — см. tableJson
                root.put("jk", folder.name)
                root.put("table", tableJson(table))
                val exportDir = File(filesRoot(), "export").apply { mkdirs() }
                val out = File(exportDir, "${sanitizeName(table.nameWithoutExtension)}.json")
                out.writeText(root.toString(2))
                runOnUiThread {
                    shareFile(out, "application/json", "Отправить ППК/КС «${table.nameWithoutExtension}»")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Ошибка экспорта: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // Экспорт ЖК: пользователь выбирает ППК/КС, на выходе zip с JSON-файлами.
    // Раньше здесь стояло version 1 при том же содержимом — именно это
    // уводило старый импортёр в ветку "rows" с пустой таблицей (P1 ревью).
    private fun exportFolderZip(folder: File) {
        val tables = tablesIn(folder)
        if (tables.isEmpty()) {
            Toast.makeText(this, "В ЖК/Доме нет ППК/КС — экспортировать нечего", Toast.LENGTH_SHORT).show()
            return
        }
        val names = tables.map { it.nameWithoutExtension }.toTypedArray()
        val checked = BooleanArray(names.size) { true }
        AlertDialog.Builder(this)
            .setTitle("Выберите ППК/КС для экспорта")
            .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Экспорт") { _, _ ->
                val selected = tables.filterIndexed { i, _ -> checked[i] }
                if (selected.isEmpty()) {
                    Toast.makeText(this, "Ничего не выбрано", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                exportExecutor.execute {
                    try {
                        val exportDir = File(filesRoot(), "export").apply { mkdirs() }
                        val out = File(exportDir, "${sanitizeName(folder.name)}.zip")
                        ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { zip ->
                            selected.forEach { t ->
                                val obj = JSONObject()
                                obj.put("app", "DeviceScanner")
                                obj.put("version", 2)   // было 1 — источник пустых таблиц у старого импортёра
                                obj.put("jk", folder.name)
                                obj.put("table", tableJson(t))
                                zip.putNextEntry(ZipEntry("${sanitizeName(t.nameWithoutExtension)}.json"))
                                zip.write(obj.toString(2).toByteArray(Charsets.UTF_8))
                                zip.closeEntry()
                            }
                        }
                        runOnUiThread {
                            shareFile(out, "application/zip", "Отправить ЖК «${folder.name}»")
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            Toast.makeText(this, "Ошибка экспорта: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ---------- общий доступ к файлам ----------

    // Отправка файла через системное меню «Поделиться» (мессенджер, почта и т.д.)
    private fun shareFile(file: File, mime: String, title: String) {
        try {
            val uri = FileProvider.getUriForFile(
                this, "$packageName.fileprovider", file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, title))
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Не удалось открыть файл для отправки: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // ---------- импорт (JSON, zip с JSON, одиночный csv) ----------

    // Импорт с корневого экрана. Отдельный выбор файлов не требует текущего ЖК.
    private fun chooseSites() {
        try {
            // Мессенджеры и файловые менеджеры часто дают ZIP общий MIME-тип.
            sitePicker.launch(arrayOf("*/*"))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "Не удалось открыть приложение «Файлы».", Toast.LENGTH_LONG).show()
        }
    }

    private fun <T> siteTask(title: String, work: () -> T, done: (T) -> Unit) {
        siteDialog = AlertDialog.Builder(this).setTitle(title)
            .setView(android.widget.ProgressBar(this).apply {
                setPadding(px(24), px(18), px(24), px(26))
            }).setCancelable(false).show()
        exportExecutor.execute {
            val result = runCatching { work() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                siteDialog?.dismiss()
                siteDialog = null
                result.fold(onSuccess = done, onFailure = {
                    showFolderList()
                    siteDialog = AlertDialog.Builder(this).setTitle("Не удалось завершить импорт")
                        .setMessage("Проверьте доступ к файлам и свободное место. Существующие таблицы не перезаписываются.")
                        .setPositiveButton("Закрыть", null).show()
                })
            }
        }
    }

    private fun previewSites(uris: List<Uri>) {
        val importer = SiteArchiveImport(filesRoot(), cacheDir, MAX_FOLDERS, MAX_TABLES, MAX_ROWS, serviceDirs)
        siteTask("Проверяю файлы (${uris.size})…", {
            val sources = uris.mapIndexed { i, uri ->
                val label = runCatching {
                    val column = android.provider.OpenableColumns.DISPLAY_NAME
                    contentResolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Архив ${i + 1}.zip"
                SiteArchiveImport.Source(label) {
                    contentResolver.openInputStream(uri) ?: throw java.io.IOException()
                }
            }
            importer.prepare(sources)
        }) { plan ->
            val dialog = AlertDialog.Builder(this).setTitle("Импорт ЖК")
                .setMessage(plan.summary())
            if (plan.tables.isEmpty()) {
                dialog.setPositiveButton("Закрыть", null)
            } else {
                dialog.setNegativeButton("Отмена", null)
                dialog.setPositiveButton("Добавить") { _, _ ->
                    siteTask("Добавляю ЖК…", { importer.save(plan) }) { result ->
                        showFolderList()
                        listScroll.scrollTo(0, 0)
                        val message = buildString {
                            append("Создано ЖК: ${result.created}\nДобавлено ППК/КС: ${result.imported}")
                            val skipped = plan.duplicates + plan.limited + result.skipped
                            if (skipped > 0) append("\nПропущено: $skipped")
                            if (plan.errors > 0) append("\nОшибок чтения: ${plan.errors}")
                            if (result.failed > 0) append("\nНе удалось сохранить: ${result.failed}. Проверьте свободное место.")
                        }
                        siteDialog = AlertDialog.Builder(this).setTitle("Результат импорта")
                            .setMessage(message).setPositiveButton("К списку ЖК", null).show()
                    }
                }
            }
            val preview = dialog.create()
            preview.setOnDismissListener { if (siteDialog === preview) siteDialog = null }
            siteDialog = preview
            preview.show()
        }
    }

    // Выбор файла для импорта в указанный ЖК/Дом
    private fun importInto(folder: File) {
        importTarget = folder
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(
            Intent.createChooser(intent, "Выберите файл (JSON, zip или csv)"),
            IMPORT_REQUEST_CODE
        )
    }
    // === Применение записей АМР со слиянием ===
// Слот с плановой строкой (без HEX): запись АМР вписывается в строку НА МЕСТЕ —
// группа (groupNo), подписи и прочие атрибуты сохраняются.
// Слот с реальным УСО (HEX не пустой) не трогаем.
private fun applyAmrRecords(payload: String) {
        for (line in payload.split("\n")) {
            if (line.isBlank()) continue
            val p = line.split(";", limit = 5)
            if (p.size < 3) continue
            val slot = p[0].trim().toIntOrNull() ?: continue
            val hex = p[1].trim()
            val title = p[2].trim()
            val parentCode = p.getOrElse(3) { "" }.trim()
            val baseSn = p.getOrElse(4) { "" }.trim()

            val idx = rows.indexOfFirst { it.num == slot }
            if (idx < 0) {
                rows.add(DeviceRow(num = slot, type = title, serial = hex,
                                   label = title, parentCode = parentCode,
                                   prodSerial = baseSn))
                continue
            }
            val existing = rows[idx]
            // Не трогаем занятое: реальное УСО (есть HEX) или офлайн-привязка
            // любого типа (есть метка) — поверх них АМР-часть не кладётся
            if (existing.serial.isNotBlank() || existing.parentCode.isNotBlank()) continue
            rows[idx] = existing.copy(type = title, serial = hex,
                                      parentCode = parentCode,
                                      prodSerial = baseSn.ifBlank { existing.prodSerial })
        }
        rows.sortBy { it.num }
    }



  // Приём результата: и мастер привязки АМР-4, и выбор файла для импорта.
    // Функция одна, потому что в активности может быть только один onActivityResult
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        // ===== Составные УСО (АМР-4): приём результата мастера =====
if (requestCode == REQ_AMR) {
    if (resultCode == RESULT_OK && data != null) {
        val payload = data.getStringExtra(AmrBindActivity.RESULT_RECORDS).orEmpty()
        applyAmrRecords(payload)

        if (currentTable != null) {
            saveCurrent()
            Toast.makeText(
                this,
                "Записано в «${currentTable!!.nameWithoutExtension}»",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(this, "Записано. Выберите ППК/КС", Toast.LENGTH_LONG).show()
            showFolderList()
        }

        // Наклейка блока: ровно одна, по базовому АМР (обязательная часть).
        // Части наклеек не имеют — у блока одна наклейка с QR базового HEX
        val base = amrBaseHex
        amrBaseHex = null
        val baseRow = rows.firstOrNull { it.serial.equals(base, ignoreCase = true) }
        if (baseRow != null && NiimbotPrinter.get().connected) {
            printAutomated(baseRow.num, baseRow.type, baseRow.serial, baseRow.label)
        }
    }
    resumeScanning()   // и после успешной привязки, и после отмены мастера
    return             // до логики импорта не доходим
}

        // ===== Импорт файлов =====
        if (requestCode != IMPORT_REQUEST_CODE || resultCode != RESULT_OK) {
            importTarget = null
            return
        }
        val uri = data?.data
        val folder = importTarget
        importTarget = null
        if (uri == null || folder == null) return
        exportExecutor.execute {
            var imported = 0
            var skipped = 0
            var error: String? = null
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    val bytes = input.readBytes()
                    val text = String(bytes, Charsets.UTF_8)
                    val isZip = bytes.size >= 2 &&
                            bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
                    val isJson = text.trimStart().startsWith("{")
                    when {
                        isJson -> {
                            val res = importJsonText(folder, text)
                            imported = res.first
                            skipped = res.second
                        }
                        isZip -> {
                            val bais = java.io.ByteArrayInputStream(bytes)
                            ZipInputStream(bais).use { zip ->
                                var entry = zip.nextEntry
                                while (entry != null) {
                                    if (!entry.isDirectory && entry.name.endsWith(".json")) {
                                        val inner = zip.readBytes().toString(Charsets.UTF_8)
                                        val res = importJsonText(folder, inner)
                                        imported += res.first
                                        skipped += res.second
                                    }
                                    entry = zip.nextEntry
                                }
                            }
                        }
                        else -> {
                            // Строгий гейт: CSV-таблица обязана содержать строку
                            // #TABLE или заголовок «№;Тип;...». Всё прочее —
                            // неизвестный формат (PDF, картинки и пр.) — отказ,
                            // никаких сущностей не создаём. Заодно отсекаем
                            // бинарный мусор: при чтении PDF как UTF-8 появляется
                            // много символов замены \uFFFD
                            val looksCsv = text.lines().any {
                                val t = it.trim()
                                t.startsWith("#TABLE") || t.startsWith("№;")
                            }
                            val tooMuchGarbage = text.count { it == '\uFFFD' } > text.length / 4
                            if (!looksCsv || tooMuchGarbage) {
                                error = "Неизвестный формат файла — импорт отменён"
                            } else {
                                val name = displayNameOf(uri)
                                val dest = File(folder, "$name.csv")
                                if (dest.exists()) skipped++
                                else {
                                    dest.writeText(text)
                                    imported++
                                }
                            }
                        }
                    }
                } ?: run { error = "Не удалось открыть файл" }
            } catch (e: Exception) {
                error = e.message ?: "неизвестная ошибка"
            }
            runOnUiThread {
                if (error != null) {
                    Toast.makeText(this, "Ошибка импорта: $error", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(
                        this,
                        "Импортировано: $imported, пропущено (уже есть): $skipped",
                        Toast.LENGTH_LONG
                    ).show()
                    if (currentFolder == folder) showTableList(folder)
                }
            }
        }
    }

    // Имя файла из системного провайдера (без расширения)
    private fun displayNameOf(uri: Uri): String =
        contentResolver.query(uri, null, null, null, null)
            ?.use { c ->
                val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) File(c.getString(idx)).nameWithoutExtension else "Импорт"
            }
            ?: "Импорт"

    // Разбор JSON: формат v2 (ключ "csv" — CSV целиком, ничего не теряется)
    // и старый v1 (массив "rows", для файлов, разосланных до обновления)
    private fun importJsonText(folder: File, text: String): Pair<Int, Int> {
        val root = JSONObject(text)
        var imported = 0
        var skipped = 0

        // Атомарная запись: сначала во временный файл, затем rename
        fun writeFileAtomic(dest: File, content: String) {
            val tmp = File(folder, dest.name + ".tmp")
            tmp.writeText(content)
            if (!tmp.renameTo(dest)) {
                dest.writeText(content)   // rename не взял — пишем напрямую
                tmp.delete()
            }
        }

        val writeTable: (JSONObject) -> Unit = { obj ->
            val name = sanitizeName(obj.optString("name", "Таблица"))
            val dest = File(folder, "$name.csv")
            if (dest.exists()) {
                skipped++
            } else {
                val csv = obj.optString("csv", "")
                if (csv.isNotBlank()) {
                    // v2: содержимое сохранено полностью — пишем как есть
                    val content = if (csv.endsWith("\n")) csv else csv + "\n"
                    writeFileAtomic(dest, content)
                } else {
                    // Старый формат v1: собираем CSV из массивов.
                    // Шапки и группы там утеряны при экспорте — восстановим,
                    // что возможно, loadTable разберёт по косвенным признакам
                    val fmt = obj.optString("format", "devices")
                    val sec = obj.optString("section", "")
                    val fl = obj.optString("floor", "")
                    val sb = StringBuilder()
                    if (sec.isNotBlank() || fl.isNotBlank()) sb.appendLine(tableMetaLine(sec, fl))
                    if (fmt == "layout") sb.appendLine("№;Этаж;Квартира;Группа")
                    val rowsArr = obj.optJSONArray("rows") ?: JSONArray()
                    for (j in 0 until rowsArr.length()) {
                        val arr = rowsArr.getJSONArray(j)
                        sb.appendLine((0 until arr.length()).joinToString(";") { arr.getString(it) })
                    }
                    writeFileAtomic(dest, sb.toString())
                }
                imported++
            }
        }

        if (root.has("table")) {
            writeTable(root.getJSONObject("table"))
        } else if (root.has("tables")) {
            val arr = root.getJSONArray("tables")
            for (i in 0 until arr.length()) writeTable(arr.getJSONObject(i))
        } else {
            throw IllegalArgumentException("В файле нет таблицы или массива tables")
        }
        return imported to skipped
    }
    // ---------- экран списков ----------

    private fun buildListContainer() {
        val root = findViewById<ViewGroup>(android.R.id.content)
        val scroll = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            clipToPadding = false
            setPadding(0, px(12), 0, px(170))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(content)
        root.addView(scroll)
        scroll.visibility = View.GONE
        listScroll = scroll
        listContent = content

        // Создание кнопки просмотра содержимого
        viewTableButton = Button(this).apply {
            text = ""
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.WHITE)
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.argb(140, 25, 25, 25))
                cornerRadius = px(10).toFloat()
            }
            setPadding(px(12), px(8), px(12), px(8))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.END
                setMargins(0, px(36), px(8), 0) // чуть ниже плашки версии
            }
            setOnClickListener { showTable() }
        }
        root.addView(viewTableButton)
    }

    // Дозаполнение HEX только у текущего ППК/КС:
    // берём исключительно строки с кодом блока АМР (parentCode),
    // на блок — один запрос к сети (по серийнику базы), части считаем локально.
    private fun refreshMissingHex() {
        if (!isOnline()) {
            Toast.makeText(this, "Нет сети. Обновление HEX недоступно", Toast.LENGTH_LONG).show()
            return
        }
        // P0-05: фиксируем таблицу и снимок строк в момент запуска.
        // Пока идёт сеть, пользователь может открыть другую таблицу —
        // применяем результат только к той, с которой начинали,
        // и только если её строки не менялись
        val table = currentTable
        if (table == null) {
            Toast.makeText(this, "Таблица не открыта", Toast.LENGTH_SHORT).show()
            return
        }
        val snapshot = rows.toList()
        val targets = snapshot.filter { it.parentCode.isNotBlank() && it.serial.isBlank() }
        if (targets.isEmpty()) {
            Toast.makeText(this, "Нет строк для обновления", Toast.LENGTH_SHORT).show()
            return
        }
        val groups = targets.groupBy { it.parentCode }
        Toast.makeText(this, "Обновляю HEX: ${targets.size}…", Toast.LENGTH_SHORT).show()
        exportExecutor.execute {
            val updates = mutableListOf<DeviceRow>()
            var failed = 0
            for ((_, groupRows) in groups) {
                // база блока: строка того же блока с производственным серийником
                val baseRow = snapshot.firstOrNull {
                    it.parentCode == groupRows.first().parentCode && it.prodSerial.isNotBlank()
                }
                if (baseRow == null) { failed += groupRows.size; continue }
                val baseHex = try { lookupHex(baseRow) } catch (e: Exception) { null }
                if (baseHex.isNullOrBlank()) { failed += groupRows.size; continue }
                for (row in groupRows) {
                    val hex = if (row.prodSerial.isNotBlank()) baseHex   // сама база
                              else DeviceTypes.AMR4.subDevices
                                  .firstOrNull { it.title == row.type }
                                  ?.let { DeviceTypes.partHex(baseHex, it.offset) }
                    if (hex.isNullOrBlank()) failed++
                    else updates += row.copy(serial = hex)
                }
            }
            runOnUiThread {
                // Применяем только если пользователь так и не ушёл с таблицы
                if (currentTable !== table) {
                    Toast.makeText(
                        this,
                        "Обновление HEX отменено: открыта другая таблица",
                        Toast.LENGTH_LONG
                    ).show()
                    return@runOnUiThread
                }
                if (updates.isNotEmpty()) {
                    for (r in updates) {
                        rows.removeAll { it.num == r.num }
                        rows.add(r)
                    }
                    rows.sortBy { it.num }
                    saveCurrent()
                }
                val msg = buildString {
                    append("Обновлено HEX: ${updates.size}")
                    if (failed > 0) append(", не удалось: $failed")
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }
    private fun isOnline(): Boolean {
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                as android.net.ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    // Получение HEX по производственному серийнику — тот же запрос,
    // что при обычной привязке, только по одной строке
    private fun lookupHex(row: DeviceRow): String? {
        val sn = row.prodSerial
        if (sn.isBlank()) return null
        return try {
            val response = http.newCall(
                Request.Builder().url("https://devices.rubetek.com/sn/$sn").build()
            ).execute()
            val html = response.body?.string().orEmpty()
            response.close()
            "HEX:\\s*([a-fA-F0-9]+)".toRegex()
                .find(Jsoup.parse(html, "https://devices.rubetek.com/sn/$sn").text())
                ?.groupValues?.get(1)
                ?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    // Спрятать основной экран, когда показан список
    private fun hideMainForList() {
        if (scanning) stopScanning()
        previewView.visibility = View.GONE
        logoView.visibility = View.GONE
        overlayBackground.visibility = View.GONE
        scanFrame.visibility = View.GONE
        manualInputButton.visibility = View.GONE
        resultText.visibility = View.GONE
        btnTorch.isVisible = false
        viewTableButton.isVisible = false  // Скрываем кнопку
    }

    // Обновляет кнопку просмотра: текст = название таблицы,
    // видимость = есть ли выбранная ППК/КС
    private fun updateTableButton() {
        if (!::viewTableButton.isInitialized) return
        val t = currentTable
        if (t == null) {
            viewTableButton.visibility = View.GONE
        } else {
            viewTableButton.text = "📋 ${t.nameWithoutExtension}"
            viewTableButton.visibility = View.VISIBLE
        }
    }

    private fun showMainAfterChoice() {
        listScroll.visibility = View.GONE
        logoView.visibility = View.VISIBLE
        resultText.visibility = View.VISIBLE
        resultText.text = "ППК/КС выбрана. Нажмите «Начать сканирование»"
        updateTableButton()
    }

    private fun showFolderList() {
        hideMainForList()
        currentFolder = null

        val folders = allFolders()
        listContent.removeAllViews()

        listContent.addView(sectionHeader("ЖК/Дом (${folders.size} из $MAX_FOLDERS)"))
        listContent.addView(listItemButton("＋ Создать ЖК/Дом") { createFolder() })
        listContent.addView(listItemButton(getString(R.string.import_sites_label)) { chooseSites() }.apply {
            id = R.id.import_sites
        })
        listContent.addView(listItemButton("🖨 Принтер") {
            startActivity(Intent(this, PrinterActivity::class.java))
        })
        listContent.addView(listItemButton("⚙ Настройки печати") {
            PrintSettingsDialog.show(this)
        })
        folders.forEach { f ->
            listContent.addView(
                listItemRow(
                    "${f.name} — ППК/КС: ${tablesIn(f).size} из $MAX_TABLES",
                    onClick = { showTableList(f) },
                    onMenu = { showFolderMenu(f) }
                )
            )
        }
        listScroll.visibility = View.VISIBLE
    }

    private fun showTableList(folder: File, firstLaunch: Boolean = false) {
        hideMainForList()
        currentFolder = folder

        // Кнопка «Назад» добавляется всегда, ДО любых проверок на пустоту
        listContent.removeAllViews()
        listContent.addView(
            listItemButton("← Назад к списку ЖК/Дом") { showFolderList() }
        )

        // Принтер и настройки печати — доступны до создания ППК/КС
        listContent.addView(listItemButton("🖨 Принтер") {
            startActivity(Intent(this, PrinterActivity::class.java))
        })
        listContent.addView(listItemButton("⚙ Настройки печати") {
            PrintSettingsDialog.show(this)
        })

        val tables = tablesIn(folder)
        listContent.addView(
            sectionHeader("ЖК/Дом «${folder.name}»: ППК/КС ${tables.size} из $MAX_TABLES")
        )

        // Существующие таблицы — только если они есть
        tables.forEach { t ->
            val (sec, fl) = tableMeta(t)
            val meta = if (sec.isNotBlank() || fl.isNotBlank()) "секция $sec, этаж $fl — " else ""
            listContent.addView(
                listItemRow(
                    "${t.nameWithoutExtension} — $meta занято слотов: ${countRows(t)} из 250",
                    onClick = {
                        loadTable(t)
                        showMainAfterChoice()
                    },
                    onMenu = { showTableMenu(folder, t) }
                )
            )
        }

        

        // Эти две кнопки — всегда, независимо от наличия ППК/КС
        listContent.addView(
            listItemButton("＋ Создать ППК/КС") {
                createTable(folder) { showTableList(folder) }
            }
        )
        listContent.addView(
            listItemButton("+++ Мастер генерации ППК/КС") {
                val intent = Intent(this, GenerationParamsActivity::class.java)
                intent.putExtra("JK_NAME", folder.name)
                startActivity(intent)
            }
        )

        listScroll.visibility = View.VISIBLE
        updateTableButton()
    }

    // Диалоги — только для создания и переименования
    private fun askName(
        title: String,
        hint: String,
        prefill: String = "",
        onCancel: (() -> Unit)? = null,
        onOk: (String) -> Unit
    ) {
        val input = EditText(this).apply {
            setSingleLine(true)
            this.hint = hint
            if (prefill.isNotEmpty()) setText(prefill)
            setSelection(text.length)
        }
        val container = FrameLayout(this).apply {
            setPadding(px(24), px(12), px(24), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("ОК") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onOk(name)
                else Toast.makeText(this, "Пустое имя", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена") { _, _ -> onCancel?.invoke() }
            .show()
    }

    private fun createFolder() {
        if (allFolders().size >= MAX_FOLDERS) {
            Toast.makeText(this, "Максимум $MAX_FOLDERS ЖК/Дом", Toast.LENGTH_LONG).show()
            return
        }
        askName(
            "Новый ЖК/Дом",
            "Название ЖК/Дом",
            onCancel = { showFolderList() }
        ) { name ->
            val clean = sanitizeName(name)
            val folder = File(filesRoot(), clean)
            if (folder.exists()) {
                Toast.makeText(this, "ЖК/Дом «$clean» уже есть", Toast.LENGTH_SHORT).show()
                showTableList(folder)
            } else {
                folder.mkdirs()
                // Новый дом — сразу обязательное создание первой ППК/КС
                showTableList(folder)
            }
        }
    }

    // Создание ППК/КС: секция и этаж — обязательные параметры,
    // имя предзаполняется как «секция.этаж»
    private fun createTable(folder: File, firstLaunch: Boolean = false, onDone: () -> Unit) {
        if (tablesIn(folder).size >= MAX_TABLES) {
            Toast.makeText(
                this,
                "В ЖК/Доме «${folder.name}» достигнут максимум $MAX_TABLES ППК/КС",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        // Шаг 1: секция и этаж — обязательные параметры
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(12), px(24), 0)
        }
        val sectionInput = EditText(this).apply {
            hint = "Секция (например, 1)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
        }
        val floorInput = EditText(this).apply {
            hint = "Этаж (например, 2)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
        }
        layout.addView(sectionInput)
        layout.addView(floorInput)

        AlertDialog.Builder(this)
            .setTitle("Новая ППК/КС")
            .setMessage("Укажите секцию и этаж — создание без них запрещено")
            .setView(layout)
            .setPositiveButton("Далее", null)
            .setNegativeButton("Отмена") { _, _ ->
                if (firstLaunch) showTableList(folder, firstLaunch = true)
            }
            .create()
            .apply {
                setOnShowListener {
                    getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val section = sectionInput.text.toString().trim()
                        val floor = floorInput.text.toString().trim()
                        if (section.isEmpty() || floor.isEmpty()) {
                            Toast.makeText(
                                this@MainActivity,
                                "Секция и этаж обязательны",
                                Toast.LENGTH_LONG
                            ).show()
                            return@setOnClickListener
                        }
                        dismiss()
                        askName(
                            "Новый ППК/КС",
                            "Название (по умолчанию «$section.$floor»)",
                            prefill = "$section.$floor",
                            onCancel = {
                                if (firstLaunch) showTableList(folder, firstLaunch = true)
                            }
                        ) { name ->
                            val clean = sanitizeName(name)
                            val file = File(folder, "$clean.csv")
                            if (file.exists()) {
                                Toast.makeText(
                                    this@MainActivity,
                                    "ППК/КС «$clean» уже есть",
                                    Toast.LENGTH_SHORT
                                ).show()
                                loadTable(file)
                                showMainAfterChoice()
                            } else {
                                file.createNewFile()
                                rows.clear()
                                currentTable = file
                                currentFolder = folder
                                currentSection = section
                                currentFloor = floor
                                saveCurrent()
                                enableScanButton()
                                Toast.makeText(
                                    this@MainActivity,
                                    "Создан ППК/КС «$clean» (секция $section, этаж $floor)",
                                    Toast.LENGTH_SHORT
                                ).show()
                                onDone()
                            }
                        }
                    }
                }
                show()
            }
    }

    // ---------- жизненный цикл ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Чёрный ящик: любое падение пишем в файл crash_log.txt,
        // чтобы можно было посмотреть причину без Android Studio
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(java.util.Date())
                File(filesRoot(), "crash_log.txt").appendText(
                    "=== $stamp  thread=${t.name}\n" +
                            android.util.Log.getStackTraceString(e) + "\n"
                )
            } catch (_: Exception) {}
            prevHandler?.uncaughtException(t, e)
        }
        setContentView(R.layout.activity_main)
        handlePrintRequest(intent)

        previewView = findViewById(R.id.previewView)
        logoView = findViewById(R.id.logoView)
        scanFrame = findViewById(R.id.scanFrame)
        overlayBackground = findViewById(R.id.overlayBackground)
        manualInputButton = findViewById(R.id.manualInputButton)
        resultText = findViewById(R.id.resultText)
        scanButton = findViewById(R.id.scanButton)
        tableButton = findViewById(R.id.tableButton)
        filesButton = findViewById(R.id.filesButton)
        btnTorch = findViewById(R.id.btnTorch)

        // Фонарик: по умолчанию скрыт, показывается при сканировании
        btnTorch.isVisible = false
        btnTorch.setOnClickListener {
            setTorch(!torchOn)
            btnTorch.alpha = if (torchOn) 1f else 0.4f
        }

        // Расчёт размера квадрата в пикселях (4 см)
        val sidePx = (SCAN_FRAME_SIDE_CM * resources.displayMetrics.xdpi / 2.54f).toInt()

        // Устанавливаем размер квадрата прицела
        val layoutParams = scanFrame.layoutParams as FrameLayout.LayoutParams
        layoutParams.width = sidePx
        layoutParams.height = sidePx
        scanFrame.layoutParams = layoutParams

        tableButton.text = "ППК/КС"
        filesButton.visibility = View.GONE // список теперь на главном экране

        resultText.setOnClickListener {
            resultText.tag?.let { url ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url as String)))
            }
        }

        scanButton.isEnabled = false
        scanButton.setOnClickListener {
            if (scanning) stopScanning() else startScanning()
        }
        manualInputButton.setOnClickListener {
            showManualInputDialog()
        }
        tableButton.setOnClickListener {
            val folder = currentFolder
            if (folder != null) showTableList(folder) else showFolderList()
        }

        buildListContainer()

        showFolderList()
        openJkFromIntent()

        // Восстановление состояния после пересоздания активности
        // (система убила процесс, пока пользователь был в Wi-Fi-подключении)
        savedInstanceState?.let { s ->
            s.getString("curFolder")?.let { p ->
                val f = File(p)
                if (f.exists()) {
                    currentFolder = f
                    showTableList(f)
                }
            }
            s.getString("curTable")?.let { p ->
                val t = File(p)
                if (t.exists()) loadTable(t)
            }
            currentSection = s.getString("curSection") ?: ""
            currentFloor = s.getString("curFloor") ?: ""
        }

        showVersionLabel()
        Updater.check(this)
    }

        override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("curFolder", currentFolder?.absolutePath)
        outState.putString("curTable", currentTable?.absolutePath)
        outState.putString("curSection", currentSection)
        outState.putString("curFloor", currentFloor)
    }


   // Плашка с версией сборки в правом верхнем углу главного экрана.
    // 5 тапов за 2 сек — сброс памяти об обновлении и повторная проверка
    private var versionTapCount = 0
    private var versionTapTime = 0L

    private fun showVersionLabel() {
        val root = findViewById<ViewGroup>(android.R.id.content)
        val versionView = TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME}"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(px(8), px(4), px(8), px(4))
            // Полупрозрачная плашка, чтобы читалась и на светлой камере, и на тёмном фоне
            background = GradientDrawable().apply {
                setColor(Color.argb(90, 0, 0, 0))
                cornerRadius = px(8).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.END
                setMargins(0, px(8), px(8), 0)
            }
            setOnClickListener {
                val now = System.currentTimeMillis()
                if (now - versionTapTime > 2000) versionTapCount = 0
                versionTapTime = now
                versionTapCount++
                if (versionTapCount >= 5) {
                    versionTapCount = 0
                    confirmUpdateReset()
                }
            }
        }
        root.addView(versionView)
    }
    private fun confirmUpdateReset() {
        AlertDialog.Builder(this)
            .setTitle("Сброс памяти обновления")
            .setMessage("Сбросить запись о найденном обновлении и запустить проверку заново?")
            .setPositiveButton("Сбросить") { _, _ ->
                getSharedPreferences("updater", MODE_PRIVATE)
                    .edit()
                    .putInt("lastSeen", 0)
                    .apply()
                Toast.makeText(this, "Память сброшена, проверяю обновление…", Toast.LENGTH_SHORT).show()
                Updater.check(this)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

   
    // После генерации ППК: открываем список ППК/КС созданного ЖК/Дома
    private fun openJkFromIntent() {
        val jk = intent?.getStringExtra("OPEN_JK") ?: return
        val folder = allFolders().firstOrNull { it.name == jk } ?: return
        currentFolder = folder
        showTableList(folder)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePrintRequest(intent)
        setIntent(intent)
        openJkFromIntent()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (pendingScan) {
                    pendingScan = false
                    proceedScan()
                }
            } else {
                pendingScan = false
                Toast.makeText(this, "Нет доступа к камере", Toast.LENGTH_LONG).show()
            }
        }
    }

    // Системная кнопка «Назад» ходит по тем же маршрутам, что и экранные кнопки
    override fun onBackPressed() {
        if (listScroll.visibility == View.VISIBLE) {
            if (currentFolder != null) showFolderList() else finish()
        } else {
            super.onBackPressed()
        }
    }

    // Возврат на экран списков (например, после мастера генерации) —
    // перечитываем содержимое из файловой системы, чтобы показать новые ППК/КС
    override fun onResume() {
        super.onResume()
        if (cameraBound && scanning) startAutoFocusLoop()   // ← добавь
        if (::listScroll.isInitialized && listScroll.visibility == View.VISIBLE) {
            val folder = currentFolder
            if (folder != null && folder.exists()) showTableList(folder)
            else if (allFolders().isNotEmpty()) showFolderList()
        }
    }

    // При уходе в фон гасим фонарик, чтобы не жёг батарею и не светил в карман
    override fun onPause() {
        stopAutoFocusLoop()
        super.onPause()
        setTorch(false)
        if (::btnTorch.isInitialized) btnTorch.alpha = 0.4f
    }

    // ---------- камера и подсветка ----------

    private fun bindCamera() {
        if (cameraBound) return
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(Size(1920, 1080))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setTargetRotation(previewView.display.rotation)
                    it.setAnalyzer(analyzerExecutor) { proxy ->
                        if (!scanning) {
                            proxy.close()
                            return@setAnalyzer
                        }
                        val mediaImage = proxy.image
                        if (mediaImage != null) {
                            val input = InputImage.fromMediaImage(
                                mediaImage,
                                proxy.imageInfo.rotationDegrees
                            )
                            val imgW = mediaImage.width
                            val imgH = mediaImage.height
                            val rotation = proxy.imageInfo.rotationDegrees
                            scanner.process(input)
                                .addOnSuccessListener { barcodes ->
                                    val bc = barcodes.firstOrNull()
                                    val value = bc?.rawValue
                                    if (value != null && scanning && value != lastScanned &&
                                        isInsideFrame(bc.boundingBox, imgW, imgH, rotation)
                                    ) {
                                        scanning = false
                                        lastScanned = value
                                        runOnUiThread { onCodeScanned(value) }
                                    }
                                }
                                .addOnCompleteListener { proxy.close() }
                        } else {
                            proxy.close()
                        }
                    }
                }

            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis
            )
            cameraBound = true
            startAutoFocusLoop()
        }, ContextCompat.getMainExecutor(this))
    }
    private fun startAutoFocusLoop() {
        autoFocusHandler.removeCallbacks(autoFocusRunnable)   // ← добавь первой строкой
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f)
            .createPoint(0.5f, 0.42f)   // чуть выше центра — там обычно рамка наведения
        val action = FocusMeteringAction.Builder(point)
            .addPoint(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(2, TimeUnit.SECONDS)
            .build()
        camera?.cameraControl?.startFocusAndMetering(action)
        autoFocusHandler.postDelayed(autoFocusRunnable, 2000)
    }

    private fun stopAutoFocusLoop() {
        autoFocusHandler.removeCallbacks(autoFocusRunnable)
    }

    private fun setTorch(on: Boolean) {
        torchOn = on
        camera?.cameraControl?.enableTorch(on)
    }

    private fun isFlashAvailable(): Boolean {
        return try {
            val cm = getSystemService(CAMERA_SERVICE) as CameraManager
            cm.cameraIdList.any { id ->
                cm.getCameraCharacteristics(id)
                    .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (e: Exception) {
            false
        }
    }

    // Проверка: попадает ли распознанный штрихкод в рамку прицела.
    // Рамка — центральный квадрат на экране; переводим его в координаты
    // кадра анализатора с учётом поворота камеры
    private fun isInsideFrame(bb: Rect?, imgW: Int, imgH: Int, rotation: Int): Boolean {
        if (bb == null || imgW <= 0 || imgH <= 0) return false

        val vw = previewView.width
        val vh = previewView.height
        if (vw <= 0 || vh <= 0) return false

        // Размер рамки прицела в пикселях (задаётся в onCreate как 4 см)
        val frameW = scanFrame.layoutParams?.width ?: return false
        val frameH = scanFrame.layoutParams?.height ?: return false

        // Доли экрана, занимаемые рамкой
        val fwFrac = frameW.toFloat() / vw
        val fhFrac = frameH.toFloat() / vh

        // Кадр анализатора повёрнут относительно экрана: при повороте на 90/270
        // вертикальная и горизонтальная доли меняются местами
        val (fracX, fracY) = if (rotation == 90 || rotation == 270) fhFrac to fwFrac else fwFrac to fhFrac

        // Границы рамки в координатах кадра (центрирована)
        val fw = fracX * imgW
        val fh = fracY * imgH
        val left = (imgW - fw) / 2f
        val top = (imgH - fh) / 2f

        return bb.left >= left && bb.right <= left + fw &&
                bb.top >= top && bb.bottom <= top + fh
    }

    // ---------- управление сканированием ----------

    private fun enableScanButton() {
        scanButton.isEnabled = true
        scanButton.text = "Начать сканирование УСО"
    }

    private fun startScanning() {
        if (currentTable == null) {
            showFolderList()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingScan = true
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_REQUEST_CODE)
            return
        }
        proceedScan()
    }

    private fun proceedScan() {
        bindCamera()
        startAutoFocusLoop()   // ← добавь этой строкой сразу после bindCamera()
        scanning = true
        lastScanned = null
        listScroll.visibility = View.GONE

        previewView.visibility = View.VISIBLE
        logoView.visibility = View.GONE
        overlayBackground.visibility = View.VISIBLE
        scanFrame.visibility = View.VISIBLE
        // «Вырез» под прицел: считаем после того, как рамка уляжется на экран
        scanFrame.post {
            (overlayBackground as ScanOverlayView).setHole(
                scanFrame.x,
                scanFrame.y,
                scanFrame.x + scanFrame.width,
                scanFrame.y + scanFrame.height
            )
        }
        manualInputButton.visibility = View.VISIBLE
        resultText.visibility = View.VISIBLE

        btnTorch.isVisible = isFlashAvailable()
        btnTorch.alpha = 0.4f
        torchOn = false

        resultText.text = "Наведите камеру на QR-код устройства"
        scanButton.text = "Остановить сканирование"
        updateTableButton()
    }

    private fun stopScanning() {
        scanning = false
        setTorch(false)
        listScroll.visibility = View.GONE

        previewView.visibility = View.GONE
        logoView.visibility = View.VISIBLE
        overlayBackground.visibility = View.GONE
        scanFrame.visibility = View.GONE
        manualInputButton.visibility = View.GONE
        resultText.visibility = View.VISIBLE
        btnTorch.isVisible = false

        scanButton.text = "Начать сканирование УСО"
        resultText.text = "Сканирование остановлено"
    }

    private fun resumeScanning() {
        scanning = true
        lastScanned = null
        listScroll.visibility = View.GONE

        previewView.visibility = View.VISIBLE
        logoView.visibility = View.GONE
        overlayBackground.visibility = View.VISIBLE
        scanFrame.visibility = View.VISIBLE
        // «Вырез» под прицел: считаем после того, как рамка уляжется на экран
        scanFrame.post {
            (overlayBackground as ScanOverlayView).setHole(
                scanFrame.x,
                scanFrame.y,
                scanFrame.x + scanFrame.width,
                scanFrame.y + scanFrame.height
            )
        }
        manualInputButton.visibility = View.VISIBLE
        resultText.visibility = View.VISIBLE

        btnTorch.isVisible = isFlashAvailable()

        resultText.text = "Наведите камеру на следующий QR-код"
        scanButton.text = "Остановить сканирование"
        updateTableButton()
    }

    // Единая точка входа: и скан камеры, и ручной ввод.
    // Из QR-ссылки devices.rubetek.com/sn/110129… берём сам серийник,
    // определяем тип локально, затем тянем HEX с сайта
    private fun onCodeScanned(value: String) {
        val raw = value.trim()
        val sn = if (raw.startsWith("http")) raw.substringAfterLast("/").trim() else raw
        val url = if (raw.startsWith("http")) raw else "https://devices.rubetek.com/sn/$sn"
        val localType = DeviceTypes.identify(sn)
        if (localType != null) {
            resultText.text = "Тип: $localType (локально)\nПолучаю HEX с сайта…"
        } else {
            resultText.text = "Тип не опознан локально.\nЗагрузка данных с сайта…"
        }
        loadPage(url, localType, sn)
    }

    // Ручной ввод серийного номера (последние 16 символов)
    private fun showManualInputDialog() {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            hint = "Введите 16 символов (серийный номер)"
            setSingleLine(true)
        }
        val container = FrameLayout(this).apply {
            setPadding(px(24), px(12), px(24), 0)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle("Ручной ввод серийного номера")
            .setMessage("Введите последние 16 символов серийного номера устройства.")
            .setView(container)
            .setPositiveButton("Подтвердить") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.length != 16) {
                    Toast.makeText(this, "Нужно ровно 16 символов", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                onCodeScanned(raw)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // Скачивание и разбор страницы — выполняется в фоновом потоке.
    // Если сеть недоступна или HEX не найден — записываем без HEX,
    // тип берём локально, если он опознан
    private fun loadPage(url: String, localType: String? = null, sn: String? = null) {
        if (!url.startsWith("http")) {
            resultText.text = url
            resumeScanning()
            return
        }

        exportExecutor.execute {
            try {
                val response = http.newCall(Request.Builder().url(url).build()).execute()
                val html = response.body?.string().orEmpty()
                response.close()
                val doc = Jsoup.parse(html, url)
                val hex = "HEX:\\s*([a-fA-F0-9]+)".toRegex()
                    .find(doc.text())?.groupValues?.get(1).orEmpty()

                runOnUiThread {
                    if (localType != null && sn != null) {
                        // Тип уже знаем локально — с сайта берём только HEX
                        if (hex.isNotEmpty()) {
                            val dup = rows.firstOrNull { it.serial.equals(hex, ignoreCase = true) }
                            when {
                                dup != null ->
                                    // Уже в текущей таблице — сразу диалог перепривязки,
                                    // минуя перехватчик составных УСО
                                    askRebindSlot(dup, localType, sn, hex)
                                !handleComposite(sn, hex) ->
                                    askRowNumber(localType, sn, hex)
                            }
                        } else {
                            Toast.makeText(this, "HEX не найден на странице", Toast.LENGTH_LONG).show()
                            if (DeviceTypes.codeOf(sn) == 62) {
                                startAmrMasterOffline(sn)   // АМР: раскладываем все части пустыми
                            } else {
                                askRowNumber(localType, sn, "")
                            }
                        }
                    } else {
                        val siteType = doc.selectFirst("h6.text-light-gray")?.text().orEmpty()
                        resultText.text = buildString {
                            append("Тип устройства: ${siteType.ifEmpty { "не найден" }}")
                            appendLine()
                            append("HEX: ${hex.ifEmpty { "не найден" }}")
                        }
                        if (siteType.isNotEmpty() && hex.isNotEmpty()) {
                            val snFromUrl = url.substringAfterLast("/")
                            val dup = rows.firstOrNull { it.serial.equals(hex, ignoreCase = true) }
                            when {
                                dup != null -> askRebindSlot(dup, siteType, snFromUrl, hex)
                                !handleComposite(snFromUrl, hex) ->
                                    askRowNumber(siteType, snFromUrl, hex)
                            }
                        } else {
                            resumeScanning()
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (localType != null && sn != null) {
                        if (DeviceTypes.codeOf(sn) == 62) {
                                startAmrMasterOffline(sn)   // АМР: раскладываем все части пустыми
                        } else {
                            // Офлайн-привязка: тип опознан локально — пишем без HEX,
                            // HEX подтянется позже через обновление ППК/КС
                            Toast.makeText(this, "Нет сети — привязка без HEX (обновите позже)", Toast.LENGTH_LONG).show()
                            askRowNumber(localType, sn, "")
                        }
                    } else {
                        resultText.text = "Ошибка загрузки: ${e.message}"
                        resumeScanning()
                    }
                }
            }
        }
    }
    // ===== Составные УСО (АМР-4) =====

    // Перехватчик: определяет, составное ли отсканированное устройство (или часть блока),
    // и запускает мастер привязки/допривязки.
    // Возвращает true, если сценарий перехвачен (обычный путь askRowNumber не запускается).
    // Любой сбой внутри перехватчика НЕ роняет приложение: ведём себя как с обычным УСО.
    private fun handleComposite(prodSn: String, hex: String): Boolean {
    return try {
        // Серийник решает первым. Если тип по серийнику опознан и это НЕ
        // АМР-4 (код 62) — устройство самостоятельное, и HEX-окно блока
        // АМР не должно его перехватывать, даже если HEX попал в окно базы
        if (DeviceTypes.codeOf(prodSn) != 62 &&
            DeviceTypes.shortType(prodSn) != null) return false

        val comp = DeviceTypes.compositeOf(prodSn)   // АМР-4 распознаётся по коду модели (62)
        val boundHexes = rows.map { it.serial }      // HEX всех привязанных записей таблицы
        // Диагностика: видно, что решил перехватчик (смотреть в logcat: HandleComposite)
val decision = CompositeBinding.analyze(hex, boundHexes)
    ?: run {
        android.util.Log.d("HandleComposite",
            "analyze вернул null: prodSn=$prodSn hex=$hex comp=${comp != null}")
        return false
    }
android.util.Log.d("HandleComposite",
    "prodSn=$prodSn hex=$hex comp=${comp != null} " +
    "blockFound=${decision.blockFound} bh=${decision.baseHex}")

        // Перехватываем только реальные составные: серийник кода АМР
        // либо HEX, попадающий в уже привязанный блок АМР-4
        if (comp == null && !decision.blockFound) return false

        if (decision.blockFound && decision.missing.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("АМР-4")
                .setMessage("Блок привязан полностью.\nБаза: ${decision.baseHex}")
                .setPositiveButton("Ок", null)
                .setOnDismissListener { resumeScanning() }
                .show()
            return true
        }

        val bh = decision.baseHex
        if (bh.isNullOrBlank()) return false   // без базы перехват не имеет смысла

        val intent = Intent(this, AmrBindActivity::class.java)
            .putExtra(AmrBindActivity.EXTRA_BASE_HEX, bh)
            .putExtra(
    AmrBindActivity.EXTRA_OCCUPIED,
    rows.filter { it.serial.isNotBlank() || it.parentCode.isNotBlank() }
    .map { it.num }.toIntArray()
)
            .putExtra(AmrBindActivity.EXTRA_MAX_SLOT, 250)
        if (decision.blockFound) {
            // блок есть, есть непривязанное — допривязка
            intent.putExtra(AmrBindActivity.EXTRA_MODE, AmrBindActivity.MODE_AMEND)
            intent.putExtra(
                AmrBindActivity.EXTRA_PRESET,
                decision.missing.map { it.title }.toTypedArray()
            )
        } else {
            // первый запуск: полный мастер
            intent.putExtra(AmrBindActivity.EXTRA_MODE, AmrBindActivity.MODE_FULL)
        }
        amrBaseHex = bh.uppercase()   // запоминаем базу для одной наклейки после мастера
        resultText.text = "Составное УСО: АМР-4 (база $bh)\nОткрываю мастер привязки…"
        startActivityForResult(intent, REQ_AMR)
        true
    } catch (e: Exception) {
    android.util.Log.e("HandleComposite", "Сбой перехватчика составных УСО", e)
    runOnUiThread {
        resultText.text = "Сбой перехватчика АМР-4: ${e.javaClass.simpleName}: ${e.message}"
    }
    false
}
}
    // Офлайн-запуск мастера АМР-4: HEX неизвестен, части создаются
// плановыми строками с пустым HEX — подтянутся при обновлении ППК/КС
private fun startAmrMasterOffline(prodSn: String) {
    val occupied = rows.filter { it.serial.isNotBlank() || it.parentCode.isNotBlank() }
        .map { it.num }.toIntArray()
    val intent = Intent(this, AmrBindActivity::class.java)
        .putExtra(AmrBindActivity.EXTRA_BASE_HEX, "")
        .putExtra(AmrBindActivity.EXTRA_BASE_SN, prodSn)
        .putExtra(AmrBindActivity.EXTRA_OCCUPIED, occupied)
        .putExtra(AmrBindActivity.EXTRA_MAX_SLOT, 250)
        .putExtra(AmrBindActivity.EXTRA_MODE, AmrBindActivity.MODE_FULL)
    resultText.text = "Составное УСО: АМР-4 (офлайн)\nHEX подтянется при обновлении ППК/КС"
    startActivityForResult(intent, REQ_AMR)
}



    // Выбор порядкового номера строки: 1..250, с возможностью замены.
    // prodSn — производственный серийник (только для показа в диалоге),
    // hex — радио-ID, именно он записывается в таблицу
    private fun askRowNumber(type: String, prodSn: String, hex: String) {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "1–250"
            setSingleLine(true)
        }
        val container = FrameLayout(this).apply {
            setPadding(px(24), px(12), px(24), 0)
            addView(input)
        }

        // Офлайн-привязка (HEX пустой): строке выдаётся код-метка,
        // чтобы она считалась занятой для АМР и была защищена от слияния
        val offlineCode = if (hex.isBlank()) "OFF-" + System.currentTimeMillis() else ""

        val dialog = AlertDialog.Builder(this)
            .setTitle("Номер слота в ППК/КС")
            .setMessage(
                "Тип: $type\nСерийник: $prodSn\nHEX: $hex\n\n" +
                        "Введите порядковый номер (1–250):"
            )
            .setView(container)
            .setPositiveButton("Добавить", null)
            .setNegativeButton("Пропустить", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val num = input.text.toString().toIntOrNull()
                when {
                    num == null || num < 1 || num > 250 -> {
                        Toast.makeText(this, "Номер должен быть от 1 до 250", Toast.LENGTH_SHORT).show()
                    }
                    hex.isNotBlank() && rows.any { it.serial == hex } -> {
                        val existingRow = rows.first { it.serial == hex }
                        dialog.dismiss()
                        askRebindSlot(existingRow, type, prodSn, hex)
                    }
                    else -> {
                        val existingDevice = rows.find { it.num == num }
                        val planned = existingDevice != null &&
                                existingDevice.serial.isBlank() &&
                                existingDevice.parentCode.isBlank()
                        if (existingDevice != null && !planned) {
                            AlertDialog.Builder(this)
                                .setTitle("Строка занята")
                                .setMessage(
                                    "Строка $num уже занята:\n" +
                                            "Тип: ${existingDevice.type}\n" +
                                            "HEX: ${existingDevice.serial}\n\n" +
                                            "Заменить на новое устройство?"
                                )
                                .setPositiveButton("Заменить") { _, _ ->
                                    rows.remove(existingDevice)
                                    addNewDevice(num, type, hex, prodSn, offlineCode)
                                    dialog.dismiss()
                                }
                                .setNegativeButton("Оставить") { _, _ -> dialog.dismiss() }
                                .setNeutralButton("Отмена", null)
                                .show()
                        } else {
                            addNewDevice(num, type, hex, prodSn, offlineCode)
                            dialog.dismiss()
                        }
                    }
                }
            }
        }

        dialog.setOnDismissListener { resumeScanning() }
        dialog.show()
    }

   // Повторное сканирование УСО, которое уже в таблице:
// предлагаем перепривязать его в другой слот вместо отказа
private fun askRebindSlot(existingRow: DeviceRow, type: String, prodSn: String, hex: String) {
    val input = EditText(this).apply {
        inputType = android.text.InputType.TYPE_CLASS_NUMBER
        hint = "1–250"
        setSingleLine(true)
    }
    val container = FrameLayout(this).apply {
        setPadding(px(24), px(12), px(24), 0)
        addView(input)
    }

    AlertDialog.Builder(this)
        .setTitle("Устройство уже в таблице")
        .setMessage(
            "Это УСО уже записано в слот ${existingRow.num}.\n" +
                    "Тип: ${existingRow.type.ifBlank { "неизв." }}\n\n" +
                    "Чтобы перенести его в другой слот, введите новый номер (1–250):"
        )
        .setView(container)
        .setPositiveButton("Перепривязать", null)
        .setNegativeButton("Оставить как есть", null)
        .create()
        .apply {
            setOnShowListener {
                getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val num = input.text.toString().toIntOrNull()
                    when {
                        num == null || num < 1 || num > 250 -> {
                            Toast.makeText(
                                this@MainActivity,
                                "Номер должен быть от 1 до 250",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        num == existingRow.num -> {
                            Toast.makeText(
                                this@MainActivity,
                                "Устройство уже в этом слоте",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        else -> {
                            val target = rows.find { it.num == num }
                            val planned = target != null && target.serial.isBlank()
                            if (target != null && !planned) {
                                // Запоминаем метаданные слота ДО замены:
                                // группа и подпись принадлежат слоту и должны пережить замену УСО
                                val slotGroup = target.groupNo
                                val slotLabel = target.label
                                val slotLegacy = target.legacyGroupName
                                AlertDialog.Builder(this@MainActivity)
                                    .setTitle("Строка занята")
                                    .setMessage(
                                        "Слот $num уже занят:\n" +
                                                "Тип: ${target.type}\n" +
                                                "HEX: ${target.serial}\n\n" +
                                                "Заменить его перенесённым УСО?"
                                    )
                                    .setPositiveButton("Заменить") { _, _ ->
                                        rows.remove(target)
                                        moveDevice(existingRow, num, slotGroup, slotLabel, slotLegacy)
                                        dismiss()
                                    }
                                    .setNegativeButton("Оставить", null)
                                    .show()
                            } else {
                                moveDevice(existingRow, num)
                                dismiss()
                            }
                        }
                    }
                }
            }
            setOnDismissListener { resumeScanning() }
            show()
        }
}

// Перенос записи УСО в другой слот.
// Правила переноса: группа принадлежит слоту, а не УСО — она не переезжает.
// Подписи (label, legacyGroupName) тоже остаются в старом слоте: имя УСО
// сформируется заново в новом слоте из его номера и группы. Переносятся
// только «физические» параметры: тип, HEX, производственный серийник,
// привязка к блоку (parentCode).
private fun moveDevice(
    row: DeviceRow,
    newNum: Int,
    slotGroup: Int? = null,
    slotLabel: String? = null,
    slotLegacy: String? = null
) {
    // Защита от дублей: целевой слот, занятый реальным устройством
    // (HEX или меткой офлайн-блока), переносу не подлежит — молча
    // перезаписывать чужую запись нельзя
    val occupied = rows.find {
        it.num == newNum && it !== row &&
                (it.serial.isNotBlank() || it.parentCode.isNotBlank())
    }
    if (occupied != null) {
        Toast.makeText(
            this,
            "Слот $newNum занят (${occupied.type}${if (occupied.serial.isNotBlank()) ", ${occupied.serial}" else ""}) — перенос отменён",
            Toast.LENGTH_LONG
        ).show()
        return
    }

    // Метаданные слота: если при замене занятой строки они не были переданы
    // явно, берём их из плановой строки целевого слота (если есть)
    val planned = rows.find { it.num == newNum && it !== row }
    val newGroup = slotGroup ?: planned?.groupNo ?: 0
    val newLabel = slotLabel ?: planned?.label ?: ""
    val newLegacy = slotLegacy ?: planned?.legacyGroupName ?: ""

    // Плановую строку целевого слота убираем — иначе после добавления
    // останутся две строки с одним номером (P0-04)
    rows.removeAll { it.num == newNum && it !== row }

    // Метаданные старого слота сохраняем ДО удаления: группа и подписи
    // принадлежат слоту и должны пережить переезд УСО
    val oldNum = row.num
    val leftover = if (oldNum != newNum) row.copy(
        type = "",
        serial = "",
        prodSerial = "",
        parentCode = ""
    ) else null

    rows.remove(row)
    rows.add(
        row.copy(
            num = newNum,
            groupNo = newGroup,
            label = newLabel,
            legacyGroupName = newLegacy
        )
    )
    // Старый слот возвращаем как плановую строку с его группой и подписями
    if (leftover != null &&
        ((leftover.groupNo ?: 0) != 0 || leftover.label.isNotBlank() || leftover.legacyGroupName.isNotBlank())
    ) {
        rows.add(leftover)
    }
    rows.sortBy { it.num }
    if (currentTable != null) {
        saveCurrent()
        Toast.makeText(this, "УСО перенесено в слот $newNum → «${currentTable!!.nameWithoutExtension}»", Toast.LENGTH_SHORT).show()
    }
}

        // serial здесь — HEX устройства (радио-ID)
    private fun addNewDevice(num: Int, type: String, hex: String, prodSn: String,
                             offlineCode: String = "") {
        val autoOn = LabelSettings.autoMode(this) != "never" && NiimbotPrinter.get().connected
        val customNeeded = autoOn && LabelSettings.parts(this).contains(LabelPart.CUSTOM)

        fun finish(customLabel: String) {
            // Плановой считаем только строку без HEX и без метки офлайн-блока:
            // занятую офлайн-привязкой не трогаем молча
            val planned = rows.find {
                it.num == num && it.serial.isBlank() && it.parentCode.isBlank()
            }
            if (planned != null) {
                val idx = rows.indexOf(planned)
                rows[idx] = planned.copy(
                    type = type, serial = hex, prodSerial = prodSn, label = customLabel,
                    parentCode = offlineCode
                )
            } else {
                rows.add(DeviceRow(num, type, hex, prodSerial = prodSn, label = customLabel,
                                   parentCode = offlineCode))
            }
            rows.sortBy { it.num }
            if (currentTable != null) {
                saveCurrent()
                Toast.makeText(
                    this,
                    "Записано в слот $num → «${currentTable!!.nameWithoutExtension}»",
                    Toast.LENGTH_SHORT
                ).show()
                if (autoOn) printAutomated(num, type, hex, customLabel)
            } else {
                Toast.makeText(
                    this,
                    "Записано в слот $num. Выберите ППК/КС",
                    Toast.LENGTH_LONG
                ).show()
                showFolderList()
            }
        }

        if (customNeeded) {
            askName("Подпись на наклейке", "Ваша надпись (напр. ВТН)") { finish(it) }
        } else {
            finish("")
        }
    }


    // ---------- печать и буфер ----------

    // Рисует ОДНУ мини-этикетку 20x14 для буфера
    private fun renderOneFragment(f: LabelBuffer.Fragment): Bitmap =
        LabelRenderer.renderFragment20x14(f.texts, f.qr)

    // Отправка bitmap на принтер с сообщением по результату
    private fun printSheet(bmp: Bitmap, okMsg: String) {
        printExecutor.execute {
            NiimbotPrinter.get().printBitmap(bmp, 1, LabelSettings.density(this)) { err ->
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (err != null) "Печать: $err" else okMsg,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun printAutomated(num: Int, type: String, serial: String, custom: String) {
        val doPrint = {
            val (texts, qr) = composedLabel(num, type, serial, custom)
            if (texts.isEmpty() && qr == null) {
                Toast.makeText(this, "Состав наклейки пуст — проверьте настройки", Toast.LENGTH_LONG).show()
            } else if (LabelSettings.isBufferMode(this)) {
                // РЕЖИМ БУФЕРА: копим 10 фрагментов, печать одним листом 40x70
                val sheet = LabelBuffer.add(LabelBuffer.Fragment(texts, qr)) { renderOneFragment(it) }
                if (sheet != null) {
                    printSheet(sheet, "Лист напечатан: 10 фрагментов, резать 2x5")
                } else {
                    Toast.makeText(this, "В буфере ${LabelBuffer.size}/10", Toast.LENGTH_SHORT).show()
                }
            } else {
                // ОБЫЧНЫЙ ПУТЬ: как раньше, одна этикетка
                val size = LabelSettings.size(this)
                val bmp = LabelRenderer.render(size, texts, qr)
                printSheet(bmp, "Наклейка напечатана")
            }
        }
        if (LabelSettings.autoMode(this) == "always") {
            doPrint()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Печать наклейки")
                .setMessage("Напечатать этикетку для слота $num?")
                .setPositiveButton("Печатать") { _, _ -> doPrint() }
                .setNegativeButton("Нет", null)
                .show()
        }
    }

    // Кнопка «Выпустить буфер»: повесь на пункт меню или кнопку в настройках
    private fun flushBuffer() {
        val count = LabelBuffer.size
        val sheet = LabelBuffer.flush(true) { renderOneFragment(it) }
        if (sheet == null) {
            Toast.makeText(this, "Буфер пуст", Toast.LENGTH_SHORT).show()
        } else {
            printSheet(sheet, "Буфер выпущен: $count фрагментов")
        }
    }

    // Разбор CSV-файла без изменения текущего состояния (rows/groups не трогаем)
    private fun parseTableFile(file: File): Pair<List<GroupDef>, List<DeviceRow>> {
        val g = mutableListOf<GroupDef>()
        val r = mutableListOf<DeviceRow>()
        try {
            var section = "DEVICES"
            var headerSeen = false
            file.readLines().forEach { line ->
                val t = line.trim()
                when {
                    t.startsWith("#TABLE") -> return@forEach
                    t.startsWith("#GROUPS") -> { section = "GROUPS"; return@forEach }
                    t.startsWith("#DEVICES") -> { section = "DEVICES"; return@forEach }
                    t.isEmpty() -> return@forEach
                }
                if (section == "GROUPS") {
                    val p = t.split(";")
                    if (p.size >= 2) g.add(
                        GroupDef(
                            no = p[0].trim().toIntOrNull() ?: (g.size + 1),
                            name = p[1].trim(),
                            isDynamic = p.getOrNull(2)?.trim() == "Д"
                        )
                    )
                    return@forEach
                }
                val p = t.split(";")
                if (p[0].trim() == "№") { headerSeen = true; return@forEach }
                val num = p[0].trim().toIntOrNull() ?: return@forEach
                when {
                    headerSeen && p.size >= 5 -> r.add(
                        DeviceRow(num, p[1].trim(), p[3].trim(),
                            prodSerial = p[2].trim(),
                            groupNo = p[4].trim().toIntOrNull() ?: 0)
                    )
                    p.size >= 6 -> r.add(
                        DeviceRow(num, p[4].trim(), p[5].trim(),
                            legacyGroupName = p[3].trim())
                    )
                    p.size >= 3 -> r.add(
                        DeviceRow(num, p[1].trim(), p[2].trim(),
                            label = p.getOrNull(3)?.trim() ?: "")
                    )
                }
            }
        } catch (_: Exception) {}
        return g to r
    }

              // Печать файла ППК/КС через буфер: фрагменты льются по одному,
    // листы печатаются строго последовательно, последний — с добивкой.
    // onlyNums == null — печатаются все занятые слоты файла,
    // непустой набор — только выбранные слоты (локальный режим «Из файла»).
    //
    // P2 ревью 21.12: раньше из PrinterActivity доезжали только путь и
    // номера — введённая подпись терялась, и буфер собирался с пустой
    // подписью. Теперь подпись (customText) едет в интенте
    // («PRINT_TEXT», см. handlePrintRequest) и применяется здесь.
    // Режим печати отдельно НЕ передаём: состав наклейки задаётся
    // LabelSettings.parts() (глобальные настройки), размер —
    // LabelSettings.size(); они до этой функции доезжают сами и не теряются.
    fun printTableSlots(
        table: File,
        onlyNums: Set<Int>? = null,
        customText: String? = null     // подпись из PrinterActivity (P2 ревью)
    ) {
        if (!NiimbotPrinter.get().connected) {
            Toast.makeText(this, "Сначала подключите принтер (кнопка «🖨 Принтер»)", Toast.LENGTH_LONG).show()
            return
        }
        // Печатаем открытую таблицу — сначала сохраняем её на диск.
        // Если запись не удалась (нет места, сбой ФС) — печать блокируем:
        // на наклейках окажутся данные, которых нет в файле
        if (currentTable == table && !saveCurrent()) {
            Toast.makeText(this, "Печать отменена: таблица не сохранена", Toast.LENGTH_LONG).show()
            return
        }
        val (fileGroups, fileRows) = parseTableFile(table)
        val occupied = fileRows
            .filter { it.serial.isNotBlank() && (onlyNums == null || it.num in onlyNums) }
            .sortedBy { it.num }
        if (occupied.isEmpty()) {
            Toast.makeText(
                this,
                if (onlyNums == null) "В файле нет заполненных слотов"
                else "Среди выбранных слотов нет заполненных",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val (sec, fl) = tableMeta(table)   // секция/этаж из шапки #TABLE файла

        fun go() {
            val ppk = table.nameWithoutExtension
            val groupOf: (Int) -> String? = { slot ->
                fileRows.firstOrNull { it.num == slot }?.let { r ->
                    if (r.groupNo > 0)
                        fileGroups.firstOrNull { it.no == r.groupNo }?.name
                    else r.legacyGroupName
                }?.takeIf { it.isNotBlank() }
            }
            val sheets = mutableListOf<Bitmap>()
            var fed = 0
            occupied.forEach { r ->
                // Подпись едет в composedLabelFor: раньше здесь стояла пустая
                // строка "" — она и «съедала» текст из PrinterActivity.
                // Вызов сохраняет СТАРУЮ сигнатуру composedLabelFor —
                // дополнительные параметры не добавлялись, ничего править
                // в самом composedLabelFor не нужно.
                val (texts, qr) = composedLabelFor(
                    r.num, r.type, r.serial, customText ?: "", ppk, groupOf,
                    sec.takeIf { it.isNotBlank() },
                    fl.takeIf { it.isNotBlank() }
                )
                LabelBuffer.add(LabelBuffer.Fragment(texts, qr)) { renderOneFragment(it) }
                    ?.let { s -> fed += LabelBuffer.CAPACITY; sheets.add(s) }
            }
            LabelBuffer.flush(true) { renderOneFragment(it) }?.let { sheets.add(it) }
            val rest = occupied.size - fed
            val total = occupied.size
            // P2 ревью: колбэк различает успех и отказ — «Готово» не
            // показывается после сбоя, вместо этого честный счётчик листов.
            printSheetsInOrder(sheets) { ok, printed ->
                if (ok) {
                    Toast.makeText(
                        this,
                        "Готово: $total слотов, последний лист: $rest + пустые ячейки",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(
                        this,
                        "Печать прервана: напечатано $printed из ${sheets.size} листов. " +
                        "Задание можно повторить.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        if (LabelBuffer.size > 0) {
            AlertDialog.Builder(this)
                .setTitle("Буфер не пуст")
                .setMessage("В буфере ${LabelBuffer.size} фрагментов. Очистить перед печатью файла?")
                .setPositiveButton("Очистить и печатать") { _, _ -> LabelBuffer.clear(); go() }
                .setNegativeButton("Печатать поверх") { _, _ -> go() }
                .setNeutralButton("Отмена", null)
                .show()
        } else go()
    }
    // Печать всего файла ППК/КС (все занятые слоты) — из меню таблицы,
    // без PrinterActivity: подпись и режим не заданы, поведение прежнее
    private fun printTableToBuffer(table: File) = printTableSlots(table, null)

    // Приём заявки на печать из локального режима (PrinterActivity).
    // P2 ревью: раньше ехали только путь и номера — текст подписи и режим
    // печати оставались в PrinterActivity и терялись. Теперь все четыре
    // параметра едут вместе; removeExtra страхует от повторной печати
    // того же задания при повторном срабатывании onNewIntent.
    private fun handlePrintRequest(i: Intent?) {
        val path = i?.getStringExtra("PRINT_TABLE_PATH") ?: return
        val nums = i.getIntArrayExtra("PRINT_SLOTS")?.toSet() ?: return
        val text = i.getStringExtra("PRINT_TEXT")          // подпись из PrinterActivity
        i.removeExtra("PRINT_TABLE_PATH")
        i.removeExtra("PRINT_SLOTS")
        i.removeExtra("PRINT_TEXT")
        printTableSlots(File(path), nums, text)
    }

    // Печать списка листов строго по одному: следующий — после завершения
    // предыдущего. При ошибке цепочка останавливается.
    // P2 ревью: колбэк теперь отдаёт не только «успех/отказ», но и число
    // РЕАЛЬНО напечатанных листов — вызывающий код показывает честный итог
    // вместо «Готово» для всего задания после любого сбоя.
    private fun printSheetsInOrder(sheets: List<Bitmap>, onDone: (ok: Boolean, printed: Int) -> Unit) {
        if (sheets.isEmpty()) { onDone(true, 0); return }
        val it = sheets.iterator()
        var idx = 0        // какой лист печатаем (1-based) — для сообщений об ошибке
        var printed = 0    // сколько листов успешно ушло на принтер
        fun next() {
            if (!it.hasNext()) { onDone(true, printed); return }
            idx++
            val bmp = it.next()
            NiimbotPrinter.get().printBitmap(bmp, 1, LabelSettings.density(this)) { err ->
                runOnUiThread {
                    if (err != null) {
                        // Лист idx не напечатан: предыдущие — printed штук — в наличии
                        Toast.makeText(this, "Печать листа $idx: $err", Toast.LENGTH_LONG).show()
                        onDone(false, printed)
                    } else {
                        printed++
                        next()
                    }
                }
            }
        }
        next()
    }


    // Обобщённая сборка состава: работает и с открытой таблицей, и с файлом.
    // ppkName — название ППК/КС для части LabelPart.PPK, groupOf — поиск группы по слоту,
    // section/floor — метаданные ППК/КС для частей LabelPart.SECTION и LabelPart.FLOOR
    private fun composedLabelFor(
        num: Int, type: String, serial: String, custom: String,
        ppkName: String?, groupOf: (Int) -> String?,
        section: String? = null, floor: String? = null
    ): Pair<List<String>, String?> {
        val textParts = mutableListOf<String>()
        var qr: String? = null
        for (p in LabelSettings.parts(this)) when (p) {
            LabelPart.SLOT -> textParts.add(num.toString())
            LabelPart.TYPE -> if (type.isNotBlank()) textParts.add(type)
            LabelPart.GROUP -> groupOf(num)?.let { if (it.isNotBlank()) textParts.add(it) }
            LabelPart.PPK -> ppkName?.let { textParts.add(it) }
            LabelPart.SECTION -> if (!section.isNullOrBlank()) textParts.add(section)
            LabelPart.FLOOR -> if (!floor.isNullOrBlank()) textParts.add(floor)
            LabelPart.QR_SERIAL -> if (qr == null) qr = serial
            LabelPart.QR_HEX -> if (qr == null) qr = serial.uppercase()
            LabelPart.SERIAL -> textParts.add(serial)
            LabelPart.CUSTOM -> if (custom.isNotBlank()) textParts.add(custom)
            null -> {}
        }
        // Автоматический режим: все части всегда одной строкой.
        // Разделитель — точка, как в буферных фрагментах (FRAGMENT_SEPARATOR)
        val line = textParts.joinToString(".")
        return (if (line.isNotBlank()) listOf(line) else emptyList()) to qr
    }

    private fun composedLabel(
        num: Int, type: String, serial: String, custom: String
    ): Pair<List<String>, String?> =
        composedLabelFor(
            num, type, serial, custom,
            currentTable?.nameWithoutExtension,
            { slot -> findGroup(slot) },
            currentSection.takeIf { it.isNotBlank() },
            currentFloor.takeIf { it.isNotBlank() }
        )

    // Группа УСО: сначала из текущей таблицы-раскладки,
    // потом из файла раскладки рядом (старые таблицы)
    private fun findGroup(slot: Int): String? {
        rows.firstOrNull { it.num == slot }?.let { r ->
            groupName(r).takeIf { it.isNotBlank() }?.let { return it }
        }
        // старые файлы раскладки рядом — прежняя логика без изменений
        val table = currentTable ?: return null
        val folder = table.parentFile ?: return null
        val base = table.nameWithoutExtension
        val candidates = listOf("$base.layout.csv", "${base}_layout.csv", "$base-раскладка.csv")
        for (c in candidates) {
            val f = File(folder, c)
            if (!f.exists()) continue
            try {
                f.readLines().forEach { line ->
                    val p = line.split(";")
                    if (p.size >= 4 && p[0].trim().toIntOrNull() == slot) return p[3].trim()
                }
            } catch (e: Exception) {}
        }
        return null
    }

    // Имя группы: из реестра по номеру, для старых файлов — из колонки раскладки
    private fun groupName(r: DeviceRow): String =
        if (r.groupNo > 0)
            groups.firstOrNull { it.no == r.groupNo }?.name.orEmpty()
        else r.legacyGroupName

    // Название УСО = слот + тип + НАЗВАНИЕ группы (не номер!)
    private fun deviceName(r: DeviceRow): String =
        "${r.num}${r.type}${groupName(r)}"

    // Просмотр содержимого ППК/КС: только занятые слоты,
    // с названием датчика «№ + тип + группа», типом, группой и HEX
    private fun showTable() {
        val header = currentTable?.let {
            if (currentSection.isNotBlank() || currentFloor.isNotBlank())
                "ППК/КС «${it.nameWithoutExtension}» (секция $currentSection, этаж $currentFloor)"
            else "ППК/КС «${it.nameWithoutExtension}»"
        } ?: "ППК/КС не выбрана"
        if (rows.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(header)
                .setMessage("Пока пусто — отсканируйте устройство")
                .setPositiveButton("Закрыть", null)
                .show()
            return
        }

        val occupied = rows.filter { it.serial.isNotBlank() }.sortedBy { it.num }
        if (occupied.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(header)
                .setMessage("Запланировано слотов: ${rows.size}\nЗаполнено устройствами: 0")
                .setPositiveButton("Закрыть", null)
                .show()
            return
        }

        val text = buildString {
            appendLine(" №  | Название датчика            | Тип       | Группа | Hex")
            appendLine("----+-----------------------------+-----------+--------+-----------------")
            occupied.forEach { r ->
                // Тип берём из сохранённого значения r.type, а не вычисляем заново
                val typeShort = r.type.ifBlank { "неизв." }
                val zone = groupName(r).ifBlank { "—" }
                // Формируем имя датчика: номер слота + тип + зона
                val name = deviceName(r)
                appendLine(
                    "%3d | %-27s | %-9s | %-6s | %s".format(
                        r.num,
                        name.take(27),
                        typeShort.take(9),
                        zone.take(6),
                        r.serial
                    )
                )
            }
            appendLine()
            appendLine("Заполнено: ${occupied.size} из ${rows.size} слотов")
        }.trimEnd()

        AlertDialog.Builder(this)
            .setTitle(header)
            .setMessage(text)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    override fun onDestroy() {
        siteDialog?.dismiss()
        siteDialog = null
        stopAutoFocusLoop()
        super.onDestroy()
        scanning = false
        analyzerExecutor.shutdown()
        exportExecutor.shutdown()
        scanner.close()
    }
}
