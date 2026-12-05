package com.example.devicescanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    data class DeviceRow(val num: Int, val type: String, val serial: String)

    companion object {
        const val MAX_FOLDERS = 10
        const val MAX_TABLES = 255
    }

    private lateinit var previewView: PreviewView
    private lateinit var resultText: TextView
    private lateinit var tableButton: Button
    private lateinit var filesButton: Button

    private val rows = mutableListOf<DeviceRow>()
    private var currentTable: File? = null

    private val analyzerExecutor = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .build()
    )

    // ---------- хранилище ----------

    private fun filesRoot(): File = getExternalFilesDir(null) ?: filesDir

    private fun allFolders(): List<File> =
        filesRoot().listFiles { f -> f.isDirectory }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()

    private fun allTables(): List<File> =
        allFolders().flatMap { folder ->
            folder.listFiles { f -> f.isFile && f.name.endsWith(".csv") }?.toList() ?: emptyList()
        }

    private fun saveCurrent() {
        val file = currentTable ?: return
        try {
            file.writeText(
                rows.sortedBy { it.num }
                    .joinToString("\n") { "${it.num};${it.type};${it.serial}" }
            )
        } catch (e: Exception) {
            Toast.makeText(this, "Ошибка сохранения: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun loadTable(file: File) {
        rows.clear()
        file.readLines().forEach { line ->
            val parts = line.split(";")
            if (parts.size >= 3) {
                val num = parts[0].trim().toIntOrNull() ?: return@forEach
                rows.add(DeviceRow(num, parts[1].trim(), parts[2].trim()))
            }
        }
        rows.sortBy { it.num }
        currentTable = file
        Toast.makeText(
            this,
            "Открыта таблица «${file.nameWithoutExtension}»: записей ${rows.size}",
            Toast.LENGTH_SHORT
        ).show()
    }

    // ---------- менеджер файлов ----------

    private fun showFileManager() {
        val folders = allFolders()
        val options = mutableListOf("＋ Создать папку")
        folders.forEach { options.add(it.name) }

        AlertDialog.Builder(this)
            .setTitle("Папки таблиц (${folders.size} из $MAX_FOLDERS)")
            .setItems(options.toTypedArray()) { _, which ->
                if (which == 0) createFolder() else showFolder(folders[which - 1])
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun askName(title: String, hint: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            setSingleLine(true)
            this.hint = hint
        }
        val container = FrameLayout(this).apply {
            setPadding(64, 24, 64, 0)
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
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun createFolder() {
        if (allFolders().size >= MAX_FOLDERS) {
            Toast.makeText(this, "Максимум $MAX_FOLDERS папок", Toast.LENGTH_LONG).show()
            return
        }
        askName("Новая папка", "Название папки") { name ->
            val clean = name.replace("/", "_").replace("\\", "_")
            val folder = File(filesRoot(), clean)
            if (folder.exists()) {
                Toast.makeText(this, "Папка «$clean» уже есть", Toast.LENGTH_SHORT).show()
                showFileManager()
            } else {
                folder.mkdirs()
                showFolder(folder)
            }
        }
    }

    private fun showFolder(folder: File) {
        val tables = folder.listFiles { f -> f.isFile && f.name.endsWith(".csv") }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()
        val options = mutableListOf("＋ Создать таблицу")
        tables.forEach { options.add(it.nameWithoutExtension) }

        AlertDialog.Builder(this)
            .setTitle("Папка «${folder.name}»: таблиц ${tables.size} из $MAX_TABLES всего")
            .setItems(options.toTypedArray()) { _, which ->
                if (which == 0) createTable(folder) else loadTable(tables[which - 1])
            }
            .setNegativeButton("Назад") { _, _ -> showFileManager() }
            .show()
    }

    private fun createTable(folder: File) {
        if (allTables().size >= MAX_TABLES) {
            Toast.makeText(this, "Достигнут максимум $MAX_TABLES таблиц", Toast.LENGTH_LONG).show()
            return
        }
        askName("Новая таблица", "Название таблицы") { name ->
            val clean = name.replace("/", "_").replace("\\", "_")
            val file = File(folder, "$clean.csv")
            if (file.exists()) {
                Toast.makeText(this, "Таблица «$clean» уже есть", Toast.LENGTH_SHORT).show()
            } else {
                file.createNewFile()
                rows.clear()
                currentTable = file
                saveCurrent()
                Toast.makeText(this, "Создана таблица «$clean»", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ---------- жизненный цикл и камера ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        previewView = findViewById(R.id.previewView)
        resultText = findViewById(R.id.resultText)
        tableButton = findViewById(R.id.tableButton)
        filesButton = findViewById(R.id.filesButton)

        resultText.setOnClickListener {
            resultText.tag?.let { url ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url as String)))
            }
        }

        tableButton.setOnClickListener { showTable() }
        filesButton.setOnClickListener { showFileManager() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 100)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                Toast.makeText(this, "Нет доступа к камере", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(analyzerExecutor) { proxy ->
                        val mediaImage = proxy.image
                        if (mediaImage != null) {
                            val input = InputImage.fromMediaImage(
                                mediaImage,
                                proxy.imageInfo.rotationDegrees
                            )
                            scanner.process(input)
                                .addOnSuccessListener { barcodes ->
                                    barcodes.firstOrNull()?.rawValue?.let { value ->
                                        runOnUiThread {
                                            resultText.tag = value
                                            resultText.text = "Загрузка данных…"
                                        }
                                        loadPage(value)
                                    }
                                }
                                .addOnCompleteListener { proxy.close() }
                        } else {
                            proxy.close()
                        }
                    }
                }

            provider.unbindAll()
            provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis
            )
        }, ContextCompat.getMainExecutor(this))
    }

    // Скачивание и разбор страницы — выполняется в фоновом потоке
    private fun loadPage(url: String) {
        if (!url.startsWith("http")) {
            runOnUiThread { resultText.text = url }
            return
        }
        analyzerExecutor.execute {
            try {
                val response = http.newCall(
                    Request.Builder().url(url).build()
                ).execute()
                val html = response.body?.string().orEmpty()
                response.close()

                val doc = Jsoup.parse(html, url)

                // Тип устройства: <h6 class="text-light-gray ...">КС-02-250</h6>
                val deviceType = doc.selectFirst("h6.text-light-gray")?.text().orEmpty()

                // Серийный номер (HEX): текст после "HEX:" без пробелов
                val hexPattern = "HEX:\\s*([a-fA-F0-9]+)".toRegex()
                val match = hexPattern.find(doc.text())
                val serial = match?.groupValues?.get(1).orEmpty()

                runOnUiThread {
                    resultText.text = buildString {
                        appendLine(url)
                        appendLine("Тип устройства: ${deviceType.ifEmpty { "не найден" }}")
                        appendLine("Серийный номер: ${serial.ifEmpty { "не найден" }}")
                    }.trimEnd()

                    if (deviceType.isNotEmpty() && serial.isNotEmpty()) {
                        askRowNumber(deviceType, serial)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    resultText.text = "Ошибка загрузки страницы: ${e.message ?: "нет соединения"}"
                }
            }
        }
    }

    // Выбор порядкового номера строки: 1..255, без занятых номеров и дублей HEX
    private fun askRowNumber(type: String, serial: String) {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "1–255"
            setSingleLine(true)
        }
        val container = FrameLayout(this).apply {
            setPadding(64, 24, 64, 0)
            addView(input)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Номер строки в таблице")
            .setMessage("Тип: $type\nСерийный: $serial\n\nВведите порядковый номер (1–255):")
            .setView(container)
            .setPositiveButton("Добавить", null)
            .setNegativeButton("Пропустить", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val num = input.text.toString().toIntOrNull()
                when {
                    num == null || num < 1 || num > 255 -> {
                        Toast.makeText(this, "Номер должен быть от 1 до 255", Toast.LENGTH_SHORT).show()
                    }
                    rows.any { it.num == num } -> {
                        Toast.makeText(this, "Номер $num уже занят. Выберите другой", Toast.LENGTH_SHORT).show()
                    }
                    rows.any { it.serial == serial } -> {
                        val existingRow = rows.first { it.serial == serial }
                        Toast.makeText(
                            this,
                            "Серийный номер уже в таблице (строка ${existingRow.num})",
                            Toast.LENGTH_LONG
                        ).show()
                        dialog.dismiss()
                    }
                    else -> {
                        rows.add(DeviceRow(num, type, serial))
                        rows.sortBy { it.num }
                        if (currentTable != null) {
                            saveCurrent()
                            Toast.makeText(
                                this,
                                "Записано в строку $num → «${currentTable!!.nameWithoutExtension}»",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(this, "Записано в строку $num. Выберите файл таблицы", Toast.LENGTH_LONG).show()
                            showFileManager()
                        }
                        dialog.dismiss()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showTable() {
        val header = currentTable?.let { "Таблица «${it.nameWithoutExtension}»" } ?: "Таблица не выбрана"
        if (rows.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(header)
                .setMessage("Пока пусто — отсканируйте устройство")
                .setPositiveButton("Закрыть", null)
                .show()
            return
        }

        val text = buildString {
            appendLine(" №  | Тип        | Серийный")
            appendLine("----+------------+-----------")
            rows.forEach { r ->
                appendLine("%3d | %-10s | %s".format(r.num, r.type, r.serial))
            }
            appendLine()
            appendLine("Всего записей: ${rows.size} (свободно ${255 - rows.size})")
        }.trimEnd()

        AlertDialog.Builder(this)
            .setTitle(header)
            .setMessage(text)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        analyzerExecutor.shutdown()
        scanner.close()
    }
}
