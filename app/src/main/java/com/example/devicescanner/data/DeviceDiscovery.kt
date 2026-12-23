package com.example.devicescanner.data

// ─── Импорты ────────────────────────────────────────────────────────────────
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.ArrayDeque
import java.util.HashSet
import java.util.concurrent.TimeUnit

/**
 * Найденный в RS-485-сети прибор.
 *
 * @param addr адрес прибора в сети (поле "addr" в командах), 0..250
 *             (0 — заводской адрес ненастроенного прибора)
 * @param name имя прибора, как его показывает веб-интерфейс; null —
 *             регистр имени ещё не подтверждён (см. NAME_REG ниже)
 * @param kind тип прибора: «ППК» или «КС»; null — регистр типа ещё
 *             не подтверждён (см. KIND_REG ниже)
 */
data class FoundDevice(
    val addr: Int,
    val name: String?,
    val kind: String?
)

/**
 * Поиск всех ППК/КС в RS-485-сети за подключённым прибором (задача 23.12).
 *
 * Принцип тот же, что у AddrDetector в PpkProbe, но собираем ВСЕХ ответивших:
 *   — рассылаем запрос чтения {"addr":X,"read":33447} на адреса 0..250
 *     пачками по 50 с паузой между пачками;
 *   — отвечает только живой прибор на своём адресе (остальные молчат);
 *   — ответившие адреса собираем в список — это и есть приборы в сети.
 *
 * Чтение для «пинга» выбрано безобидное: первый регистр таблицы слотов
 * (серийник слота 1). Чтение ничего не меняет на приборе.
 *
 * ─── ФИКС 23.12 (ложные адреса 225/227) ──────────────────────────────────
 * Прибором считается ТОЛЬКО ответ с "result":true. Шлюз КС отвечает
 * result:false и на несуществующие адреса — раньше любой "result"
 * засчитывался как «прибор найден», а при отсутствии эха адрес списывался
 * с головы очереди пачки (случайное число из рассылки). Отсюда фантомные
 * 225/227 при фактическом адресе ППК 222. Запасной путь угадывания удалён:
 * адрес достаётся только из эха и только если он был в нашей рассылке.
 *
 * ─── ДИАГНОСТИКА 23.12: КС не виден в списке ─────────────────────────────
 * Наблюдение: после фикса скан всегда находит только ППК (222), КС (9) —
 * нет. Гипотеза: у КС нет регистров слотов УСО на 33447 (это адресное
 * пространство ППК), поэтому на чтение 33447 он отвечает result:false,
 * который теперь честно отсекается. Раньше отказ засчитывался как «найден».
 * Чтобы проверить гипотезу, отказы НЕ отбрасываются молча — логируются:
 *   «SCAN: addr=9 ответил НЕ true: {...}»
 * Если такие строки по addr=9 есть — КС жив на шине, просто 33447 ему
 * не существует: регистр опроса сменим после захвата веб-интерфейса
 * или из JSON-экспорта конфигурации.
 *
 * Регистры «паспорта» прибора (имя, тип ППК/КС) пока НЕ подтверждены —
 * константы стоят в -1 и чтение паспорта не выполняется. Когда будет захват
 * обмена веб-интерфейса со страницей списка приборов — впишем сюда номера
 * регистров, и имена появятся в списке без правок UI.
 *
 * Журнал пишется через PpkProbe.diagSink — тот же crash_log.txt.
 */
