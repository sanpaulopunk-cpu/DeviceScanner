package com.example.devicescanner.data

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.example.devicescanner.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

// Проверка обновлений через GitHub Releases
// Приложение при запуске спрашивает последний релиз, сравнивает номер
// сборки со своей плашкой и предлагает установить, если есть новее
object Updater {

    // ← ЗАМЕНИ на реальный путь репозитория: владелец/имя
    private const val REPO = "sanpaulopunk-cpu/DeviceScanner"

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    // Номер сборки из строки вида "1.0-b405" или тега "b406" → 405/406
    private fun buildNumber(s: String): Int =
        Regex("b(\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    // Принимаем любой экран приложения (стартовый, главный, будущие) —
    // проверка обновлений не привязана к конкретной активности
    fun check(activity: AppCompatActivity) {
        val prefs = activity.getSharedPreferences("updater", Context.MODE_PRIVATE)
        val current = maxOf(
            buildNumber(BuildConfig.VERSION_NAME),
            prefs.getInt("lastSeen", 0)
        )
        Thread {
            try {
                val req = Request.Builder()
                    .url("https://api.github.com/repos/$REPO/releases/latest")
                    .header("Accept", "application/vnd.github+json")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@Thread
                    val json = JSONObject(resp.body!!.string())
                    val tag = json.optString("tag_name")
                    val remote = buildNumber(tag)
                    if (remote <= current) return@Thread
                    var apkUrl: String? = null
                    val assets = json.getJSONArray("assets")
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.getString("name").endsWith(".apk"))
                            apkUrl = a.getString("browser_download_url")
                    }
                    apkUrl ?: return@Thread
                    activity.runOnUiThread {
                        AlertDialog.Builder(activity)
                            .setTitle("Доступна новая сборка")
                            .setMessage(
                                "Установить $tag?\n" +
                                        "Сейчас на телефоне: ${BuildConfig.VERSION_NAME}"
                            )
                            .setPositiveButton("Установить") { _, _ ->
                                prefs.edit().putInt("lastSeen", remote).apply()
                                download(activity, apkUrl)
                            }
                            .setNegativeButton("Позже", null)
                            .show()
                    }
                }
            } catch (_: Exception) {
                // нет сети или API недоступен — просто пропускаем проверку
            }
        }.start()
    }

    private fun download(activity: AppCompatActivity, url: String) {
        Toast.makeText(activity, "Скачиваю обновление…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val req = Request.Builder().url(url).build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
                    val tmp = File(activity.cacheDir, "update.apk")
                    resp.body!!.byteStream().use { ins ->
                        tmp.outputStream().use { ins.copyTo(it) }
                    }
                    activity.runOnUiThread { install(activity, tmp) }
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(
                        activity,
                        "Обновление не скачалось: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun install(activity: AppCompatActivity, apk: File) {
        val uri = FileProvider.getUriForFile(
            activity, "${activity.packageName}.fileprovider", apk
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(activity, "Не удалось открыть установщик: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
