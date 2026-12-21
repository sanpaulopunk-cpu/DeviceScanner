package com.example.devicescanner.data

// ─── Импорты ────────────────────────────────────────────────────────────────
// OkHttp тянет и WebSocket-клиент, и сокет-фабрику (нужна для привязки
// соединения к конкретному Wi-Fi интерфейсу устройства).
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Одно устройство (слот ППК) для заливки.
 * Все поля уже приведены к финальному виду:
 * @param slot      номер слота в ППК (№ из таблицы, база 0/1 — сверяется)
 * @param serialHex HEX устройства — пишется в регистр серийника как число
 * @param devType   код типа из DeviceTypes (0 — тип не определён, не пишем)
 * @param name      имя слота: формула «№ + Тип + Группа», максимум 15 символов
 * @param group     № группы из таблицы (имя группы в ППК не пишется — только номер)
 */
data class UsoEntry(
    val slot: Int,
    val serialHex: String,
    val devType: Int,
    val name: String,
    val group: Int,
    val reactionMask: Int = 0   // маска реакций; 0 — взять дефолт по типу
)

/** Дефолтная маска реакций по типу УСО.
 *  Поддержаны ОБЕ нумерации:
 *  — внутренние коды DeviceTypes: 55=АМР-вход, 56=АМР-выход, 57=АМР-реле, 58=АМР;
 *  — приборные коды из экспорта: 183=вход, 184=выход, 185=реле, 186=АМР.
 *  МДА: 87=МДА-201-х (приборный аналог неизвестен), 62=МДА-101-1,
 *  91/93/92=МДА-201-хДР — реакции как у МДА-201 (пока считаем одинаковыми). */
private fun defaultReactionMask(devType: Int) = when (devType) {
    55, 183 -> 24832  // АМР-вход: R-норма(256) + зона1(8192) + зона2(16384)
    56, 184 -> 7168   // АМР-выход
    58, 186 -> 12     // АМР
    87, 91, 93, 92 -> 1292 // МДА-201-х/хДР
    62 -> 12          // МДА-101-1
    46, 71, 85 -> 397  // ИПД: пожар1(1)+тампер(4)+тест(8)+запылённость(128)+неиспр.(256)
    73, 78 -> 77       // ИПТ: пожар1(1)+тампер(4)+тест(8)+генерация(64)
    68, 69, 70 -> 8252 // УДП: тампер(4)+тест(8)+разряды(16+32)+зона1(8192)
    53, 86 -> 12       // ОР: тампер(4)+тест(8) — разряды только радиоканальным
    36, 49, 67 -> 270  // ИПР: пожар2(2)+тампер(4)+тест(8)+генерация(256)
    54 -> 24588        // АР: тампер(4)+тест(8)+зона1(8192)+зона2(16384)
    65, 66 -> 12       // МР-1 / МР-4: тампер + тест
    else -> 0
}



/**
 * UsoConfigWriter — заливка конфигурации УСО в ППК по WebSocket.
 *
 * Как это работает целиком:
 * 1. Строим очередь команд (buildCommands): старт-магия → для каждого слота
 *    стирание всех 12 регистров → запись фактических значений → сброс магии.
 * 2. Открываем WebSocket к ППК (ws://host:port/v2).
 * 3. Отправляем команды окном по WINDOW штук; следующая порция уходит только
 *    когда прибор подтвердил предыдущие — фиксированные паузы не нужны.
 * 4. По каждому подтверждению дёргаем onResult (успех/ошибка регистра),
 *    по исчерпанию очереди — закрываем соединение и зовём onComplete.
 *
 * Карта регистров подтверждена дампом прибора:
 *   USO_BASE = 33447 — начало таблицы слотов;
 *   слот = 12 регистров (0..11), см. раскладку в buildCommands;
 *   ZONE_BASE = 37237 — таблица зон, по 2 регистра на слот;
 *   ADDR = 222 — служебный регистр: запись сюда 0x11111111 разрешает
 *   изменение конфигурации, запись 0 — блокирует обратно.
 */
