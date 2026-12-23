package com.example.devicescanner.data

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

/**
 * Сверка прибора: подключается к WebSocket ППК/КС и опрашивает serial-регистры
 * слотов УСО. Считает занятые слоты — узнаём, что перед нами живой прибор
 * и сколько УСО на нём записано.
 *
 * Фикс 23.12 (опрос обрывался на ~130 из 250):
 *  — раньше работал ОДИН общий таймер на весь опрос (12 секунд). Ответы шли
 *    примерно по 11 в секунду — за 12 секунд успевало прийти ~130, и таймер
 *    объявлял опрос «неполным». Теперь таймер стал ТИШИНЫ: перезапускается
 *    при каждом ответе прибора и срабатывает, только если прибор молчит
 *    IDLE_MS. Неответившие слоты перезапрашиваются до MAX_ATTEMPTS раз,
 *    общий потолок опроса — MAX_TOTAL_MS.
 *  — ответы теперь по возможности сопоставляются со слотом по полю "read"
 *    в ответе прибора; если поля нет — по порядку (как раньше).
 *  — JSON-пинг прибора ("ping") теперь отвечает {"ping":0} — как в писателе.
 *
 * onDone по-прежнему отдаёт (found, answered):
 *   — answered == 250: опрос полный, числу можно верить;
 *   — 0 < answered < 250: все попытки исчерпаны, опрос честно неполный;
 *   — answered == 0: прибор не ответил ни на что → onFail.
 */
