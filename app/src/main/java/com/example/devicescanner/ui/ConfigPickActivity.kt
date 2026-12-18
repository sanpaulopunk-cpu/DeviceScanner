package com.example.devicescanner.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.data.UsoConfigParser
import com.example.devicescanner.data.UsoEntry
import com.example.devicescanner.data.PpkNetwork
import org.json.JSONObject

class ConfigPickActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout
    private var pendingUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 32)
        }
        scroll.addView(listContainer)
        setContentView(scroll)

        val importBtn = TextView(this).apply {
            text = "＋ Импортировать файл конфигурации"
            textSize = 16f
            setPadding(0, 24, 0, 24)
            setOnClickListener {
                startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }, REQ_PICK)
            }
        }
        listContainer.addView(importBtn)
        showFiles()
    }

    private fun showFiles() {
        val dir = getExternalFilesDir(null) ?: return
        dir.listFiles { f -> f.extension == "json" || f.extension == "txt" }
            ?.sortedByDescending { it.lastModified() }
            ?.forEach { f ->
                TextView(this).apply {
                    text = "📁 ${f.name}\n${java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(f.lastModified()))}"
                    textSize = 16f
                    setPadding(0, 32, 0, 32)
                    setOnClickListener { loadAndPreview(f.readText()) }
                }.also { listContainer.addView(it) }
            }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK) {
            pendingUri = data?.data
            pendingUri?.let { uri ->
                contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                    loadAndPreview(it.readText())
                }
            }
        }
    }

    private fun loadAndPreview(text: String) {
        val parsed = UsoConfigParser.parse(text)
        if (parsed == null) {
            Toast.makeText(this, "Не удалось разобрать конфигурацию", Toast.LENGTH_LONG).show()
            return
        }
        val (ppkName, devices) = parsed
        if (devices.isEmpty()) {
            Toast.makeText(this, "Точек ППК/КС не найдено", Toast.LENGTH_SHORT).show()
            return
        }

        // Предпросмотр: слот, имя, тип, серийник
        val preview = devices.joinToString("\n") {
            "слот ${it.slot}: ${it.name.ifEmpty { "(без имени)" }} — тип ${it.devType}, S/N ${it.serialHex}"
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("$ppkName: ${devices.size} устройств")
            .setTitle("$ppkName: ${devices.size} устройств")
            .setMessage(preview)
            .setPositiveButton("Залить") { _, _ -> startWrite(devices) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun startWrite(devices: List<UsoEntry>) {
        val writer = com.example.devicescanner.data.UsoConfigWriter(
            onProgress = { done, total ->
                runOnUiThread {
                    title = "Заливка: $done из $total"
        }
            },
            onError = { msg ->
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
            }
        )
        writer.writeUso(devices, socketFactory = PpkNetwork.network?.socketFactory)
    }

    companion object { private const val REQ_PICK = 101 }
}
