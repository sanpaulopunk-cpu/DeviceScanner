package com.example.devicescanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    // Одна строка таблицы: порядковый номер, тип устройства, HEX‑номер
    data class DeviceRow(val num: Int, val type: String, val hex: String)

    private lateinit var previewView: PreviewView
    private lateinit var resultText: TextView
    private lateinit var tableButton: Button
    private lateinit var filesButton: Button

    private val rows = mutableListOf<DeviceRow>()
    private var lastType = ""
    private var lastHex = ""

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        previewView = findViewById(R.id.previewView)
        resultText = findViewById(R.id.resultText)
        tableButton = findViewById(R.id.tableButton)
        filesButton = findViewById(R.id.filesButton)

        // Клик по плашке открывает отсканированную ссылку в браузере
        resultText.setOnClickListener {
            resultText.tag?.let { url ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url as String)))
            }
        }

        // Просмотр накопленной таблицы
        tableButton.setOnClickListener { showTable() }

        // Менеджер файлов для сохранения и загрузки таблиц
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
                .also { it.setAnalyzer(analyzerExecutor) { proxy ->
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
} }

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

            // Поиск HEX‑номера по тексту «HEX:»
            var hex = ""
            val text = doc.text()
            val hexPattern = "HEX:\\s*([a-fA-F0-9]+)".toRegex()
            val match = hexPattern.find(text)
            if (match != null) {
                hex = match.groupValues[1]
            }

            runOnUiThread {
                resultText.text = buildString {
                    appendLine(url)
            if (deviceType.isNotEmpty()) {
                appendLine("Тип устройства: $deviceType")
            } else {
                appendLine("Тип устройства: не найден")
            }
            if (hex.isNotEmpty()) {
                appendLine("HEX‑номер: $hex")
            } else {
                appendLine("HEX‑номер: не найден")
            }
        }.trimEnd()

        if (deviceType.isNotEmpty() && hex.isNotEmpty()) {
            lastType = deviceType
            lastHex = hex
            askRowNumber()
        }
    } catch (e: Exception) {
        runOnUiThread {
            resultText.text = "Ошибка загрузки страницы: ${e.message ?: "нет соединения"}"
        }
    }
}
}

// Выбор порядкового номера строки: 1..255, без занятых номеров и дублей HEX
private fun askRowNumber() {
    val input = EditText(this).apply {
        inputType = android.text.InputType.TYPE_CLASS_NUMBER
        hint = "1–255"
        setSingleLine(true)
    }
    val container = android.widget.FrameLayout(this).apply {
        setPadding(64, 24, 64, 0)
        addView(input)
    }

    val dialog = AlertDialog.Builder(this)
        .setTitle("Номер строки в таблице")
        .setMessage("Тип: $lastType\nHEX‑номер: $lastHex\n\nВведите порядковый номер (1–255):")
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
        rows.any { it.hex == lastHex } -> {
            Toast.makeText(
                this,
                "HEX‑номер $lastHex уже в таблице (строка ${rows.first { it.hex == lastHex }.num})",
                Toast.LENGTH_LONG
            ).show()
            dialog.dismiss()
        }
        else -> {
            rows.add(DeviceRow(num, lastType, lastHex))
            rows.sortBy { it.num }
            Toast.makeText(this, "Записано в строку $num", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
    }
}
dialog.show()
}

// Таблица накопленных записей
private fun showTable() {
    if (rows.isEmpty()) {
        AlertDialog.Builder(this)
            .setTitle("Таблица")
            .setMessage("Пока пусто — отсканируйте устройство")
            .setPositiveButton("Закрыть", null)
            .show()
        return
    }
    val text = buildString {
        appendLine(" №  | Тип        | HEX‑номер")
        appendLine("----+------------+-----------")
        rows.forEach { r ->
            appendLine("%3d | %-10s | %s".format(r.num, r.type, r.hex))
        }
        appendLine()
        appendLine("Всего записей: ${rows.size} (свободно ${255 - rows.size})")
    }.trimEnd()
    AlertDialog.Builder(this)
        .setTitle("Таблица устройств")
        .setMessage(text)
        .setPositiveButton("Закрыть", null)
        .show()
}

// Менеджер файлов — папки и таблицы
private fun showFileManager() {
    // Здесь будет логика работы с папками и таблицами (как в предыдущем ответе)
    Toast.makeText(this, "Менеджер файлов пока не реализован", Toast.LENGTH_SHORT).show()
}

override fun onDestroy() {
    super.onDestroy()
    analyzerExecutor.shutdown()
    scanner.close()
}
}
