package com.example.devicescanner.ui.printer

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.devicescanner.R
import com.example.devicescanner.data.printer.LabelBuffer
import com.example.devicescanner.data.printer.LabelPart
import com.example.devicescanner.data.printer.LabelRenderer
import com.example.devicescanner.data.printer.LabelSettings
import com.example.devicescanner.data.printer.LabelSize
import com.example.devicescanner.data.printer.NiimbotPrinter
import java.io.File
import com.example.devicescanner.data.naturalCompare
import android.content.Intent
import com.example.devicescanner.MainActivity

class PrinterActivity : AppCompatActivity(), NiimbotPrinter.Listener {

    private lateinit var status: TextView
    private lateinit var content: LinearLayout

    private val adapter: BluetoothAdapter? by lazy {
        (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
    }
    private val seen = mutableSetOf<String>()
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    private fun button(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            setTextColor(ContextCompat.getColor(context, R.color.textPrimary))
            background = GradientDrawable().apply {
                setColor(ContextCompat.getColor(context, R.color.surfaceRaised))
                cornerRadius = px(14).toFloat()
            }
            setPadding(px(16), px(14), px(16), px(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, px(6), 0, px(6)) }
            setOnClickListener { onClick() }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NiimbotPrinter.get().listener = this

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(16))
        }
        status = TextView(this).apply {
            textSize = 16f
            setTextColor(ContextCompat.getColor(this@PrinterActivity, R.color.textPrimary))
            setPadding(0, px(8), 0, px(12))
        }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(content) }
        root.addView(status)
        root.addView(scroll)
        setContentView(root)

        if (!ensurePermissions()) {
            status.text = "Разрешения Bluetooth не выданы"
            return
        }
        if (NiimbotPrinter.get().connected) showConnected() else startScan()
    }

    private fun ensurePermissions(): Boolean {
        val perms = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 2001)
            return false
        }
        return true
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2001 && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            if (NiimbotPrinter.get().connected) showConnected() else startScan()
        }
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: return
            if (!seen.add(dev.address)) return
            content.addView(button(name) {
                try {
                    adapter?.bluetoothLeScanner?.stopScan(this)
                } catch (_: Exception) {}
                status.text = "Подключение к «$name»…"
                NiimbotPrinter.get().connect(this@PrinterActivity, dev)
            })
        }
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        content.removeAllViews()
        status.text = "Ищем принтеры Niimbot…"
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null || adapter?.isEnabled != true) {
            Toast.makeText(this, "Bluetooth выключен", Toast.LENGTH_LONG).show()
            return
        }
        try {
            scanner.startScan(scanCb)
        } catch (_: Exception) {
            Toast.makeText(this, "Не удалось запустить сканирование", Toast.LENGTH_LONG).show()
            return
        }
        content.addView(button("⟳ Обновить поиск") {
            try { scanner.stopScan(scanCb) } catch (_: Exception) {}
            startScan()
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCb)
        } catch (_: Exception) {}
        NiimbotPrinter.get().listener = null
    }

    private fun showConnected() {
        content.removeAllViews()
        status.text = "Принтер: ${NiimbotPrinter.get().deviceName} — подключено"
        content.addView(button("🖨 Локальный режим") { localDialog() })
        content.addView(button("⚙ Автоматизированный: настройки печати") {
            PrintSettingsDialog.show(this@PrinterActivity)
        })
        content.addView(button("⏻ Отключить принтер") {
            NiimbotPrinter.get().disconnect("отключено пользователем")
            startScan()
        })
    }

    override fun onConnected(name: String) = runOnUiThread { showConnected() }
    override fun onDisconnected(reason: String) = runOnUiThread {
        status.text = "Принтер отключён ($reason)"
        Toast.makeText(this, "Печать прервана: принтер отключён", Toast.LENGTH_LONG).show()
        LabelBuffer.clear()
        startScan()
    }
    override fun onLog(line: String) {}

    // ---------- локальный режим ----------

    private fun localDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(8), px(20), 0)
        }

        // Размер: обычные размеры из LabelSize + буфер 40×70
        box.addView(TextView(this).apply { text = "Размер этикетки / носителя" })
        val sizeOptions = LabelSize.values().map { it.shortName } + "40×70 буфер (10 шт 20×14)"
        val sizeGroup = RadioGroup(this)
        val currentIdx = if (LabelSettings.isBufferMode(this)) sizeOptions.lastIndex
        else LabelSize.values().indexOfFirst { it == LabelSettings.size(this) }.coerceAtLeast(0)
        sizeOptions.forEachIndexed { i, name ->
            sizeGroup.addView(RadioButton(this).apply {
                text = name; id = i + 1; isChecked = i == currentIdx
            })
        }
        box.addView(sizeGroup)

        box.addView(TextView(this).apply {
            text = "Источник надписей"; setPadding(0, px(10), 0, 0)
        })
        val srcGroup = RadioGroup(this)
        val rbRange = RadioButton(this).apply { text = "Диапазон номеров"; id = 101; isChecked = true }
        val rbList = RadioButton(this).apply { text = "Список надписей (по одной на строку)"; id = 102 }
        val rbFile = RadioButton(this).apply { text = "Из файла (ППК/КС): выбрать слоты"; id = 103 }
        srcGroup.addView(rbRange); srcGroup.addView(rbList); srcGroup.addView(rbFile)
        box.addView(srcGroup)

        val etFrom = EditText(this).apply {
            hint = "От (напр. 2.1)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        val etTo = EditText(this).apply {
            hint = "До (напр. 2.134)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        box.addView(etFrom); box.addView(etTo)

        val etList = EditText(this).apply {
            hint = "Каждая строка — отдельная этикетка (до 16 символов)"
            minLines = 4; gravity = Gravity.TOP
        }
        etList.visibility = View.GONE
        box.addView(etList)

        // Пользовательский текст — используется как часть CUSTOM
        // при печати из файла (в автоматическом режиме он задаётся при скане)
        val etCustom = EditText(this).apply {
            hint = "Подпись (свой текст на наклейке, необязательно)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        box.addView(etCustom)

        rbRange.setOnClickListener {
            etFrom.visibility = View.VISIBLE; etTo.visibility = View.VISIBLE
            etList.visibility = View.GONE
        }
        rbList.setOnClickListener {
            etFrom.visibility = View.GONE; etTo.visibility = View.GONE
            etList.visibility = View.VISIBLE
        }
        rbFile.setOnClickListener {
            etFrom.visibility = View.GONE; etTo.visibility = View.GONE
            etList.visibility = View.GONE
        }

        AlertDialog.Builder(this)
            .setTitle("Локальная печать")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Печатать") { _, _ ->
                val useBuffer = sizeGroup.checkedRadioButtonId == sizeOptions.size
                if (!useBuffer) {
                    val idx = sizeGroup.checkedRadioButtonId - 1
                    if (idx in LabelSize.values().indices)
                        LabelSettings.setSize(this, LabelSize.values()[idx])
                }
                val custom = etCustom.text.toString().trim()
                when {
                    // P2 ревью: подпись (etCustom) должна доехать до печати из файла.
// Раньше custom читался здесь и оставался в лямбде — pickFile() про него
// не знал, и буфер собирался с пустой подписью CUSTOM.
rbFile.isChecked -> pickFile(custom)
                    rbList.isChecked -> {
                        val texts = etList.text.toString().lines()
                            .map { it.trim() }.filter { it.isNotEmpty() }
                        if (texts.isEmpty()) {
                            Toast.makeText(this, "Список пуст", Toast.LENGTH_LONG).show()
                            return@setPositiveButton
                        }
                        if (texts.any { it.length > 16 }) {
                            Toast.makeText(this, "Надписи длиннее 16 символов", Toast.LENGTH_LONG).show()
                            return@setPositiveButton
                        }
                        if (useBuffer)
                            feedBuffer(texts.map { LabelBuffer.Fragment(listOf(it), null) })
                        else
                            printTexts(LabelSettings.size(this), texts)
                    }
                    else -> {
                        val list = parseRange(etFrom.text.toString(), etTo.text.toString())
                        if (list == null) {
                            Toast.makeText(this, "Проверьте диапазон (максимум 250 этикеток)", Toast.LENGTH_LONG).show()
                            return@setPositiveButton
                        }
                        if (useBuffer)
                            feedBuffer(list.map { LabelBuffer.Fragment(listOf(it), null) })
                        else
                            printTexts(LabelSettings.size(this), list)
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // Диапазон «слотов» вида 2.1 — 2.10: здесь 2.10 ≠ 2.1, это номер
    // слота десять в секции два, а не число с плавающей точкой.
    // Шаг всегда +1 по младшей части
    private fun parseRange(fromS: String, toS: String): List<String>? {
        val from = parseSlot(fromS) ?: return null
        val to = parseSlot(toS) ?: return null
        if (to < from) return null
        val dotted = fromS.contains('.') || toS.contains('.') ||
                fromS.contains(',') || toS.contains(',')

        val out = mutableListOf<String>()
        var cur = from
        while (cur <= to) {
            out.add(if (dotted) "${cur.major}.${cur.minor}" else "${cur.major}")
            if (out.size > 250) return null
            cur = Slot(cur.major, cur.minor + 1)
        }
        return out
    }

    // Слот: старшая часть (секция) + младшая (номер слота).
    // 2.10 = слот 10, а не «две целых одна десятая»
    private data class Slot(val major: Int, val minor: Int) : Comparable<Slot> {
        override fun compareTo(other: Slot): Int =
            compareValuesBy(this, other, { it.major }, { it.minor })
    }

    private fun parseSlot(s: String): Slot? {
        val t = s.trim().replace(",", ".")
        if (t.isEmpty()) return null
        val dot = t.indexOf('.')
        return if (dot == -1) {
            val m = t.toIntOrNull() ?: return null
            if (m < 0) null else Slot(m, 0)
        } else {
            val maj = t.substring(0, dot).toIntOrNull() ?: return null
            val dec = t.substring(dot + 1)
            if (dec.isEmpty() || dec.length > 3) return null
            val min = dec.toIntOrNull() ?: return null
            if (maj < 0 || min < 0) null else Slot(maj, min)
        }
    }

    // Прямая печать по одной, СТРОГО последовательно: следующая только
    // после завершения предыдущей. Прежний баг: этикетки уходили пачкой,
    // принтер отвечал ошибкой, печаталась только первая
    private fun printTexts(size: LabelSize, texts: List<String>) {
        if (texts.isEmpty()) {
            Toast.makeText(this, "Нечего печатать", Toast.LENGTH_SHORT).show()
            return
        }
        val it = texts.iterator()
        var printed = 0
        fun next() {
            if (!it.hasNext()) {
                Toast.makeText(this, "Напечатано: $printed", Toast.LENGTH_SHORT).show()
                return
            }
            val text = it.next()
            val bmp = LabelRenderer.render(size, listOf(text), null)
            NiimbotPrinter.get().printBitmap(bmp, 1, LabelSettings.density(this)) { err ->
                mainHandler.post {
                    if (err != null) {
                        Toast.makeText(this, "Печать: $err", Toast.LENGTH_LONG).show()
                    } else {
                        printed++
                        next()
                    }
                }
            }
        }
        next()
    }

    // ---------- буферная подача ----------

    // Фрагменты льются в LabelBuffer по одному. Полный лист (10 шт)
    // печатается, и ТОЛЬКО после его завершения подаётся следующий фрагмент.
    // Последний неполный лист печатается с добивкой пустыми ячейками.
    private fun feedBuffer(frags: List<LabelBuffer.Fragment>) {
        if (!NiimbotPrinter.get().connected) {
            Toast.makeText(this, "Принтер не подключён", Toast.LENGTH_LONG).show()
            return
        }
        if (frags.isEmpty()) {
            Toast.makeText(this, "Нечего печатать", Toast.LENGTH_SHORT).show()
            return
        }
        val queue = ArrayDeque(frags)
        var fed = 0
        fun step() {
            if (queue.isEmpty()) {
                val rest = frags.size - fed
                LabelBuffer.flush(true) {
                    LabelRenderer.renderFragment20x14(it.texts, it.qr)
                }?.let { sheet ->
                    printBitmapDirect(sheet, "Последний лист: $rest этикеток + пустые ячейки")
                } ?: run {
                    Toast.makeText(this, "Напечатано: $fed этикеток", Toast.LENGTH_SHORT).show()
                }
                return
            }
            val f = queue.removeFirst()
            fed++
            val sheet = LabelBuffer.add(f) {
                LabelRenderer.renderFragment20x14(it.texts, it.qr)
            }
            if (sheet == null) {
                step()
            } else {
                printBitmapDirect(sheet, "Лист напечатан (10 этикеток, резать 2×5)") { step() }
            }
        }
        step()
    }

    private fun printBitmapDirect(bmp: Bitmap, okMsg: String, onDone: (() -> Unit)? = null) {
        NiimbotPrinter.get().printBitmap(bmp, 1, LabelSettings.density(this)) { err ->
            mainHandler.post {
                if (err != null) {
                    Toast.makeText(this, "Ошибка печати: $err", Toast.LENGTH_LONG).show()
                    LabelBuffer.clear() // сброс буфера при ошибке
                } else {
                    Toast.makeText(this, okMsg, Toast.LENGTH_SHORT).show()
                    onDone?.invoke()
                }
            }
        }
    }

    // ---------- печать из файла ППК/КС ----------

    private fun allTables(): List<Triple<File, File, Int>> {
        val root = getExternalFilesDir(null) ?: filesDir
        val out = mutableListOf<Triple<File, File, Int>>()
        root.listFiles { f -> f.isDirectory && f.name != "export" }
            ?.sortedWith { a, b -> naturalCompare(a.name, b.name) }
            ?.forEach { folder ->
                folder.listFiles { f -> f.isFile && f.name.endsWith(".csv") }
                    ?.sortedWith { a, b -> naturalCompare(a.nameWithoutExtension, b.nameWithoutExtension) }
                    ?.forEach { t -> out.add(Triple(folder, t, parseSlots(t).size)) }
            }
        return out
    }

    private fun parseSlots(file: File): List<Triple<Int, String, String>> {
        val out = mutableListOf<Triple<Int, String, String>>()
        try {
            var section = "DEVICES"
            var headerSeen = false
            file.readLines().forEach { line ->
                val t = line.trim()
                when {
                    t.startsWith("#GROUPS") -> { section = "GROUPS"; return@forEach }
                    t.startsWith("#DEVICES") -> { section = "DEVICES"; return@forEach }
                    t.isEmpty() -> return@forEach
                }
                if (section == "GROUPS") return@forEach
                val p = t.split(";")
                if (p[0].trim() == "№") { headerSeen = true; return@forEach }
                val num = p[0].trim().toIntOrNull() ?: return@forEach
                val type: String
                val serial: String
                when {
                    headerSeen && p.size >= 5 -> { type = p[1].trim(); serial = p[3].trim() }
                    p.size >= 6 -> { type = p[4].trim(); serial = p[5].trim() }
                    p.size >= 3 -> { type = p[1].trim(); serial = p[2].trim() }
                    else -> return@forEach
                }
                if (serial.isNotBlank()) out.add(Triple(num, type, serial))
            }
        } catch (_: Exception) {}
        return out.sortedBy { it.first }
    }

   // Выбор ППК/КС для печати из файла.
    // custom — подпись пользователя из локального диалога; она живёт
    // только в цепочке вызовов до интента в MainActivity (см. chooseSlots).
    private fun pickFile(custom: String) {
        val tables = allTables()
        if (tables.isEmpty()) {
            Toast.makeText(this, "Нет ни одной ППК/КС в хранилище приложения", Toast.LENGTH_LONG).show()
            return
        }
        val names = tables.map { (f, t, n) -> "${f.name} / ${t.nameWithoutExtension} (слотов: $n)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Выберите ППК/КС")
            .setItems(names) { _, which -> chooseSlots(tables[which].second, custom) }
            .setNegativeButton("Отмена", null)
            .show()
    }

        private fun chooseSlots(file: File, custom: String) {
        val slots = parseSlots(file)
        if (slots.isEmpty()) {
            Toast.makeText(this, "В файле нет заполненных слотов", Toast.LENGTH_LONG).show()
            return
        }
        val labels = slots.map { (num, type, serial) ->
            "$num — $type${if (serial.isNotBlank()) " ($serial)" else ""}"
        }.toTypedArray()
        val checked = BooleanArray(slots.size) { true }
        AlertDialog.Builder(this)
            .setTitle("Слоты для печати (${slots.size})")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Печатать") { _, _ ->
                val nums = slots.filterIndexed { i, _ -> checked[i] }.map { it.first }.toSet()
                if (nums.isEmpty()) {
                    Toast.makeText(this, "Ничего не выбрано", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                // Печать через MainActivity: состав наклейки собирается той же
                // composedLabelFor, что и в автоматизированном режиме.
                //
                // P2 ревью: вместе с путём и номерами едет и подпись.
                // Пустая строка — легитимное значение («подписи нет»):
                // в MainActivity она применится как пустая CUSTOM, как и раньше.
                // Режим печати дополнительно не передаём: состав и размер
                // живут в LabelSettings (глобальные настройки), они до
                // MainActivity доезжают сами и не теряются.
                val i = Intent(this, MainActivity::class.java)
                    .putExtra("PRINT_TABLE_PATH", file.absolutePath)
                    .putExtra("PRINT_SLOTS", nums.toIntArray())
                    .putExtra("PRINT_TEXT", custom)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                startActivity(i)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }


    private fun printSelectedSlots(
        ppkName: String,
        slots: List<Triple<Int, String, String>>,
        useBuffer: Boolean,
        custom: String
    ) {
        if (!NiimbotPrinter.get().connected) {
            Toast.makeText(this, "Принтер не подключён", Toast.LENGTH_LONG).show()
            return
        }
        fun go() = feedSlots(ppkName, slots, useBuffer, custom)
        if (useBuffer && LabelBuffer.size > 0) {
            AlertDialog.Builder(this)
                .setTitle("Буфер не пуст")
                .setMessage("В буфере ${LabelBuffer.size} фрагментов. Очистить перед печатью файла?")
                .setPositiveButton("Очистить и печатать") { _, _ -> LabelBuffer.clear(); go() }
                .setNegativeButton("Печатать поверх") { _, _ -> go() }
                .setNeutralButton("Отмена", null)
                .show()
        } else go()
    }

    private fun feedSlots(
        ppkName: String,
        slots: List<Triple<Int, String, String>>,
        useBuffer: Boolean,
        custom: String
    ) {
        val parts = LabelSettings.parts(this)
        val fragOf: (Triple<Int, String, String>) -> LabelBuffer.Fragment = { (num, type, serial) ->
            val texts = mutableListOf<String>()
var qr: String? = null

val partsList = mutableListOf<String>() // собираем все текстовые части в один список

for (p in parts) when (p) {
    LabelPart.SLOT -> partsList.add(num.toString())
    LabelPart.TYPE -> if (type.isNotBlank()) partsList.add(type)
    LabelPart.PPK -> partsList.add(ppkName)
    LabelPart.QR_SERIAL -> if (qr == null) qr = serial
    LabelPart.QR_HEX -> if (qr == null) qr = serial.uppercase()
    LabelPart.SERIAL -> partsList.add(serial)
    LabelPart.CUSTOM -> if (custom.isNotBlank()) partsList.add(custom)
    else -> {}
}

// Склеиваем все части в одну строку с точкой-разделителем
val fullText = partsList.joinToString(separator = ".")
texts.add(fullText)
            LabelBuffer.Fragment(texts, qr)
        }

        // Прямая печать только когда буфер не выбран и слот один
        if (!useBuffer && slots.size == 1) {
            val f = fragOf(slots[0])
            if (f.qr == null && f.texts.isEmpty()) {
                Toast.makeText(this, "Состав наклейки пуст — проверьте настройки", Toast.LENGTH_LONG).show()
                return
            }
            printBitmapDirect(
                LabelRenderer.render(LabelSettings.size(this), f.texts, f.qr),
                "Наклейка напечатана"
            )
            return
        }
        if (useBuffer) {
            feedBuffer(slots.map(fragOf))
        } else {
            // Прямая печать нескольких слотов: по одному, строго последовательно
            val it = slots.iterator()
            fun next() {
                if (!it.hasNext()) return
                val f = fragOf(it.next())
                if (f.qr == null && f.texts.isEmpty()) { next(); return }
                printBitmapDirect(
                    LabelRenderer.render(LabelSettings.size(this), f.texts, f.qr),
                    "Наклейка напечатана"
                ) { next() }
            }
            next()
        }
    }
}
