package com.example.devicescanner.data

import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.example.devicescanner.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** PRIME only. Never offer the stable DeviceScanner APK or server artifacts. */
object Updater {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()
    private val downloading = AtomicBoolean()
    private var lastAuto: Long? = null
    private var checking = false
    private var requester: AppCompatActivity? = null
    private var showResult = false

    /** Called on the main thread. A manual tap can join a pending automatic check. */
    fun check(activity: AppCompatActivity, manual: Boolean = false) {
        if (activity.packageName != "com.example.devicescanner.primepilot") return
        val current = PrimeRelease.installed(BuildConfig.VERSION_NAME)
        if (current == null) {
            if (manual) message(activity, "У этой сборки нет номера GitHub.")
            return
        }
        if (downloading.get()) {
            if (manual) message(activity, "Загрузка PRIME уже идёт.")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (!manual && !checking && lastAuto?.let { now - it < 300_000 } == true) return
        if (manual) message(activity, "Проверяю обновления PRIME…")
        requester = activity
        showResult = showResult || manual
        if (checking) return
        checking = true
        lastAuto = now
        Thread {
            val result = runCatching { latest() }
            activity.runOnUiThread {
                val screen = requester
                val visible = showResult
                checking = false
                requester = null
                showResult = false
                if (screen == null || screen.isFinishing || screen.isDestroyed) return@runOnUiThread
                val candidate = result.getOrNull()
                when {
                    result.isFailure -> if (visible) {
                        val failure = result.exceptionOrNull()
                        val detail = if (failure is FeedError) failure.message else
                            "Нет связи с GitHub. Проверьте доступ в интернет."
                        message(screen, "Проверка PRIME не удалась. $detail")
                    }
                    candidate == null -> if (visible) message(screen, "Пока нет доступных сборок PRIME в GitHub.")
                    candidate.number <= current -> if (visible)
                        message(screen, "Установлена версия PRIME b$current. Новых версий нет.")
                    else -> AlertDialog.Builder(screen)
                        .setTitle("Обновление PRIME ПНР")
                        .setMessage("Установлена b$current. Скачать и установить b${candidate.number}?")
                        .setPositiveButton("Установить") { _, _ -> download(screen, candidate) }
                        .setNegativeButton("Позже", null)
                        .show()
                }
            }
        }.start()
    }

    private class FeedError(reason: String) : IOException(reason)

    private fun latest(): PrimeRelease? {
        // Skip unrelated stable releases, even after long gaps between pilot builds.
        for (page in 1..8) {
            val request = Request.Builder()
                .url("https://api.github.com/repos/${PrimeRelease.REPO}/releases?per_page=50&page=$page")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "PRIME-PNR-Android")
                .build()
            val releases = http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw FeedError("GitHub вернул HTTP ${response.code}. Повторите позже.")
                JSONArray(response.body?.string() ?: throw FeedError("Пустой ответ GitHub."))
            }
            val candidates = mutableListOf<PrimeRelease>()
            for (i in 0 until releases.length()) {
                val entry = releases.getJSONObject(i)
                val tag = entry.optString("tag_name")
                if (!entry.optBoolean("prerelease") || entry.optBoolean("draft", true) || !tag.startsWith("prime-b")) continue
                val assets = entry.optJSONArray("assets") ?: continue
                for (j in 0 until assets.length()) {
                    val asset = assets.getJSONObject(j)
                    val value = PrimeRelease.parse(tag, entry.optBoolean("prerelease"), entry.optBoolean("draft", true),
                        asset.optString("name"), asset.optString("browser_download_url"), asset.optString("digest"))
                    if (value != null) candidates.add(value)
                }
            }
            candidates.maxByOrNull { it.number }?.let { return it }
            if (releases.length() < 50) return null
        }
        return null
    }

    private fun message(activity: AppCompatActivity, text: String) =
        Toast.makeText(activity.applicationContext, text, Toast.LENGTH_LONG).show()

    @Suppress("DEPRECATION")
    private fun verify(activity: AppCompatActivity, apk: File, release: PrimeRelease) {
        val pm = activity.packageManager
        val flags = PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(activity.packageName, flags)
        val candidate = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw IOException("Некорректный APK")
        val signers = installed.signatures?.toSet().orEmpty()
        if (signers.isEmpty() || candidate.signatures?.toSet() != signers ||
            candidate.packageName != activity.packageName ||
            PrimeRelease.installed(candidate.versionName.orEmpty()) != release.number) {
            throw IOException("Подпись, пакет или номер APK не совпали")
        }
    }

    private fun download(activity: AppCompatActivity, release: PrimeRelease) {
        if (!downloading.compareAndSet(false, true)) return
        message(activity, "Загружаю PRIME b${release.number}…")
        Thread {
            val target = File(activity.cacheDir, "prime-b${release.number}.apk")
            try {
                val request = Request.Builder().url(release.url).build()
                val md = MessageDigest.getInstance("SHA-256")
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val stream = response.body?.byteStream() ?: throw IOException("Пустой ответ")
                    target.outputStream().use { output ->
                        val buffer = ByteArray(32768)
                        var total = 0L
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > 128L * 1024 * 1024) throw IOException("Слишком большой файл")
                            md.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                    }
                }
                val digest = md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                if ("sha256:$digest" != release.digest) throw IOException("Контрольная сумма APK не совпала")
                verify(activity, target, release)
                activity.runOnUiThread {
                    try {
                        if (activity.isFinishing || activity.isDestroyed) {
                            message(activity, "Для повторной установки нажмите номер версии PRIME.")
                            return@runOnUiThread
                        }
                        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", target)
                        activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, "application/vnd.android.package-archive")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        })
                    } catch (_: Exception) {
                        message(activity, "Не удалось открыть установщик. Проверьте разрешение на установку приложений.")
                    }
                }
            } catch (e: Exception) {
                target.delete()
                activity.runOnUiThread { message(activity, "Обновление не установлено. ${e.message}") }
            } finally {
                downloading.set(false)
            }
        }.start()
    }
}