class DeviceDiscovery(
    private val host: String = "192.168.4.1",
    private val port: Int = 80,
    private val socketFactory: javax.net.SocketFactory?,
    private val onDone: (List<FoundDevice>) -> Unit,
    private val onFail: (String) -> Unit
) {
    private companion object {
        const val BATCH = 50          // адресов в одной пачке
        const val BATCH_PAUSE = 1_500L // пауза между пачками, мс
        const val FINAL_WAIT = 3_000L  // тишина после последней пачки перед итогом
        const val TOTAL_TIMEOUT = 35_000L // жёсткий потолок всего поиска

        // ─── Регистры «паспорта» прибора ───
        // -1 = не подтверждён дампом веб-интерфейса. После захвата обмена
        // сюда вписываются номера регистров — чтение имени/типа включится
        // само (deliverDone уже готов это раздавать).
        const val NAME_REG = -1 // регистр имени прибора в RS-485-сети
        const val KIND_REG = -1 // регистр типа прибора (ППК или КС)
    }

    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .apply { socketFactory?.let { socketFactory(it) } }
        .build()

    private var ws: WebSocket? = null
    private var finished = false
    private var delivered = false
    private val awaiting = ArrayDeque<Int>()     // отправленные и неотвеченные адреса
    private val responded = HashSet<Int>()       // ответившие адреса — приборы

    private fun log(line: String) {
        try { PpkProbe.diagSink?.invoke(line) } catch (_: Exception) {}
    }

    fun start() {
        log("SCAN: поиск приборов в RS-485-сети (адреса 0..250)")
        main.postDelayed({ timeout() }, TOTAL_TIMEOUT)

        ws = client.newWebSocket(
            Request.Builder().url("ws://$host:$port/v2").build(),
            object : WebSocketListener() {

                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (finished) return
                    log("SCAN: канал открыт, начинаю пачки")
                    sendBatch(0) // первая пачка: 0 (заводской) .. 49
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (finished) return
                    if (text.contains("\"ping\"")) {
                        ws?.send("""{"ping":0}""")
                        return
                    }

                    // ── ФИКС 23.12 + ДИАГНОСТИКА: обрабатываем ответ ──
                    // Адрес достаём ТОЛЬКО из эха ответа (поле "addr").
                    val addrAny = Regex("\"addr\"\\s*:\\s*(\\d+)").find(text)
                        ?.groupValues?.get(1)?.toIntOrNull()

                    // Отказы не отбрасываем молча — логируем. По ним увидим,
                    // жив ли КС на шине и как именно отвечает (гипотеза:
                    // у КС нет регистра 33447, и он отвечает result:false).
                    if (!text.contains("\"result\":true")) {
                        if (addrAny != null) {
                            log("SCAN: addr=$addrAny ответил НЕ true: $text")
                        } else {
                            log("SCAN: ответ без адреса: $text")
                        }
                        return
                    }

                    // Прибором считаем только ответ с result:true, и только
                    // если адрес был в нашей рассылке. Запасного пути «снять
                    // с головы очереди» больше нет: списанный с очереди адрес
                    // может не принадлежать ответившему прибору, а угадывание
                    // здесь дороже лишней пачки (источник фантомов 225/227).
                    if (addrAny != null && awaiting.contains(addrAny)) {
                        awaiting.removeFirstOccurrence(addrAny)
                        if (responded.add(addrAny)) {
                            log("SCAN: найден прибор на addr=$addrAny")
                        }
                    } else if (addrAny != null) {
                        // true-ответ с адресом вне нашей рассылки — шлюз
                        // эхнул что-то постороннее. Не учитываем.
                        log("SCAN: true-ответ с посторонним адресом $addrAny — игнор")
                    }
                    // Ответов без эха не ждём: без адреса прибору место
                    // в списке не даём в принципе.
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (finished) return
                    finished = true
                    log("SCAN: соединение не установлено: ${t.message}")
                    main.removeCallbacksAndMessages(null)
                    closeWs()
                    deliverFail("Соединение не установлено: ${t.message}")
                }
            }
        )
    }

    /** Отправка одной пачки адресов и планирование следующей. */
    private fun sendBatch(from: Int) {
        if (finished) return
        val to = minOf(from + BATCH - 1, 250)
        for (a in from..to) {
            awaiting.addLast(a)
            ws?.send("""{"addr":$a,"read":33447}""")
        }
        log("SCAN: пачка $from..$to отправлена (в ожидании: ${awaiting.size})")
        if (to < 250) {
            main.postDelayed({ if (!finished) sendBatch(to + 1) }, BATCH_PAUSE)
        } else {
            // Последняя пачка ушла — даём медленным приборам досказаться
            main.postDelayed({ finish() }, FINAL_WAIT)
        }
    }

    /** Потолок времени: завершаемся с тем, что успели собрать. */
    private fun timeout() {
        if (finished) return
        finished = true
        log("SCAN: истёк общий потолок времени, найдено: ${responded.size}")
        main.removeCallbacksAndMessages(null)
        closeWs()
        deliverDone()
    }

    /** Нормальное завершение: отдаём собранный список (может быть пустым). */
    private fun finish() {
        if (finished) return
        finished = true
        log("SCAN: поиск завершён, найдено приборов: ${responded.size}")
        main.removeCallbacksAndMessages(null)
        closeWs()
        deliverDone()
    }

    /** Сборка итогового списка. Имена/типы — когда регистры подтверждены. */
    private fun deliverDone() {
        if (delivered) return
        delivered = true
        val list = responded.sorted().map { a ->
            FoundDevice(
                addr = a,
                name = null, // заполнится после подтверждения NAME_REG
                kind = null  // заполнится после подтверждения KIND_REG
            )
        }
        onDone(list)
    }

    private fun deliverFail(msg: String) {
        if (delivered) return
        delivered = true
        onFail(msg)
    }

    private fun closeWs() {
        try { ws?.close(1000, "scan") } catch (_: Exception) {}
        client.dispatcher.executorService.shutdown()
    }
}

