package com.example.devicescanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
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

    private lateinit var previewView: PreviewView
    private lateinit var resultText: TextView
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

        // клик по плашке открывает отсканированную ссылку в браузере
        resultText.setOnClickListener {
            resultText.tag?.let { url ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url as String)))
            }
        }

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

                // тип устройства: <h6 class="text-light-gray font-weight-normal ...">КС-02-250</h6>
                val deviceType = doc.selectFirst("h6.text-light-gray")?.text().orEmpty()

                // серийный номер: <div class="div text-light-gray">HEX: ff88bf8b</div>
                val serial = doc.selectFirst("div.text-light-gray")?.text().orEmpty()
                    .removePrefix("HEX: ")
                    .trim()

                val text = buildString {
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

                runOnUiThread { resultText.text = text }
            } catch (e: Exception) {
                runOnUiThread {
                    resultText.text = "Ошибка загрузки страницы: ${e.message ?: "нет соединения"}"
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        analyzerExecutor.shutdown()
        scanner.close()
    }
}
