package com.example.devicescanner
package com.example.devicescanner

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.ui.WifiConnectActivity

class MenuActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_menu)

        findViewById<Button>(R.id.apsButton).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
        }

        findViewById<Button>(R.id.btnWriteUso).setOnClickListener {
            try {
                startActivity(Intent(this, WifiConnectActivity::class.java))
            } catch (e: Exception) {
                try {
                    java.io.File(getExternalFilesDir(null), "crash_log.txt")
                        .appendText("${java.util.Date()}: ${e.stackTraceToString()}\n\n")
                } catch (_: Exception) {}
                Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