/**
 * Периодический опрос статуса найденных приборов (запрос пользователя 23.12:
 * «зелёный если прибор на связи и красный если он отвалился»).
 *
 * Логика:
 *  — держим ОДНО WebSocket-соединение к шлюзу;
 *  — каждые POLL_INTERVAL_MS рассылаем {"addr":X,"read":33447} на все
 *    известные адреса;
 *  — ответившие в текущем цикле — alive = true;
 *  — не ответившие к моменту RESOLVE_DELAY_MS — alive = false;
 *  — результат каждого цикла отдаётся по одному адресу через onStatus.
 *
 * Останавливается методом stop() — обязательно перед опросом слотов и
 * заливкой: шина RS-485 одна, статусный опрос будет мешать рабочей сессии.
 */
class StatusPoller(
    private val host: String = "192.168.4.1",
    private val port: Int = 80,
    private val socketFactory: javax.net.SocketFactory?,
    private val addrs: List<Int>,
    private val onStatus: (addr: Int, alive: Boolean) -> Unit
) {
    private companion object {
        const val POLL_INTERVAL_MS = 10_000L // период полного цикла статуса
        const val RESOLVE_DELAY_MS = 7_000L  // через сколько после рассылки вердикт молчунам
    }

    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .apply { socketFactory?.let { socketFactory(it) } }
        .build()

    private var ws: WebSocket? = null
    private var running = false
    private var connected = false

    /** Адреса, чей ответ в ТЕКУЩЕМ цикле ещё не пришёл. */
    private val cycleAwaiting = HashSet<Int>()

    private val cycleRunnable = object : Runnable {
        override fun run() {
            if (!running || !connected) return
            if (addrs.isEmpty()) return

            // Новый цикл: ожидаем ответы от всех известных адресов
            cycleAwaiting.clear()
            cycleAwaiting.addAll(addrs)
            addrs.forEach { a -> ws?.send("""{"addr":$a,"read":33447}""") }

            // Вердикт молчунам — через RESOLVE_DELAY_MS: кто не ответил,
            // тот на связи не подтверждён. Ответившие уже сняты из ожидания.
            main.postDelayed({
                if (!running) return@postDelayed
                cycleAwaiting.forEach { a -> onStatus(a, false) }
                cycleAwaiting.clear()
            }, RESOLVE_DELAY_MS)

            main.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        ws = client.newWebSocket(
            Request.Builder().url("ws://$host:$port/v2").build(),
            object : WebSocketListener() {

                override fun onOpen(webSocket: WebSocket, response: Response) {
                    connected = true
                    main.post(cycleRunnable)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!running) return
                    if (text.contains("\"ping\"")) {
                        ws?.send("""{"ping":0}""")
                        return
                    }
                    if (!text.contains("\"result\":true")) return
                    val addr = Regex("\"addr\"\\s*:\\s*(\\d+)").find(text)
                        ?.groupValues?.get(1)?.toIntOrNull() ?: return
                    if (cycleAwaiting.remove(addr)) {
                        onStatus(addr, true)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    // Канал умер: все приборы считаем отвалившимися, пока
                    // OkHttp сам не переподключится (он это делает автоматически).
                    connected = false
                    if (!running) return
                    addrs.forEach { onStatus(it, false) }
                    // Тик цикла продолжится, когда соединение восстановится:
                    // переходим в ожидание и пробуем снова по расписанию.
                    main.postDelayed({
                        if (running) {
                            connected = true // попытка тика всё равно безопасна
                            main.post(cycleRunnable)
                        }
                    }, POLL_INTERVAL_MS)
                }
            }
        )
    }

    fun stop() {
        if (!running) return
        running = false
        main.removeCallbacks(cycleRunnable)
        main.removeCallbacksAndMessages(null)
        try { ws?.close(1000, "poll") } catch (_: Exception) {}
        client.dispatcher.executorService.shutdown()
    }
}
