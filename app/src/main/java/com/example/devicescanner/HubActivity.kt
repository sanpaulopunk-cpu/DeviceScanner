package com.example.devicescanner

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.data.Updater

class HubActivity : AppCompatActivity() {

    private var versionTapCount = 0
    private var versionTapTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(16))
        }
        setContentView(root)

        val center = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(center)

        val apsButton = Button(this).apply {
            text = "АПС Рубетек"
            isAllCaps = false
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

        showVersionLabel()
        Updater.check(this)
    }

    private fun px(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    // Плашка с версией сборки в правом верхнем углу. 5 тапов за 2 сек ->
    // сброс памяти об обновлении и повторная проверка (как на главном экране)
    private fun showVersionLabel() {
        val root = findViewById<ViewGroup>(android.R.id.content)
        val versionView = TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME}"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(px(8), px(4), px(8), px(4))
            background = GradientDrawable().apply {
                setColor(Color.argb(90, 0, 0, 0))
                cornerRadius = px(8).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.END
                setMargins(0, px(8), px(8), 0)
            }
            setOnClickListener {
                val now = System.currentTimeMillis()
                if (now - versionTapTime > 2000) versionTapCount = 0
                versionTapTime = now
                versionTapCount++
                if (versionTapCount >= 5) {
                    versionTapCount = 0
                    confirmUpdateReset()
                }
            }
        }
        root.addView(versionView)
    }

    private fun confirmUpdateReset() {
        AlertDialog.Builder(this)
            .setTitle("Сброс памяти обновления")
            .setMessage("Сбросить запись о найденном обновлении и запустить проверку заново?")
            .setPositiveButton("Сбросить") { _, _ ->
                getSharedPreferences("updater", MODE_PRIVATE)
                    .edit()
                    .putInt("lastSeen", 0)
                    .apply()
                Toast.makeText(this, "Память сброшена, проверяю обновление…", Toast.LENGTH_SHORT).show()
                Updater.check(this)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
