package com.example.devicescanner.ui.printer

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.devicescanner.R
import com.example.devicescanner.data.printer.LabelRenderer
import com.example.devicescanner.data.printer.LabelSettings
import com.example.devicescanner.data.printer.LabelPart
import com.example.devicescanner.data.printer.LabelSize
import com.example.devicescanner.data.printer.NiimbotPrinter

class PrinterActivity : AppCompatActivity(), NiimbotPrinter.Listener {

    private lateinit var status: TextView
    private lateinit var content: LinearLayout

    private val adapter: BluetoothAdapter? by lazy {
        (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
    }
    private val seen = mutableSetOf<String>()

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    private fun button(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.argb(115, 25, 25, 25))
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

    // ---------- сканирование ----------

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: return
            if (!seen.add(dev.address)) return
            content.addView(button(name) {
                adapter?.bluetoothLeScanner?.stopScan(this)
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
        if (scanner == null || !adapter!!.isEnabled) {
            Toast.makeText(this, "Bluetooth выключен", Toast.LENGTH_LONG).show()
            return
        }
        scanner.startScan(scanCb)
        content.addView(button("⟳ Обновить поиск") {
            scanner.stopScan(scanCb)
            startScan()
        })
    }

    // ---------- после подключения ----------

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
        startScan()
    }
    override fun onLog(line: String) { /* лог в консоль, при отладке — добавим вывод */ }

    // ---------- локальный режим ----------

    private fun localDialog() {
        val size = LabelSettings.size(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(8), px(20), 0)
        }

        box.addView(TextView(this).apply { text = "Размер этикетки" })
        val sizeGroup = RadioGroup(this)
        val sizeBtns = LabelSize.values().associateWith { rb ->
            RadioButton(this).apply { text = it.shortName; isChecked = it == size }
        }
        sizeBtns.forEach { (s, rb) -> sizeGroup.addView(rb) }
        box.addView(sizeGroup)

        box.addView(TextView(this).apply {
            text = "Источник надписей"; setPadding(0, px(10), 0, 0)
        })
        val srcGroup = RadioGroup(this)
        val rbRange = RadioButton(this).apply { text = "Диапазон номеров"; isChecked = true }
        val rbList = RadioButton(this).apply { text = "Список надписей (по одной на строку)" }
        srcGroup.addView(rbRange); srcGroup.addView(rbList)
        box.addView(srcGroup)

        val etFrom = EditText(this).apply { hint = "От (напр. 2.1)"; inputType = android.text.InputType.TYPE_CLASS_TEXT }
        val etTo = EditText(this).apply { hint = "До (напр. 2.134)"; inputType = android.text.InputType.TYPE_CLASS_TEXT }
        box.addView(etFrom); box.addView(etTo)

        val etList = EditText(this).apply {
            hint = "Каждая строка — отдельная этикетка (до 16 символов)"
            minLines = 4; gravity = Gravity.TOP
        }
        etList.visibility = android.view.View.GONE
        box.addView(etList)

        rbRange.setOnClickListener { etFrom.visibility = android.view.View.VISIBLE; etTo.visibility = android.view.View.VISIBLE; etList.visibility = android.view.View.GONE }
        rbList.setOnClickListener { etFrom.visibility = android.view.View.GONE; etTo.visibility = android.view.View.GONE; etList.visibility = android.view.View.VISIBLE }

        AlertDialog.Builder(this)
            .setTitle("Локальная печать")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Печатать") { _, _ ->
                val chosen = sizeBtns.entries.firstOrNull { it.value.isChecked }?.key
                    ?: LabelSize.S25x15
                LabelSettings.setSize(this, chosen)
                if (rbList.isChecked) {
                    val texts = etList.text.toString().lines()
                        .map { it.trim() }.filter { it.isNotEmpty() }
                    if (texts.any { it.length > 16 }) {
                        Toast.makeText(this, "Надписи длиннее 16 символов", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    printTexts(chosen, texts)
                } else {
                    val list = parseRange(etFrom.text.toString(), etTo.text.toString())
                    if (list == null) {
                        Toast.makeText(this, "Проверьте диапазон (максимум 250 этикеток)", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    printTexts(chosen, list)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // Диапазон «от 2.1 до 2.134»: шаг берём по разрядности «От» (0.001), максимум 250
    private fun parseRange(fromS: String, toS: String): List<String>? {
        val from = fromS.replace(",", ".").toDoubleOrNull() ?: return null
        val to = toS.replace(",", ".").toDoubleOrNull() ?: return null
        if (to < from) return null
        val dec = fromS.substringAfter(".", "").length.coerceIn(0, 3)
        val step = when (dec) { 0 -> 1.0; 1 -> 0.1; 2 -> 0.01; else -> 0.001 }
        val out = mutableListOf<String>()
        var v = from
        while (v <= to + 1e-9) {
            out.add(String.format(java.util.Locale.US, "%.${dec}f", v))
            if (out.size > 250) return null
            v = Math.round(v * 1000.0 + step * 1000.0) / 1000.0
        }
        return out
    }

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
                if (err != null) Toast.makeText(this, "Печать: $err", Toast.LENGTH_LONG).show()
                else { printed++; next() }
            }
        }
        next()
    }

    // ---------- автоматизированный режим: настройки ----------

    private fun automatedDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(8), px(20), 0)
        }

        box.addView(TextView(this).apply { text = "Размер этикетки" })
        val sizeGroup = RadioGroup(this)
        val current = LabelSettings.size(this)
        val sizeBtns = LabelSize.values().associateWith { rb ->
            RadioButton(this).apply { text = it.shortName; isChecked = it == current }
        }
        sizeBtns.forEach { (_, rb) -> sizeGroup.addView(rb) }
        box.addView(sizeGroup)

        // 4 строки состава с выбором части
        val currentParts = LabelSettings.parts(this).toMutableList()
        val partTitles = LabelPart.values().map { it.title }.toTypedArray()
        val partBtns = mutableListOf<Button>()
        for (i in 0 until 4) {
            val b = Button(this).apply {
                isAllCaps = false
                text = "Строка ${i + 1}: ${currentParts[i]?.title ?: "— пусто —"} ▾"
            }
            b.setOnClickListener {
                AlertDialog.Builder(this@PrinterActivity)
                    .setTitle("Строка ${i + 1}")
                    .setItems(partTitles + "— пусто —") { _, which ->
                        val p = if (which < partTitles.size) LabelPart.values()[which] else null
                        currentParts[i] = p
                        b.text = "Строка ${i + 1}: ${p?.title ?: "— пусто —"} ▾"
                    }
                    .show()
            }
            partBtns.add(b)
            box.addView(b)
        }

        box.addView(TextView(this).apply {
            text = "Печать после привязки УСО"; setPadding(0, px(10), 0, 0)
        })
        val autoGroup = RadioGroup(this)
        val modes = listOf("always" to "Всегда", "ask" to "Спрашивать", "never" to "Никогда")
        val modeBtns = modes.associateWith { (k, t) ->
            RadioButton(this).apply { text = t; isChecked = LabelSettings.autoMode(this@PrinterActivity) == k }
        }
        modeBtns.forEach { (_, rb) -> autoGroup.addView(rb) }
        box.addView(autoGroup)

        AlertDialog.Builder(this)
            .setTitle("Автоматизированный режим")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Сохранить") { _, _ ->
                LabelSettings.setSize(this, sizeBtns.entries.firstOrNull { it.value.isChecked }?.key ?: LabelSize.S25x15)
                LabelSettings.setParts(this, currentParts)
                LabelSettings.setAutoMode(this, modeBtns.entries.firstOrNull { it.value.isChecked }?.key?.first ?: "ask")
                Toast.makeText(this, "Настройки печати сохранены", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
