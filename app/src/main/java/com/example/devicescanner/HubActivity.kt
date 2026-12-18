package com.example.devicescanner

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class HubActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 48)
        }
        setContentView(root)

        // Версия и билд сверху справа
        val pm = packageManager.getPackageInfo(packageName, 0)
        val versionCode = if (android.os.Build.VERSION.SDK_INT >= 28) {
            pm.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pm.versionCode.toLong()
        }
        val versionLabel = TextView(this).apply {
            text = "v${pm.versionName} (${versionCode})"
            textSize = 13f
            gravity = android.view.Gravity.END
            setPadding(0, 0, 0, 24)
            // Долгое нажатие — сброс памяти версии прошивки (перенесу из SplashActivity в следующей сборке)
            setOnLongClickListener {
                Toast.makeText(this@HubActivity,
                    "Сброс версии прошивки подключим в следующей сборке",
                    Toast.LENGTH_SHORT).show()
                true
            }
        }
        root.addView(versionLabel)

        // Кнопка по центру экрана
        val center = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(center)

        val apsButton = Button(this).apply {
            text = "АПС Рубетек"
            textSize = 18f
            setOnClickListener {
                try {
                    startActivity(Intent(this@HubActivity, MenuActivity::class.java))
                } catch (e: Exception) {
                    try {
                        java.io.File(getExternalFilesDir(null), "crash_log.txt")
                            .appendText("${java.util.Date()}: ${e.stackTraceToString()}\n\n")
                    } catch (_: Exception) {}
                    Toast.makeText(this@HubActivity, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        center.addView(apsButton, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.CENTER
        ))
    }
}