class PpkProbe(
    private val host: String = "192.168.4.1",
    private val port: Int = 80,
    private val socketFactory: javax.net.SocketFactory? = null,
    private val onDone: (found: Int, answered: Int) -> Unit,
    private val onFail: (String) -> Unit
) {
    companion object {
        private const val USO_BASE = 33447
        private const val SLOT_SIZE = 12
        private const val SLOTS = 250
        private const val ADDR = 222
        private const val WINDOW = 16

        /** Тишина от прибора дольше этого — перезапрашиваем неответившие слоты. */
        private const val IDLE_MS = 4_000L

        /** Сколько раз максимум дёргаем один слот, прежде чем признать его молчуном. */
        private const val MAX_ATTEMPTS = 3

        /** Общий потолок опроса — на случай совсем неадекватного прибора. */
        private const val MAX_TOTAL_MS = 90_000L

        /**
         * Диагностика нумерации слотов (ППК против КС).
         * Читает регистры 33447, 33448 (серийник и тип «формульного слота 0»)
         * и 33459, 33460 (то же для «формульного слота 1»).
         *
         * Как пользоваться:
         *  1) привяжите в веб-интерфейсе прибора (http://192.168.4.1) одно УСО
         *     к слоту 1 по СОБСТВЕННОЙ нумерации прибора;
         *  2) вызовите readSlotDiag — он молча опросит четыре регистра и
         *     допишет всё (включая сырые ответы) в logFile;
         *  3) по логу видно, в каком из двух регистров живёт серийник —
         *     это и есть ответ, начинается нумерация прибора с 0 или с 1.
         *
         * Результат приходит в onDone строкой-сводкой; полный сырой обмен —
         * в logFile. Ни одного занятого/неотвеченного регистра — onFail.
         */
        fun readSlotDiag(
            host: String = "192.168.4.1",
            port: Int = 80,
            socketFactory: javax.net.SocketFactory? = null,
            logFile: java.io.File? = null,
            onDone: (String) -> Unit = {},
            onFail: (String) -> Unit = {}
        ) {
            SlotDiag(host, port, socketFactory, logFile, onDone, onFail).start()
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .apply { socketFactory?.let { socketFactory(it) } }
        .build()

    private var ws: WebSocket? = null
    private var nextSlot = 0                    // какой слот спрошу следующим
    private val awaiting = ArrayDeque<Int>()    // спрошены, ответа ещё нет
    private val attempts = HashMap<Int, Int>()  // слот → число попыток
    private val answeredSlots = HashSet<Int>()  // слоты, ответившие чем угодно
    private var found = 0                       // из них занятых (серийник > 0)
    private var delivered = false               // итог уже отдан? защита от дубля

    /** Таймер тишины: прибор молчит IDLE_MS — перезапрашиваем молчунов. */
    private val idle = Runnable { synchronized(lock) { onIdleLocked() } }

    /** Общий потолок опроса — страховка на случай совсем неадекватного прибора. */
    private val hardStop = Runnable { synchronized(lock) { finishNow() } }

    fun start() {
        main.postDelayed(hardStop, MAX_TOTAL_MS)
        ws = client.newWebSocket(
            Request.Builder().url("ws://$host:$port/v2").build(),
            listener
        )
    }

    /** Гипотеза протокола чтения: {"addr":222,"read":<reg>}. Проверена работой. */
    private fun ask(slot: Int) {
        val reg = USO_BASE + slot * SLOT_SIZE
        ws?.send("""{"addr":$ADDR,"read":$reg}""")
    }

    private fun onIdleLocked() {
        if (delivered || awaiting.isEmpty()) return

        val retry = ArrayList<Int>()
        val givenUp = ArrayList<Int>()
        for (s in awaiting) {
            if ((attempts[s] ?: 1) < MAX_ATTEMPTS) {
                attempts[s] = (attempts[s] ?: 1) + 1
                retry.add(s)
            } else {
                givenUp.add(s) // попытки исчерпаны — слот признаём молчуном
            }
        }
        awaiting.removeAll(givenUp.toSet())

        if (retry.isNotEmpty()) {
            awaiting.addAll(retry)
            retry.forEach { ask(it) }
        }

        if (awaiting.isNotEmpty()) main.postDelayed(idle, IDLE_MS)
        else checkFinalLocked()
    }

    private fun checkFinalLocked() {
        if (delivered) return
        // Все слоты спрошены, в полёте никого не осталось — итог
        // (полный, если ответили все; частичный, если молчуны исчерпали попытки).
        if (nextSlot >= SLOTS && awaiting.isEmpty()) finishNow()
    }

    private fun pumpLocked() {
        if (delivered) return
        while (awaiting.size < WINDOW && nextSlot < SLOTS) {
            ask(nextSlot)
            awaiting.addLast(nextSlot)
            attempts[nextSlot] = 1
            nextSlot++
        }
        // Таймер тишины перезапускается при каждом движении очереди:
        // пока ответы идут — он не сработает; прибор замолчал — перезапрос.
        main.removeCallbacks(idle)
        if (awaiting.isNotEmpty()) main.postDelayed(idle, IDLE_MS)
        if (nextSlot >= SLOTS && answeredSlots.size >= SLOTS) finishNow()
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(lock) { pumpLocked() }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            // JSON-пинг прибора — отвечаем, иначе соединение рвётся
            if (text.contains("\"ping\"")) {
                ws?.send("""{"ping":0}""")
                return
            }
            if (!text.contains("result")) return

            synchronized(lock) {
                if (delivered) return
                anyAnswer = true

                // Сопоставляем ответ со слотом: если прибор вернул номер
                // регистра — вычисляем слот точно; нет — берём по порядку.
                val reg = Regex("\"read\":(\\d+)").find(text)
                    ?.groupValues?.get(1)?.toIntOrNull()
                var slot = -1
                if (reg != null) {
                    val off = reg - USO_BASE
                    if (off >= 0 && off % SLOT_SIZE == 0) {
                        val s = off / SLOT_SIZE
                        if (s in 0 until SLOTS && awaiting.contains(s)) slot = s
                    }
                }
                if (slot < 0) {
                    slot = if (awaiting.isEmpty()) -1 else awaiting.removeFirst()
                } else {
                    awaiting.removeFirstOccurrence(slot)
                }

                if (slot >= 0) {
                    answeredSlots.add(slot)
                    // Занятый слот = ненулевой серийник. Отказ (result:false)
                    // тоже засчитывается в answered: слот «спрошен».
                    if (text.contains("\"result\":true")) {
                        val v = Regex("\"value\"\\s*:\\s*(\\d+)").find(text)
                            ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                        if (v > 0) found++
                    }
                }
                pumpLocked()
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            synchronized(lock) {
                if (delivered) return
                delivered = true
                main.removeCallbacks(idle)
                main.removeCallbacks(hardStop)
                try { ws?.close(1000, "probe") } catch (_: Exception) {}
                client.dispatcher.executorService.shutdown()
                if (answeredSlots.isEmpty())
                    onFail("Соединение не установлено: ${t.message}")
                else onDone(found, answeredSlots.size)
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            synchronized(lock) {
                if (delivered) return
                delivered = true
                main.removeCallbacks(idle)
                main.removeCallbacks(hardStop)
                try { ws?.close(1000, "probe") } catch (_: Exception) {}
                client.dispatcher.executorService.shutdown()
                if (answeredSlots.isEmpty())
                    onFail("Прибор закрыл соединение до первого ответа")
                else onDone(found, answeredSlots.size)
            }
        }
    }

    /** Единственная точка завершения опроса (кроме onFailure/onClosed). */
    private fun finishNow() {
        if (delivered) return
        delivered = true
        main.removeCallbacks(idle)
        main.removeCallbacks(hardStop)
        try { ws?.close(1000, "probe") } catch (_: Exception) {}
        client.dispatcher.executorService.shutdown()
        if (answeredSlots.isEmpty())
            onFail("Прибор не ответил на опрос слотов")
        else onDone(found, answeredSlots.size)
    }

    fun cancel() {
        synchronized(lock) {
            delivered = true
            main.removeCallbacks(idle)
            main.removeCallbacks(hardStop)
            try { ws?.close(1000, "cancel") } catch (_: Exception) {}
            client.dispatcher.executorService.shutdown()
        }
    }
}

/**
 * Диагностическое чтение четырёх регистров для проверки нумерации слотов.
 * Все ответы — сырыми — пишет в logFile, итоговую сводку отдаёт в onDone.
 */
private class SlotDiag(
    private val host: String,
    private val port: Int,
    private val socketFactory: javax.net.SocketFactory?,
    private val logFile: java.io.File?,
    private val onDone: (String) -> Unit,
    private val onFail: (String) -> Unit
) {
    private val regs = intArrayOf(33447, 33448, 33459, 33460)
    private val addr = 222
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .apply { socketFactory?.let { socketFactory(it) } }
        .build()

    private var ws: WebSocket? = null
    private var idx = 0
    private val values = LinkedHashMap<Int, String>() // reg → значение или «нет ответа»
    private var finished = false
    private var delivered = false

    private fun stamp() = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
        .format(java.util.Date())

    private fun log(line: String) {
        try { logFile?.appendText("${stamp()} $line\n") } catch (_: Exception) {}
    }

    /** Движение по регистрам: ответ пришёл или истекло окно ожидания. */
    private val step = Runnable {
        if (finished) return@Runnable
        val last = regs.getOrNull(idx - 1)
        if (last != null && !values.containsKey(last)) values[last] = "нет ответа"
        askNext()
    }

    fun start() {
        log("DIAG: проверка нумерации — читаю 33447, 33448, 33459, 33460")
        // Общий потолок диагностики
        main.postDelayed({
            if (finished || delivered) return@postDelayed
            finish(
                if (values.isNotEmpty()) summary() else null,
                "Прибор молчит при диагностическом чтении"
            )
        }, 30_000L)

        ws = client.newWebSocket(
            Request.Builder().url("ws://$host:$port/v2").build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    askNext()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (finished) return
                    if (text.contains("\"ping\"")) {
                        ws?.send("""{"ping":0}""")
                        return
                    }
                    if (!text.contains("result")) return
                    log("DIAG <<< $text")
                    // Ответы сопоставляем по полю "read", при его отсутствии —
                    // с последним спрошенным регистром (запросы строго по одному).
                    val reg = Regex("\"read\":(\\d+)").find(text)
                        ?.groupValues?.get(1)?.toIntOrNull()
                    val target = if (reg != null && regs.contains(reg)) reg
                                 else regs.getOrNull(idx - 1)
                    if (target != null) values[target] = extract(text)
                    main.removeCallbacks(step)
                    main.postDelayed(step, 300)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (finished) return
                    finished = true
                    main.removeCallbacks(step)
                    finish(null, "Соединение не установлено: ${t.message}")
                }
            }
        )
    }

    private fun extract(text: String): String {
        if (!text.contains("\"result\":true")) return "прибор отказал"
        return Regex("\"value\"\\s*:\\s*\"?([^\"]+)\"?").find(text)
            ?.groupValues?.get(1) ?: "пустой ответ"
    }

    private fun askNext() {
        if (finished) return
        if (idx >= regs.size) { finish(summary(), ""); return }
        val reg = regs[idx]; idx++
        log("DIAG >>> read $reg")
        ws?.send("""{"addr":$addr,"read":$reg}""")
        main.postDelayed(step, 3000) // нет ответа за 3 с — помечаем и идём дальше
    }

    private fun summary(): String = buildString {
        append("DIAG: итог проверки нумерации\n")
        append("  рег 33447 (серийник, формульный слот 0): ${values[33447] ?: "нет ответа"}\n")
        append("  рег 33448 (тип,      формульный слот 0): ${values[33448] ?: "нет ответа"}\n")
        append("  рег 33459 (серийник, формульный слот 1): ${values[33459] ?: "нет ответа"}\n")
        append("  рег 33460 (тип,      формульный слот 1): ${values[33460] ?: "нет ответа"}")
    }

    private fun finish(text: String?, failMsg: String) {
        if (delivered) return
        delivered = true
        finished = true
        main.removeCallbacks(step)
        log(text ?: failMsg)
        try { ws?.close(1000, "diag") } catch (_: Exception) {}
        client.dispatcher.executorService.shutdown()
        if (text != null) onDone(text) else onFail(failMsg)
    }
}