class UsoConfigWriter(
    private val host: String = "192.168.4.1", // стандартный адрес ППК в AP-режиме
    private val port: Int = 80,
    private val onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    private val onResult: (reg: Int, ok: Boolean) -> Unit = { _, _ -> },
    private val onError: (String) -> Unit = {},
    private val onComplete: () -> Unit = {} // нужен окну «Заливка завершена»
) {
    // ─── Адресное пространство ППК ───────────────────────────────────────────
    private val USO_BASE = 33447   // первый регистр слота №0
    private val SLOT_SIZE = 12     // регистров на слот
    private val ZONE_BASE = 37237  // таблица зон: 2 регистра на слот
    private val ADDR = 222         // служебный регистр (магия разрешения записи)
    private val START_MAGIC = 286331153 // 0x11111111 — «конфигурация разблокирована»
    private val WINDOW = 8         // сколько команд в полёте одновременно
    var cleanInternalSlots: List<Int> = emptyList() // слоты 249..252 к очистке перед заливкой

    // Флаги «что заливать». Стерание идёт всегда, а вот эти блоки — по желанию.
    // Сейчас всё выключено: нужны только серийник, тип, группа и имя.
    var writeDisabled = false      // регистр 2 — «слот отключён»
    var writeReactionMask = false  // регистр 4 — маска реакций
    var writeFireReactions = false // регистры 5..8 — реакции по пожаку
    var writeEvt = false           // регистр 9 —Evt-настройки
    var writeZones = false         // зона слота в ZONE_BASE

    /** Команда: в какой регистр какой JSON отправить. */
    private data class Cmd(val reg: Int, val json: String)

    // ─── Состояние сессии заливки ────────────────────────────────────────────
    private var client: OkHttpClient? = null       // держим, чтобы закрыть в close()
    private lateinit var ws: WebSocket             // само соединение
    private val queue = ArrayDeque<Cmd>()          // очередь неотправленных команд
    private var sent = 0                           // отправлено всего (вкл. не подтверждённые)
    private var ackedCount = 0                     // подтверждено прибором
    private var total = 0                          // размер очереди в начале
    private var doneNotified = false               // onComplete уже вызван? (защита от дубля)

    /** Точка входа: залить список устройств. Вызывается из PpkPickActivity. */
    fun writeUso(devices: List<UsoEntry>, socketFactory: SocketFactory? = null) {
        val cmds = buildCommands(devices)
        sent = 0; ackedCount = 0; total = cmds.size; doneNotified = false
        queue.clear(); queue.addAll(cmds)

        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)   // прибор отвечает быстро; долгий таймаут = нет связи
            .pingInterval(20, TimeUnit.SECONDS)    // держим канал живым на больших заливках
        if (socketFactory != null) builder.socketFactory(socketFactory)
        val c = builder.build()
        client = c

        ws = c.newWebSocket(
            Request.Builder().url("ws://$host:$port/v2").build(),
            listener
        )
    }

    /**
     * Строим очередь команд. Схема двухпроходная, на каждый слот:
     *
     *   Проход 1 — СТИРАНИЕ (гарантирует чистое состояние):
     *     регистры 0..9  → нули;
     *     регистры 10,11 → пустые строки (имя — строковый тип, не числовой);
     *     зона (если writeZones) → нули.
     *   Проход 2 — ЗАПИСЬ фактических значений:
     *     base+0  серийник (число из HEX);
     *     base+1  тип — ТОЛЬКО если devType > 0: ноль прибор игнорирует,
     *             а писать ноль поверх старого типа нельзя (останется мусор
     *             «Вход5/6/7» на приборе);
     *     base+2  «отключён» — только если writeDisabled;
     *     base+3  № группы;
     *     base+4..9  маска/реакции/evt — только по флагам;
     *     base+10 имя, символы 1–8 (страница 1);
     *     base+11 имя, символы 9–15 (страница 2).
     *
     * В начале — разрешение записи (магия в 222), в конце — блокировка (0).
     */
    private fun buildCommands(devices: List<UsoEntry>): List<Cmd> {
        val out = ArrayList<Cmd>()

        // Разрешаем изменение конфигурации
        out.add(Cmd(0, """{"addr":$ADDR,"write":0,"value":$START_MAGIC}"""))
        // ── Фаза 0: очистка внутренних сущностей ППК (249..252) ──
// По политике проекта при ПНР они не привязываются — стираем в ноль.
// Список слотов передаётся снаружи (из экрана заливки): где какие
// записи 249..252 — знает тот, кто читал список устройств.
for (slot in cleanInternalSlots) {
    val base = USO_BASE + slot * SLOT_SIZE
    for (off in 0 until SLOT_SIZE) {
        val reg = base + off
        out.add(if (off == 10 || off == 11) Cmd(reg, cmdStr(reg, ""))
                else Cmd(reg, cmd(reg, 0)))
    }
}

        for (d in devices) {
            // base — первый регистр текущего слота
            val base = USO_BASE + d.slot * SLOT_SIZE

            // ── Проход 1: стирание слота ──
            for (off in 0 until SLOT_SIZE) {
                val reg = base + off
                out.add(
                    if (off == 10 || off == 11) Cmd(reg, cmdStr(reg, ""))
                    else Cmd(reg, cmd(reg, 0))
                )
            }
            if (writeZones) {
                out.add(Cmd(ZONE_BASE + 2 * d.slot, cmd(ZONE_BASE + 2 * d.slot, 0)))
                out.add(Cmd(ZONE_BASE + 2 * d.slot + 1, cmd(ZONE_BASE + 2 * d.slot + 1, 0)))
            }

            // ── Проход 2: запись ──
            // HEX не разобрался в число — слот пропускаем (плохой/пустой HEX)
            val serial = d.serialHex.toLongOrNull(16) ?: continue

            out.add(Cmd(base, cmd(base, serial))) // серийник

            // Тип пишем только если он реально определён (см. шапку)
            if (d.devType > 0) out.add(Cmd(base + 1, cmd(base + 1, d.devType)))

            out.add(Cmd(base + 3, cmd(base + 3, d.group))) // группа

            // Имя: до 15 символов, раскладка КАК У САМОГО ПРИБОРА.
            // Подсмотрено в WebSocket-логе веб-интерфейса при переименовании
            // слотов (write 33505/33506 и 33493/33494):
            //   base+10 — символы 1–8 (страница 1, ёмкость 8 ячеек);
            //   base+11 — символы 9–15 (страница 2, до 7 ячеек).
            // Кодировка UTF-8, по одной ячейке на символ, без служебных
            // байтов — прибор сам разбирает строку.
            // Прибор склеивает страницу 2 только при полностью заполненной
            // странице 1: короткие имена читает лишь из base+10, а хвосты
            // в base+11 при неполной странице игнорирует. Поэтому пишем ОБЕ
            // страницы всегда: пустая страница 2 заодно стирает мусор от
            // старых заливок.
            out.add(Cmd(base + 10, cmdStr(base + 10, d.name.take(8))))
            out.add(Cmd(base + 11, cmdStr(base + 11, d.name.drop(8).take(7))))

            // Необязательные блоки — по флагам
            if (writeDisabled) out.add(Cmd(base + 2, cmd(base + 2, "false")))
           // Маска реакций: явное значение из UsoEntry или дефолт по типу.
            // Ноль не пишем — стирание слота уже обнулило регистр.
            val mask = if (d.reactionMask != 0) d.reactionMask
                       else defaultReactionMask(d.devType)
            android.util.Log.d("USO_MASK", "slot=${d.slot} devType=${d.devType} mask=$mask")
            if (mask != 0) out.add(Cmd(base + 4, cmd(base + 4, mask)))
        }

        // Блокируем конфигурацию обратно
        out.add(Cmd(0, """{"addr":$ADDR,"write":0,"value":0}"""))
        return out
    }


    // ─── Генераторы JSON-команд ──────────────────────────────────────────────
    // Число:  {"addr":222,"write":REG,"value":ЧИСЛО}
    private fun cmd(reg: Int, value: Any) = """{"addr":$ADDR,"write":$reg,"value":$value}"""
    // Строка: {"addr":222,"write":REG,"value":"СТРОКА"}  — так пишется имя
    private fun cmdStr(reg: Int, value: String) = """{"addr":$ADDR,"write":$reg,"value":"$value"}"""

    /**
     * pump() — двигатель очереди: добирает команды в окно отправки.
     * Условие (sent - ackedCount) < WINDOW = «в полёте меньше WINDOW команд».
     * Вызывается после onOpen и после каждого ack — так очередь сама
     * проталкивается без таймеров.
     */
    @Synchronized
    private fun pump() {
        while (queue.isNotEmpty() && (sent - ackedCount) < WINDOW) {
            val c = queue.poll() ?: break
            sent++
            ws.send(c.json)
        }
        onProgress(ackedCount.coerceAtMost(total), total) // прогресс UI
    }

    /** Слушатель WebSocket: подтверждения, пинг, разрыв. */
    private val listener = object : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            pump() // канал открыт — запускаем первый пакет команд
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            when {
                // Ответ на запись: содержит "result" (успех/ошибка конкретного регистра)
                text.contains("\"result\"") -> {
                    // Вытаскиваем номер регистра из ответа — для onResult (лог/диагностика)
                    val reg = Regex("\"write\":(\\d+)").find(text)
                        ?.groupValues?.get(1)?.toIntOrNull()
                    if (reg != null) onResult(reg, text.contains("\"result\":true"))

                    ackedCount++  // слот окна освободился
                    pump()        // проталкиваем очередь дальше

                    // Очередь исчерпана → закрываемся и сообщаем об успехе.
                    // doneNotified — защита, чтобы onComplete не вызывался дважды
                    if (total > 0 && ackedCount >= total && !doneNotified) {
                        doneNotified = true
                        try { ws.close(1000, "done") } catch (_: Exception) {}
                        onComplete()
                    }
                }
                // Пинг от прибора — отвечаем, иначе соединение рвётся
                text.contains("\"ping\"") -> ws.send("""{"ping":0}""")
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            // Если все команды уже подтверждены — прибор просто оборвал
            // соединение после завершения заливки. Это норма, а не ошибка:
            // молча фиксируем успех и не пугаем пользователя лишним окном.
            if (total > 0 && ackedCount >= total) {
                if (!doneNotified) {
                    doneNotified = true
                    onComplete()
                }
                return
            }
            // Настоящий разрыв посреди заливки — как раньше
            onError(
                "Соединение потеряно: ${t.message}. " +
                "Осталось отправить: ${total - ackedCount}. " +
                "Повторите заливку — уже записанные регистры перезапишутся без вреда."
            )
        }
    }

    /** Явное закрытие соединения. Вызывать из onDestroy активности. */
    fun close() {
        if (::ws.isInitialized) try { ws.close(1000, "done") } catch (_: Exception) {}
        client?.dispatcher?.executorService?.shutdown()
    }
}
