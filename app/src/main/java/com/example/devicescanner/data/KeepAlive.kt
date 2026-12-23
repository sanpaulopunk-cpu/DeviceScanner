package com.example.devicescanner.data

// ─── Импорты ────────────────────────────────────────────────────────────────
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * Keep-alive точки доступа прибора (гипотеза 23.12: AP прибора умирает
 * через ~5 минут бездействия).
 *
 * Зачем нужен: во время опроса и заливки трафик идёт непрерывно и точка
 * доступа бодрствует. Но на экране выбора таблицы пользователь может
 * сидеть сколь угодно долго, не отправляя прибору НИ ОДНОГО пакета —
 * и в этот момент AP, судя по наблюдениям, засыпает/умирает.
 *
 * Что делает: раз в INTERVAL_MS отправляет на адрес прибора безобидное
 * чтение {"addr":X,"read":33447} — первый регистр таблицы слотов.
 * Чтение ничего не меняет на приборе и не мешает шине RS-485.
 *
 * Когда включать: на экранах, где пользователь может бездействовать
 * (сейчас — PpkPickActivity). На экране списка приборов ту же работу
 * выполняет StatusPoller (опрос каждые 10 секунд).
 *
 * Когда выключать: ПЕРЕД опросом слотов и заливкой — шина RS-485 одна,
 * рабочая сессия не должна иметь конкурентов. После завершения заливки
 * включается обратно.
 */
class KeepAlive(
    private val host: String = "192.168.4.1",
    private val port: Int = 80,
    private val socketFactory: javax.net.SocketFactory?,
    /** Адрес прибора, который будим. Берётся из PpkNetwork.addr на момент старта. */
    private val addr: Int,
    private val intervalMs: Long = 60_000L // раз в минуту, как договорились
) {
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS) // WS-пинг держит сам канал живым
        .apply { socketFactory?.let { socketFactory(it) } }
        .build()

    private var ws: WebSocket? = null
    private var running = false

    /** Тик: отправка одного чтения и планирование следующего. */
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                ws?.send("""{"addr":$addr,"read":33447}""")
            } catch (_: Exception) {}
            main.postDelayed(this, intervalMs)
        }
    }

    fun start() {
        if (running) return
        if (addr !in 0..250) return // адрес не определён — будить некого
        running = true
        ws = client.newWebSocket(
            Request.Builder().url("ws://$host:$port/v2").build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    // Канал открыт — запускаем тик с первого чтения
                    main.removeCallbacks(tick)
                    main.post(tick)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    // Отвечаем на пинг прибора, чтобы шлюз не считал нас мёртвыми
                    if (text.contains("\"ping\"")) {
                        try { ws?.send("""{"ping":0}""") } catch (_: Exception) {}
                    }
                    // Ответы на keep-alive-чтения игнорируем — нам важно
                    // только САМО наличие трафика, будящее точку доступа
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    // OkHttp сам переподключится при следующем WS-обмене;
                    // тик продолжит попытки отправки — send на мёртвом ws
                    // безвреден и возвращает false, мы его не проверяем
                }
            }
        )
    }

    fun stop() {
        if (!running) return
        running = false
        main.removeCallbacks(tick)
        try { ws?.close(1000, "keepalive") } catch (_: Exception) {}
        client.dispatcher.executorService.shutdown()
    }
}
