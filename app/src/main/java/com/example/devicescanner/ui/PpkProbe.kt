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
 * P1 ревью: раньше onDone отдавал только число занятых слотов, а один
 * присланный ответ (или даже один отказ!) считался «полным опросом» —
 * пользователь видел «занятых слотов: 0» как окончательную картину.
 * Теперь onDone отдаёт НАРЯДУ с found число ответивших слотов:
 *   — answered == 250: опрос полный, найденному числу можно верить;
 *   — 0 < answered < 250: опрос оборвался — результат неполный,
 *     интерфейс обязан предупредить, а не молча показать «0 занятых»;
 *   — answered == 0: прибор не ответил ни на что → onFail.
 * «Ноль занятых» и «неизвестно» теперь различаются на уровне протокола.
 *
 * ВАЖНО: формат команды чтения — гипотеза {"addr":222,"read":<reg>}.
 * Если дамп покажет иной формат — правится одна строка в ask().
 */
class PpkProbe(
    private val host: String = "192.168.4.1",
    private val port: Int = 80,
    private val socketFactory: javax.net.SocketFactory? = null,
    private val onDone: (found: Int, answered: Int) -> Unit, // found — занятых слотов; answered — ответивших из 250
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
        .build()

    private var ws: WebSocket? = null
    private var next = 0          // какой слот опрашиваем следующим
    private var answered = 0      // сколько слотов ответили (любым результатом)
    private var found = 0         // сколько из них заняты (value > 0)
    private var finished = false  // итог уже отдан? защита от дубля
    // anyAnswer больше не критерий «полного опроса» — она только помогает
    // отличить «связь была» от «связи не было» при выборе сообщения об ошибке.
    private var anyAnswer = false

    /**
     * Таймаут опроса. Если к моменту срабатывания прибор ответил не на всё
     * — это НЕПОЛНЫЙ опрос: отдаём onDone с фактическим числом ответов,
     * полноту оценит интерфейс. Полный ноль ответов — чистый onFail.
     */
    private val timeout = Runnable {
        if (finished) return@Runnable
        finished = true
        when {
            answered == 0 -> onFail("Прибор не ответил на запросы за ${TIMEOUT_MS / 1000} секунд")
            else -> onDone(found, answered) // answered < SLOTS — неполный, см. комментарий в шапке
        }
    }

    fun start() {
        main.postDelayed(timeout, TIMEOUT_MS)
        ws = client.newWebSocket(
            Request.Builder().url("ws://$host:$port/v2").build(),
            listener
        )
    }

    /** Гипотеза протокола чтения: {"addr":222,"read":<reg>}. Проверяется дампом. */
    private fun ask(slot: Int) {
        val reg = USO_BASE + slot * SLOT_SIZE
        ws?.send("""{"addr":$ADDR,"read":$reg}""")
    }

    @Synchronized
    private fun pump() {
        while (next < SLOTS && (next - answered) < WINDOW) {
            ask(next); next++
        }
        // Полное завершение — только когда ответили ВСЕ 250 слотов.
        if (next >= SLOTS && answered >= SLOTS && !finished) {
            finished = true
            main.removeCallbacks(timeout)
            onDone(found, answered)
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
                // Занятый слот = ненулевой серийник. Отказ прибора (result:false)
                // тоже засчитывается в answered: слот «спрошен», просто ответ отрицательный.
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
            when {
                // Ни одного ответа — с прибором связи по факту не было
                answered == 0 -> onFail("Соединение не установлено: ${t.message}")
                // Ответы были, но опрос оборван — отдаём неполный результат
                else -> onDone(found, answered)
            }
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (finished) return
            finished = true
            main.removeCallbacks(timeout)
            when {
                answered == 0 -> onFail("Прибор закрыл соединение до первого ответа")
                else -> onDone(found, answered) // неполный — интерфейс предупредит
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
