package com.example.devicescanner

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.ui.WifiConnectActivity
import com.example.devicescanner.ui.printer.PrinterActivity

class MenuActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        setContentView(root)

        val title = TextView(this).apply {
            text = "АПС Рубетек"
            textSize = 22f
            setPadding(0, 0, 0, 32)
        }
        root.addView(title)

        val btnConnections = Button(this).apply {
            text = "Подключения"
            textSize = 16f
            setOnClickListener { showConnectionsMenu() }
        }
        root.addView(btnConnections)

        val btnPnr = Button(this).apply {
            text = "ПНР"
            textSize = 16f
            setOnClickListener { open(MainActivity::class.java) }
        }
        root.addView(btnPnr)
    }

    private fun showConnectionsMenu() {
        val options = arrayOf("Bluetooth (принтер)", "Wi-Fi (ППК/КС)")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Подключения")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> open(PrinterActivity::class.java)
                    1 -> open(WifiConnectActivity::class.java)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun open(cls: Class<*>) {
        try {
            startActivity(Intent(this, cls))
        } catch (e: Exception) {
            try {
                java.io.File(getExternalFilesDir(null), "crash_log.txt")
                    .appendText("${java.util.Date()}: ${e.stackTraceToString()}\n\n")
            } catch (_: Exception) {}
            Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
