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
 * Поиск всех ППК/КС в RS-485-сети за подключённым прибором (фикс 23.12,
 * новая задача «список приборов»).
 *
 * Принцип тот же, что у AddrDetector в PpkProbe, но собираем ВСЕХ ответивших:
 *   — рассылаем запрос чтения {"addr":X,"read":33447} на адреса 0..250
 *     пачками по 50 с паузой между пачками;
 *   — отвечает только живой прибор на своём адресе (остальные молчат);
 *   — ответившие адреса собираем в список — это и есть приборы в сети.
 *
 * Чтение для «пинга» выбрано безобидное: первый регистр таблицы слотов
 * (серийник слота 1). Чтение ничего не меняет на приборе, а то, что прибор
 * вообще отвечает на чтение, — уже доказано прогонами 23.12.
 *
 * Считаем прибором только ответ с result:true. Если шлюз начнёт отвечать
 * result:false на несуществующие адреса (такое возможно не у всех прошивок),
 * список будет пустым — увидим в логе и поправим критерий.
 *
 * Регистры «паспорта» прибора (имя, тип ППК/КС) пока НЕ подтверждены —
 * константы стоят в -1 («не определён») и чтение паспорта не выполняется.
 * Список показывает адрес. Когда будет захват обмена веб-интерфейса
 * со страницей списка приборов — впишем сюда номера регистров, и имена
 * появятся сами: логика чтения уже написана.
 *
 * Журнал пишется через PpkProbe.diagSink — тот же файл crash_log.txt,
 * что и у остальной диагностики.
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
        // веб-интерфейса (страница списка приборов) сюда вписываются номера
        // регистров — и чтение имени/типа включится автоматически.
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
    private val awaiting = ArrayDeque<Int>()       // отправленные и неотвеченные адреса
    private val responded = LinkedHashSet<Int>()   // ответившие адреса — приборы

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
                    // Пинг — отвечаем, канал должен жить весь поиск
                    if (text.contains("\"ping\"")) {
                        ws?.send("""{"ping":0}""")
                        return
                    }
                    if (!text.contains("result")) return

                    // Прибор ответил на свой адрес. Адрес достаём из эха
                    // в ответе; если эха нет — списываем с головы очереди.
                    val addrFrom = Regex("\"addr\"\\s*:\\s*(\\d+)").find(text)
                        ?.groupValues?.get(1)?.toIntOrNull()
                    val addr = when {
                        addrFrom != null && awaiting.contains(addrFrom) -> {
                            awaiting.removeFirstOccurrence(addrFrom)
                            addrFrom
                        }
                        awaiting.isNotEmpty() -> awaiting.removeFirst()
                        else -> addrFrom
                    }
                    // Прибором считаем только успешное чтение (result:true).
                    // Отказ от несуществующего адреса прибором не считается —
                    // иначе шлюз, отрывающийся на всё подряд, заполнит список мусором.
                    if (addr != null && text.contains("\"result\":true")) {
                        responded.add(addr)
                        log("SCAN: найден прибор на addr=$addr")
                    }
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

    /** Сборка итогового списка. Имена/типы пока не читаются (регистры -1). */
    private fun deliverDone() {
        if (delivered) return
        delivered = true
        val list = responded.sorted().map { a ->
            FoundDevice(
                addr = a,
                name = if (NAME_REG >= 0) null else null, // placeholder до подтверждения регистра
                kind = if (KIND_REG >= 0) null else null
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
