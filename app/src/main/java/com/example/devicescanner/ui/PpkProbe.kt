package com.example.devicescanner.data

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * Сверка прибора: подключается к WebSocket ППК и опрашивает serial-регистры
 * слотов УСО. Считает занятые слоты — узнаём, что перед нами живой прибор
 * и сколько УСО на нём записано.
 *
 * ВАЖНО: формат команды чтения — гипотеза {"addr":222,"read":<reg>}.
 * Если дамп покажет иной формат — правится одна строка в ask().
 */
class PpkProbe(
    private val host: String = "192.168.4.1",
    private val port: Int = 80,
    private val socketFactory: javax.net.SocketFactory? = null,
    private val onDone: (usoCount: Int) -> Unit,
    private val onFail: (String) -> Unit
) {
    companion object {
        private const val USO_BASE = 33447
        private const val SLOT_SIZE = 12
        private const val SLOTS = 250
        private const val ADDR = 222
        private const val WINDOW = 16
        private const val TIMEOUT_MS = 12_000L
    }

    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .apply { socketFactory?.let { socketFactory(it) } }
        // Прибор использует самодельный сертификат — не проверяем его
        .hostnameVerifier { _, _ -> true }
        .sslSocketFactory(makeTrustAllFactory(), makeTrustAllManager())
        .build()

    private fun makeTrustAllFactory(): javax.net.ssl.SSLSocketFactory {
        val ctx = javax.net.ssl.SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(makeTrustAllManager()), java.security.SecureRandom())
        return ctx.socketFactory
    }

    private fun makeTrustAllManager(): javax.net.ssl.X509TrustManager =
        object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(
                chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(
                chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf()
        }

    private var ws: WebSocket? = null
    private var next = 0
    private var answered = 0
    private var found = 0
    private var finished = false
    private var anyAnswer = false

    private val timeout = Runnable {
        if (finished) return@Runnable
        finished = true
        if (anyAnswer) onDone(found)
        else onFail("Прибор не ответил на запросы за ${TIMEOUT_MS / 1000} секунд")
    }

    fun start() {
        main.postDelayed(timeout, TIMEOUT_MS)
        ws = client.newWebSocket(
            Request.Builder().url("wss://$host:443").build(),
            listener
        )
    }

    private fun ask(slot: Int) {
        val reg = USO_BASE + slot * SLOT_SIZE
        ws?.send("""{"addr":$ADDR,"read":$reg}""")
    }

    @Synchronized
    private fun pump() {
        while (next < SLOTS && (next - answered) < WINDOW) {
            ask(next); next++
        }
        if (next >= SLOTS && answered >= SLOTS && !finished) {
            finished = true
            main.removeCallbacks(timeout)
            onDone(found)
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            pump()
        }
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (!text.contains("result")) return
            anyAnswer = true
            if (text.contains("\"result\":true")) {
                val v = Regex("\"value\"\\s*:\\s*(\\d+)").find(text)
                    ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                if (v > 0) found++
            }
            answered++
            pump()
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (finished) return
            finished = true
            main.removeCallbacks(timeout)
            if (anyAnswer) onDone(found)
            else onFail("Соединение не установлено: ${t.message}")
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (!finished && anyAnswer) {
                finished = true
                main.removeCallbacks(timeout)
                onDone(found)
            }
        }
    }

    fun cancel() {
        finished = true
        main.removeCallbacks(timeout)
        try { ws?.close(1000, "cancel") } catch (_: Exception) {}
        client.dispatcher.executorService.shutdown()
    }
}
