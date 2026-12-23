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
 * ─── АДРЕС ПРИБОРА ───────────────────────────────────────────────────────
 * Поле "addr" в командах — это адрес САМОГО прибора, а не регистр.
 * У каждого прибора он уникален: 1..250, 0 — заводское значение.
 * Адрес попадает в PpkNetwork.addr двумя путями:
 *   — детектор AddrDetector (перебор 0..250, если прибор не выбран из списка);
 *   — выбор прибора из списка DevicePickActivity (DeviceDiscovery).
 * Опрос стартует только с определённым адресом; угадывание запрещено:
 * команда с неверным адресом уйдёт в никуда или в чужой прибор.
 *
 * ─── ДИАГНОСТИКА 23.12: ложные адреса 225/227 ────────────────────────────
 * Фактический адрес ППК — 222 (подтверждено веб-интерфейсом), а детектор
 * выдавал 0, 225, 227. Причина: детектор считал прибором ЛЮБОЙ ответ
 * с полем "result" (в т.ч. result:false от шлюза за несуществующие адреса)
 * и при отсутствии эха списывал адрес С ГОЛОВЫ ОЧЕРЕДИ пачки — случайное
 * число из рассылки. Исправлено: прибором считается только "result":true,
 * адрес берётся только из эха и только из текущей пачки. Запасной путь
 * угадывания удалён полностью.
 *
 * ─── ОПРОС СЛОТОВ ────────────────────────────────────────────────────────
 * Таймер тишины + повторы молчунов: опрос всегда доходит до конца,
 * а не обрывается на ~130 из 250 (прошлый фикс сохранён).
 */
