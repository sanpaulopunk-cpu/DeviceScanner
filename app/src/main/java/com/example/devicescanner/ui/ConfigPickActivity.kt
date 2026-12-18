package com.example.devicescanner.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.data.PpkNetwork
import com.example.devicescanner.data.UsoConfigParser
import com.example.devicescanner.data.UsoEntry
import java.io.File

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

    // Рекурсивный обход папки приложения: конфигурации и в подпапках (export).
    // Логи и служебные файлы в список не попадают.
    private fun collectConfigs(dir: File, out: MutableList<File>) {
        dir.listFiles()?.forEach { f ->
            when {
                f.isDirectory -> collectConfigs(f, out)
                (f.extension == "json" || f.extension == "txt") &&
                        !f.name.startsWith("crash_log") -> out.add(f)
            }
        }
    }

    private fun showFiles() {
        val root = getExternalFilesDir(null) ?: return
        val all = mutableListOf<File>()
        collectConfigs(root, all)

        // Показываем только то, что разборщик понимает.
        // Старые выгрузки (устаревший формат) молча скрываем
        val hidden = mutableListOf<String>()
        val visible = mutableListOf<File>()
        all.sortedByDescending { it.lastModified() }.forEach { f ->
            val ok = try {
                UsoConfigParser.parse(f.readText()) != null
            } catch (_: Exception) { false }
            if (ok) visible.add(f) else hidden.add(f.name)
        }

        visible.forEach { f ->
            // Путь, если файл лежит в подпапке (например, export/…)
            val rel = f.absolutePath.removePrefix(root.absolutePath).trimStart('/')
            val sub = if (rel.contains("/")) "$rel\n" else ""
            val item = TextView(this)
            item.text = "📁 ${f.name}\n$sub${java.text.SimpleDateFormat(
                "dd.MM HH:mm", java.util.Locale.getDefault()
            ).format(java.util.Date(f.lastModified()))}"
            item.textSize = 16f
            item.setPadding(0, 32, 0, 32)
            item.setOnClickListener { loadAndPreview(f.readText()) }
            listContainer.addView(item)
        }

        if (visible.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "Читаемых файлов нет"
                textSize = 14f
                setPadding(0, 24, 0, 24)
            })
        } else if (hidden.isNotEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "Скрыто устаревших файлов: ${hidden.size}"
                textSize = 13f
                setPadding(0, 16, 0, 8)
            })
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
            Toast.makeText(this, "В конфигурации нет привязанных УСО", Toast.LENGTH_LONG).show()
            return
        }

        // Предпросмотр: слот, имя, тип, серийник
        val preview = devices.joinToString("\n") {
            "слот ${it.slot}: ${it.name.ifEmpty { "(без имени)" }} — тип ${it.devType}, S/N ${it.serialHex}"
        }
        AlertDialog.Builder(this)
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
