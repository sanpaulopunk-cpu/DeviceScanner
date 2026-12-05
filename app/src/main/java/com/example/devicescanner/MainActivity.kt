package com.example.devicescanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.inputmethod.InputMethodManager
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

    // одна строка таблицы: порядковый номер, тип устройства, серийный номер
    data class DeviceRow(val num: Int, val type: String, val serial: String)

    private lateinit var previewView: PreviewView
    private lateinit var resultText: TextView
    private lateinit var tableButton: Button

    private val rows = mutableListOf<DeviceRow>()
    private var lastType = ""
    private var lastSerial = ""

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

        // клик по плашке открывает отсканированную ссылку в браузере
        resultText.setOnClickListener {
            resultText.tag?.let { url ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url as String)))
            }
        }

        // просмотр накопленной таблицы
        tableButton.setOnClickListener { showTable() }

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

    // скачивание и разбор страницы — выполняется в фоновом потоке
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

                val deviceType = doc.selectFirst("h6.text-light-gray")?.text().orEmpty()
                val serial = doc.selectFirst("div.text-light-gray")?.text().orEmpty()
                    .removePrefix("HEX: ")
                    .trim()

                runOnUiThread {
                    resultText.text = buildString {
                        appendLine(url)
                        if (deviceType.isNotEmpty()) {
                            appendLine("Тип устройства: $deviceType")
                        } else {
                            appendLine("Тип устройства: не найден")
                        }
                        if (serial.isNotEmpty()) {
                            appendLine("Серийный номер: $serial")
                        } else {
                            appendLine("Серийный номер: не найден")
                        }
                    }.trimEnd()

                    // если оба поля найдены — предлагаем занести в таблицу
                    if (deviceType.isNotEmpty() && serial.isNotEmpty()) {
                        lastType = deviceType
                        lastSerial = serial
                        askRowNumber()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    resultText.text = "Ошибка загрузки страницы: ${e.message ?: "нет соединения"}"
                }
            }
        }
    }

    // выбор порядкового номера строки: 1..255, без занятых номеров и дублей серийника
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
            .setMessage("Тип: $lastType\nСерийный: $lastSerial\n\nВведите порядковый номер (1–255):")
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
                    rows.any { it.serial == lastSerial } -> {
                        Toast.makeText(
                            this,
                            "Серийный номер $lastSerial уже в таблице (строка ${rows.first { it.serial == lastSerial }.num})",
                            Toast.LENGTH_LONG
                        ).show()
                        dialog.dismiss()
                    }
                    else -> {
                        rows.add(DeviceRow(num, lastType, lastSerial))
                        rows.sortBy { it.num }
                        Toast.makeText(this, "Записано в строку $num", Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    }
                }
            }
        }
        dialog.show()
    }

    // таблица накопленных записей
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
            appendLine(" №  | Тип        | Серийный")
            appendLine("----+------------+-----------")
            rows.forEach { r ->
                appendLine("%3d | %-10s | %s".format(r.num, r.type, r.serial))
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

    override fun onDestroy() {
        super.onDestroy()
        analyzerExecutor.shutdown()
        scanner.close()
    }
}