class PpkProbe(
    private val host: String = "192.168.4.1",
    private val port: Int = 80,
    private val socketFactory: javax.net.SocketFactory? = null,
    private val onDone: (found: Int, answered: Int) -> Unit,
    private val onFail: (String) -> Unit
) {
    companion object {
        // ─── Адресное пространство ППК (то же, что в UsoConfigWriter) ───
        private const val USO_BASE = 33447   // первый регистр слота с индексом 0
        private const val SLOT_SIZE = 12     // регистров на слот
        private const val SLOTS = 250        // всего слотов в приборе

        private const val WINDOW = 16        // запросов в полёте одновременно

        // ─── Тайминги опроса слотов ───
        private const val IDLE_MS = 4_000L      // тишина → повтор молчунов
        private const val MAX_ATTEMPTS = 3      // повторов на один слот
        private const val MAX_TOTAL_MS = 90_000L // жёсткий потолок всего опроса

        /**
         * Куда писать журнал поиска адреса. Активность (WifiConnectActivity)
         * подставляет сюда функцию записи в crash_log.txt перед стартом.
         */
        var diagSink: ((String) -> Unit)? = null

        private fun log(line: String) {
            try { diagSink?.invoke(line) } catch (_: Exception) {}
        }

        /**
         * Поиск адреса прибора перебором 0..250. Результат:
         *  — Int  — адрес найден и сохранён в PpkNetwork.addr;
         *  — null — ни один адрес не ответил: это не прибор (или не в эфире).
         *
         * Сейчас основной путь — DeviceDiscovery/DevicePickActivity (список
         * приборов), но детектор оставлен как запасной сценарий подключения.
         */
        fun detectAddr(
            socketFactory: javax.net.SocketFactory?,
            onFound: (Int?) -> Unit
        ) {
            AddrDetector(socketFactory, onFound).start()
        }
    }

    /** Адрес прибора: берётся из глобального состояния. Туда его кладёт
     *  либо детектор (detectAddr), либо выбор прибора в DevicePickActivity. */
    private val addr = PpkNetwork.addr

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .apply { socketFactory?.let { socketFactory(it) } }
        .build()

    private var ws: WebSocket? = null
    private var nextSlot = 0
    private val awaiting = ArrayDeque<Int>()      // слоты, чей ответ ещё не пришёл
    private val attempts = HashMap<Int, Int>()    // сколько раз уже переспрашивали слот
    private val answeredSlots = HashSet<Int>()    // слоты, ответившие хоть раз
    private var found = 0                         // занятых слотов (serial > 0)
    private var delivered = false                 // итог уже отдан? (ровно один раз)

    private val idle = Runnable { synchronized(lock) { onIdleLocked() } }
    private val hardStop = Runnable { synchronized(lock) { finishNow() } }

    /** Старт опроса. Без определённого адреса не стартует вовсе. */
    fun start() {
        if (addr !in 0..250) {
            // Адрес не определён (PpkNetwork.addr == -1) — опрос бессмысленен:
            // команда с "addr":-1 уйдёт в никуда. Честный отказ.
            log("PROBE: запуск отменён — адрес прибора не определён")
            onFail("Адрес прибора не определён — выполните подключение заново")
            return
        }
        log("PROBE: опрос слотов на addr=$addr")
        main.postDelayed(hardStop, MAX_TOTAL_MS)
        ws = client.newWebSocket(
            Request.Builder().url("ws://$host:$port/v2").build(),
            listener
        )
    }

    /** Запрос серийника одного слота — на адресе прибора. */
    private fun ask(slot: Int) {
        val reg = USO_BASE + slot * SLOT_SIZE
        ws?.send("""{"addr":$addr,"read":$reg}""")
    }

    /**
     * Тишина IDLE_MS: переспрашиваем молчунов (до MAX_ATTEMPTS раз каждый),
     * отдавших вычёркиваем. Все переспрошены — завершаемся.
     */
    private fun onIdleLocked() {
        if (delivered || awaiting.isEmpty()) return
        val retry = ArrayList<Int>()
        val givenUp = ArrayList<Int>()
        for (s in awaiting) {
            if ((attempts[s] ?: 1) < MAX_ATTEMPTS) {
                attempts[s] = (attempts[s] ?: 1) + 1
                retry.add(s)
            } else givenUp.add(s)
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
        if (nextSlot >= SLOTS && awaiting.isEmpty()) finishNow()
    }

    /** Двигатель окна: добираем запросы, пока в полёте меньше WINDOW. */
    private fun pumpLocked() {
        if (delivered) return
        while (awaiting.size < WINDOW && nextSlot < SLOTS) {
            ask(nextSlot)
            awaiting.addLast(nextSlot)
            attempts[nextSlot] = 1
            nextSlot++
        }
        main.removeCallbacks(idle)
        if (awaiting.isNotEmpty()) main.postDelayed(idle, IDLE_MS)
        if (nextSlot >= SLOTS && answeredSlots.size >= SLOTS) finishNow()
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(lock) { pumpLocked() }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            // Пинг от прибора — отвечаем, иначе соединение рвётся
            if (text.contains("\"ping\"")) {
                ws?.send("""{"ping":0}""")
                return
            }
            if (!text.contains("result")) return
            synchronized(lock) {
                if (delivered) return
                // Регистр из ответа: "read":33447+slot*12 → индекс слота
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
                // Ответ без номера регистра — списываем с головы очереди.
                // Здесь это безопасно: все запросы идут на ОДИН адрес
                // (наш прибор), перепутать не с кем — в отличие от детектора,
                // где очередь многоадресная и угадывание запрещено.
                if (slot < 0) {
                    slot = if (awaiting.isEmpty()) -1 else awaiting.removeFirst()
                } else {
                    awaiting.removeFirstOccurrence(slot)
                }
                if (slot >= 0) {
                    answeredSlots.add(slot)
                    if (text.contains("\"result\":true")) {
                        // Занятый слот = серийник не ноль (пустые слоты отвечают 0)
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
                shutdown()
                if (answeredSlots.isEmpty())
                    onFail("Соединение не установлено: ${t.message}")
                else onDone(found, answeredSlots.size)
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            synchronized(lock) {
                if (delivered) return
                delivered = true
                shutdown()
                if (answeredSlots.isEmpty())
                    onFail("Прибор закрыл соединение до первого ответа")
                else onDone(found, answeredSlots.size)
            }
        }
    }

    private fun finishNow() {
        if (delivered) return
        delivered = true
        shutdown()
        if (answeredSlots.isEmpty())
            onFail("Прибор не ответил на опрос слотов")
        else onDone(found, answeredSlots.size)
    }

    private fun shutdown() {
        main.removeCallbacks(idle)
        main.removeCallbacks(hardStop)
        try { ws?.close(1000, "probe") } catch (_: Exception) {}
        client.dispatcher.executorService.shutdown()
    }

    fun cancel() {
        synchronized(lock) {
            delivered = true
            shutdown()
        }
    }
}

/**
 * Детектор адреса прибора. Открывает WebSocket и рассылает запросы чтения
 * первого регистра УСО на адреса 0..250 пачками по ADDR_BATCH с паузой
 * ADDR_BATCH_PAUSE между пачками. Прибор отвечает только на СВОЙ адрес —
 * первый ответ и есть наш прибор.
 *
 * ─── ФИКС 23.12 (ложные адреса 0/225/227) ────────────────────────────────
 * Прибором считается ТОЛЬКО ответ с "result":true. Шлюз КС отвечает
 * result:false и на несуществующие адреса — раньше любой "result"
 * засчитывался как «прибор найден»: с эхом получали ложный адрес (0),
 * без эха — случайный адрес с головы очереди (225/227 при фактических 222).
 *
 * Теперь адрес достаётся ТОЛЬКО из эха ответа и ТОЛЬКО если он был в нашей
 * рассылке. Запасного пути «снять с головы очереди» больше нет: списанный
 * с очереди адрес может не принадлежать ответившему прибору, а угадывание
 * здесь дороже лишней пачки. Посторонние true-ответы логируются и
 * игнорируются — пачки продолжают уходить по расписанию.
 *
 * Если за ADDR_TIMEOUT_MS не ответил ни один адрес — результат null:
 * подключённая сеть не содержит прибора (левая точка, прибор выключен,
 * SSID совпал случайно). Вызывающая сторона обязана показать отказ,
 * а не продолжать с угаданным адресом.
 */
private class AddrDetector(
    private val socketFactory: javax.net.SocketFactory?,
    private val onFound: (Int?) -> Unit
) {
    // ─── Тайминги детектора адреса ───
    // Живут внутри AddrDetector: константы нужны только здесь, а приватные
    // члены компаньона PpkProbe из отдельного класса недоступны (приватность
    // в Kotlin — по классам, а не по файлам).
    private companion object {
        const val ADDR_BATCH = 50           // адресов в одной пачке
        const val ADDR_BATCH_PAUSE = 1_200L // пауза между пачками, мс
        const val ADDR_TIMEOUT_MS = 25_000L // потолок всего перебора
    }

    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .apply { socketFactory?.let { socketFactory(it) } }
        .build()

    private var ws: WebSocket? = null
    private var finished = false     // перебор закончен (найден/вышел потолок/разрыв)
    private var delivered = false    // колбэк уже отдан (ровно один раз)
    private val pending = ArrayDeque<Int>() // отправленные и неотвеченные адреса

    private fun log(line: String) {
        try { PpkProbe.diagSink?.invoke(line) } catch (_: Exception) {}
    }

    fun start() {
        log("ADDR: ищу адрес прибора перебором 0..250")
        // Общий потолок перебора: не нашли за ADDR_TIMEOUT_MS — не прибор.
        main.postDelayed({ timeout() }, ADDR_TIMEOUT_MS)

        ws = client.newWebSocket(
            Request.Builder().url("ws://192.168.4.1:80/v2").build(),
            object : WebSocketListener() {

                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (finished) return
                    log("ADDR: канал открыт, начинаю пачки")
                    sendBatch(0) // первая пачка: 0 (заводской) .. 49
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (finished) return
                    // Пинг — отвечаем, канал должен жить весь перебор
                    if (text.contains("\"ping\"")) {
                        ws?.send("""{"ping":0}""")
                        return
                    }
                    // ФИКС 23.12: прибором считаем ТОЛЬКО успешный ответ.
                    // Шлюз КС отвечает result:false и на несуществующие
                    // адреса — раньше любой «result» засчитывался как
                    // «прибор найден», и детектор замирал на отказе шлюза
                    // (случай «addr=0») или списывал случайный адрес
                    // с головы очереди (случаи 225/227).
                    if (!text.contains("\"result\":true")) return

                    // Адрес достаём ТОЛЬКО из эха ответа. Запасного пути
                    // «снять с головы очереди» больше нет: списанный с
                    // очереди адрес может не принадлежать ответившему
                    // прибору, а угадывание здесь дороже лишней пачки.
                    val addr = Regex("\"addr\"\\s*:\\s*(\\d+)").find(text)
                        ?.groupValues?.get(1)?.toIntOrNull()

                    if (addr != null && pending.contains(addr)) {
                        pending.removeFirstOccurrence(addr)
                        log("ADDR: ПРИБОР НАЙДЕН на addr=$addr, ответ: $text")
                        finish(addr)
                    } else {
                        // Ответ true, но адрес не из нашей пачки (шлюз
                        // эхнул что-то постороннее) — игнорируем и ждём
                        // дальше: пачки продолжают уходить по расписанию.
                        log("ADDR: true-ответ без узнаваемого адреса: $text")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (finished) return
                    finished = true
                    log("ADDR: соединение не установлено: ${t.message}")
                    main.removeCallbacksAndMessages(null)
                    closeWs()
                    deliver(null)
                }
            }
        )
    }

    /** Отправка одной пачки адресов и планирование следующей. */
    private fun sendBatch(from: Int) {
        if (finished) return
        val to = minOf(from + ADDR_BATCH - 1, 250)
        for (a in from..to) {
            pending.addLast(a)
            ws?.send("""{"addr":$a,"read":33447}""")
        }
        log("ADDR: пачка $from..$to отправлена (в ожидании: ${pending.size})")
        if (to < 250) {
            main.postDelayed({ if (!finished) sendBatch(to + 1) }, ADDR_BATCH_PAUSE)
        }
    }

    /** Перебор кончился без ответа — прибора на этой сети нет. */
    private fun timeout() {
        if (finished) return
        finished = true
        log("ADDR: ни один адрес 0..250 не ответил — прибор не найден")
        main.removeCallbacksAndMessages(null)
        closeWs()
        deliver(null)
    }

    /** Успешное завершение: адрес найден, сохраняем в PpkNetwork.addr. */
    private fun finish(addr: Int) {
        if (finished) return
        finished = true
        PpkNetwork.addr = addr
        log("ADDR: адрес прибора = $addr (сохранён в PpkNetwork)")
        main.removeCallbacksAndMessages(null) // гасим пачки и потолок времени
        closeWs()
        deliver(addr)
    }

    /** Отдача результата — ровно один раз. */
    private fun deliver(addr: Int?) {
        if (delivered) return
        delivered = true
        onFound(addr)
    }

    private fun closeWs() {
        try { ws?.close(1000, "addr") } catch (_: Exception) {}
        client.dispatcher.executorService.shutdown()
    }
}
