package com.example.devicescanner.data

// ─── Импорты ────────────────────────────────────────────────────────────────
// OkHttp тянет и WebSocket-клиент, и сокет-фабрику (нужна для привязки
// соединения к конкретному Wi-Fi интерфейсу устройства).
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import android.os.Handler
import android.os.Looper
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Одно устройство (слот ППК) для заливки.
 * Все поля уже приведены к финальному виду:
 * @param slot      индекс слота в ППК (№ строки таблицы минус 1, то есть 0..249;
 *                  PpkPickActivity передаёт r.num - 1. В buildCommands() второй
 *                  вычет НЕ делается — раньше он был, и таблица №1 уходила
 *                  в регистр 33435 мимо таблицы слотов. Исправлено 23.12.)
 * @param serialHex HEX устройства — пишется в регистр серийника как число.
 *                  Префикс 0x/0X допускается и снимается единообразно
 *                  (раньше одна часть приложения его допускала, а toLongOrNull(16) — нет)
 * @param devType   код типа из DeviceTypes (0 — тип не определён; такая строка
 *                  запрещена и отсекается в validate(), а не пропускается молча)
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

/**
 * Итог заливки для интерфейса — «трёхцветный» отчёт.
 *
 * @param okSlots         слоты, все регистры которых прибор подтвердил.
 *                        Заполняется ТОЛЬКО при полном успехе: если была хоть
 *                        одна ошибка, список пуст — заливка нужна повторная,
 *                        и считать «наполовину зелёным» её нельзя.
 * @param failedRegs      человекочитаемые строки с отказами:
 *                        «регистр 33447 (слот 1): прибор ответил отказом».
 * @param hadFullSuccess  true — только если НЕ было ни одного отказа,
 *                        ни таймаута, ни разрыва. Любой другой исход = false.
 */
data class FillReport(
    val okSlots: List<Int>,
    val failedRegs: List<String>,
    val hadFullSuccess: Boolean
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
 * Как это работает целиком (порядок обязателен):
 * 1. ПРОВЕРКА АДРЕСА ПРИБОРА — адрес прибора (поле "addr" в командах)
 *    уникален для каждого ППК/КС: 1..250, 0 — заводской. Он определяется
 *    при подключении детектором (PpkProbe.detectAddr) и хранится в
 *    PpkNetwork.addr. Если адрес не определён (-1) — заливка НЕ начинается:
 *    команды ушли бы на чужой адрес или в никуда.
 * 2. ВАЛИДАЦИЯ (validate) — ДО открытия соединения. Проверяем весь набор:
 *    HEX разбирается, слоты в диапазоне 0..249 (индексная нумерация) и не
 *    дублируются, тип определён. Любая ошибка → сообщение с номерами строк
 *    → НОЛЬ отправленных команд. Это закрывает P0-1 и P0-4 из ревью 21.12:
 *    раньше слот успевал стереться до проверки HEX, а «плохая» строка молча
 *    выпадала через continue.
 * 3. Строим очередь команд (buildCommands): старт-магия → очистка внутренних
 *    сущностей ППК (249..252, по политике проекта) → для каждого слота
 *    стирание всех 12 регистров → запись фактических значений → сброс магии.
 * 4. Открываем WebSocket к ППК (ws://host:port/v2).
 * 5. Отправляем команды окном по WINDOW штук; следующая порция уходит только
 *    когда прибор ПОДТВЕРДИЛ предыдущие — фиксированные паузы не нужны.
 * 6. P0-2 из ревью: счётчик двигают ТОЛЬКО ответы result:true. Первый
 *    result:false останавливает очередь, закрывает сессию и отдаёт частичный
 *    отчёт — сообщение «заливка завершена» возможно только при полном успехе.
 * 7. P1 из ревью: таймаут — 15 секунд без ответа = ошибка с частичным
 *    отчётом, диалог не висит вечно. Отказ ws.send тоже завершает операцию.
 *
 * Карта регистров подтверждена дампом прибора:
 *   USO_BASE = 33447 — начало таблицы слотов;
 *   слот = 12 регистров (0..11), см. раскладку в buildCommands;
 *   ZONE_BASE = 37237 — таблица зон, по 2 регистра на слот;
 *   ADDR — адрес САМОГО прибора (не регистр!): команда вида
 *   {"addr":X,"write":REG,"value":V} адресуется прибору с адресом X;
 *   запись write:0 со значением 0x11111111 разрешает изменение
 *   конфигурации, со значением 0 — блокирует обратно.
 *
 * Диагностика 23.12: сырой обмен (команды и ответы) пишется в logSink —
 * PpkPickActivity перенаправляет его в ws_log.txt. Нужен, чтобы увидеть,
 * чем именно прибор отвечает на первую служебную команду (разблокировку).
 */
class UsoConfigWriter(
    private val host: String = "192.168.4.1", // стандартный адрес ППК в AP-режиме
    private val port: Int = 80,
    private val onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    private val onResult: (reg: Int, ok: Boolean) -> Unit = { _, _ -> },
    private val onError: (String) -> Unit = {},
    private val onFillReport: (FillReport) -> Unit = {}, // итог заливки: раз и ровно один раз
    private val onComplete: () -> Unit = {} // нужен окну «Заливка завершена»
) {
    // ─── Адресное пространство ППК ───────────────────────────────────────────
    private val USO_BASE = 33447   // первый регистр слота с индексом 0
    private val SLOT_SIZE = 12     // регистров на слот
    private val ZONE_BASE = 37237  // таблица зон: 2 регистра на слот

    /**
     * Адрес прибора в командах — НЕ константа, а текущее значение из
     * PpkNetwork.addr. Его туда записал детектор адреса при подключении
     * (тот же адрес, на котором прошёл опрос слотов). getter читает
     * состояние на момент построения КАЖДОЙ команды — команда всегда
     * адресована актуальному прибору.
     */
    private val ADDR get() = PpkNetwork.addr

    private val START_MAGIC = 286331153 // 0x11111111 — «конфигурация разблокирована»
    private val WINDOW = 8         // сколько команд в полёте одновременно
    private val TOTAL_SLOTS = 250  // всего слотов в ППК (ограничение прибора)
    private val ACK_TIMEOUT_MS = 15_000L // P1: тишина от прибора дольше — ошибка, не вечное ожидание

    /** Слоты 249..252 к очистке перед заливкой (внутренние сущности ППК:
     *  шлейфы, СОУЭ, резерв, клапаны — при ПНР не привязываются). */
    var cleanInternalSlots: List<Int> = emptyList()

    // Флаги «что заливать». Стирание идёт всегда, а вот эти блоки — по желанию.
    // Сейчас всё выключено: нужны только серийник, тип, группа, имя и маска.
    var writeDisabled = false      // регистр 2 — «слот отключён»
    var writeFireReactions = false // регистры 5..8 — реакции по пожаку (пока не реализовано)
    var writeEvt = false           // регистр 9 — Evt-настройки (вопрос ИПД открыт, ждём решение)
    var writeZones = false         // зона слота в ZONE_BASE

    /** Куда писать сырой журнал обмена с прибором (диагностика).
     *  Активность подставляет сюда функцию записи в файл. */
    var logSink: ((String) -> Unit)? = null

    private fun logWs(dir: String, text: String) {
        try { logSink?.invoke("$dir $text") } catch (_: Exception) {}
    }

    // Флаг writeReactionMask удалён (P0-3): маска пишется ВСЕГДА — это осознанная
    // политика принудительной заливки («на пути стирается всё, наше УСО — записывается»).
    // Мёртвый флаг, который ни на что не влиял, только путал читателя.

    /** Команда: в какой регистр какой JSON отправить. */
    private data class Cmd(val reg: Int, val json: String)

    // ─── Состояние сессии заливки ────────────────────────────────────────────
    private var client: OkHttpClient? = null       // держим, чтобы закрыть в close()
    private lateinit var ws: WebSocket             // само соединение
    private val queue = ArrayDeque<Cmd>()          // очередь неотправленных команд
    private val sentRegs = ArrayDeque<Int>()       // регистры «в полёте» — ждём их подтверждения;
                                                   // по нему ловим дубликаты и посторонние ack (P0-2)
    private var ackedCount = 0                     // ПОДТВЕРЖДЕНО прибором (только result:true)
    private var total = 0                          // размер очереди в начале
    private var doneNotified = false               // итог уже отдан? (защита от двойного завершения)
    private var stopped = false                    // true после первого отказа — очередь не трогаем

    // ─── Накопители отчёта ───────────────────────────────────────────────────
    private val failedRegs = mutableListOf<String>()  // строки об отказах прибора
    private val okSlotSet = mutableSetOf<Int>()       // слоты с полностью подтверждёнными регистрами
    private val slotOfReg = mutableMapOf<Int, Int>()  // регистр → слот: чтобы в отказе назвать слот

    // ─── Таймер тишины (P1 из ревью) ─────────────────────────────────────────
    // Если прибор перестал отвечать, queue больше никто не проталкивает —
    // раньше диалог висел вечно. Теперь через ACK_TIMEOUT_MS завершаемся честно.
    private val handler = Handler(Looper.getMainLooper())
    private val ackTimeout = object : Runnable {
        override fun run() {
            if (doneNotified || stopped) return
            finishWithProblem(
                "Прибор перестал отвечать: подтверждено $ackedCount из $total команд. " +
                "Повторите заливку — записанное перезапишется без вреда."
            )
        }
    }

    // ─── ВАЛИДАЦИЯ (P0-1, P0-4) ──────────────────────────────────────────────
    // Проверяем ВЕСЬ набор до открытия соединения. Принцип: одна ошибка —
    // пакет целиком не уходит. Никаких «половинных» заливок и молчаливых пропусков.
    //
    // Возвращает список проблем; пустой список = можно заливать.
    fun validate(devices: List<UsoEntry>): List<String> {
        val errs = mutableListOf<String>()

        devices.forEachIndexed { i, d ->
            val row = i + 1 // номер строки таблицы — чтобы пользователь нашёл её сразу

            // Слот приходит уже в индексной нумерации 0..249 (PpkPickActivity
            // передаёт r.num - 1). № строки таблицы = d.slot + 1.
            if (d.slot !in 0 until TOTAL_SLOTS)
                errs.add("строка $row (${d.name}): № ${d.slot + 1} вне диапазона 1..$TOTAL_SLOTS")

            // HEX: единый разбор со снятием префикса 0x/0X. Раньше toLongOrNull(16)
            // не переваривал префикс, а другие части приложения его допускали —
            // одна и та же строка вела себя по-разному (P0-1).
            if (d.serialHex.trim().removePrefix("0x").removePrefix("0X").toLongOrNull(16) == null)
                errs.add("строка $row (${d.name}): HEX «${d.serialHex}» не разбирается")

            // Тип: 0 = «не определён». Раньше такая строка проходила и слот
            // оставался стёртым с мусорным типом. Теперь — отказ пакета.
            if (d.devType == 0)
                errs.add("строка $row (${d.name}): тип устройства не определён")
        }

        // Дубликаты слотов: два УСО на один слот = второе затёрло первое,
        // и потерю видно только по экспорту. Отсекаем на берегу.
        devices.groupBy { it.slot }
            .filterValues { it.size > 1 }
            .forEach { (s, _) ->
                errs.add("слот ${s + 1} указан для нескольких устройств")
            }

        return errs
    }

    /** Точка входа: залить список устройств. Вызывается из PpkPickActivity. */
    fun writeUso(devices: List<UsoEntry>, socketFactory: SocketFactory? = null) {
        // Шаг 0: адрес прибора. Без него не начинаем НИКОГДА: -1 значит
        // «детектор адреса не запускался или не нашёл прибор» — команды
        // с "addr":-1 не имеют смысла и отправлять их нельзя.
        val deviceAddr = PpkNetwork.addr
        if (deviceAddr !in 0..250) {
            onError(
                "Адрес прибора не определён. " +
                "Вернитесь на экран подключения и выполните его заново — " +
                "приложение само найдёт адрес прибора."
            )
            return
        }
        logWs(">>>", "=== ЗАЛИВКА НА АДРЕС $deviceAddr ===")

        // Шаг 1: валидация. Прибор ещё не тронут — можно спокойно отказать.
        val problems = validate(devices)
        if (problems.isNotEmpty()) {
            onError("Заливка отменена, прибор не тронут:\n" + problems.joinToString("\n"))
            return
        }

        // Шаг 2: очередь команд. HEX здесь уже разобран, continue в цикле нет
        // — ветки «очистили слот и забыли» больше не существует (P0-1).
        val cmds = buildCommands(devices)
        if (cmds.isEmpty()) return // страховка; при нормальном ходе не случается

        // Шаг 3: сброс состояния сессии
        sentRegs.clear(); ackedCount = 0; total = cmds.size
        doneNotified = false; stopped = false
        queue.clear(); queue.addAll(cmds)
        failedRegs.clear(); okSlotSet.clear(); slotOfReg.clear()

        // Шаг 4: соединение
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
     * Строим очередь команд. Схема на каждый слот:
     *
     *   Фаза 0 — очистка внутренних сущностей ППК (249..252):
     *     по политике проекта при ПНР они не привязываются — стираем в ноль,
     *     чтобы не занимали список и не путали при сверках.
     *   Проход 1 — СТИРАНИЕ (гарантирует чистое состояние):
     *     регистры 0..9  → нули;
     *     регистры 10,11 → пустые строки (имя — строковый тип, не числовой);
     *     зона (если writeZones) → нули.
     *   Проход 2 — ЗАПИСЬ фактических значений:
     *     base+0  серийник (число из HEX);
     *     base+1  тип — ТОЛЬКО если devType > 0: ноль прибор игнорирует,
     *             а писать ноль поверх старого типа нельзя (останется мусор
     *             «Вход5/6/7» на приборе); devType == 0 отсечён в validate();
     *     base+2  «отключён» — только если writeDisabled;
     *     base+3  № группы;
     *     base+4  маска реакций — ВСЕГДА (политика принудительной заливки);
     *     base+10 имя, символы 1–8 (страница 1);
     *     base+11 имя, символы 9–15 (страница 2).
     *
     * В начале — разрешение записи (магия на адрес прибора), в конце —
     * блокировка (значение 0 на тот же адрес).
     */
    private fun buildCommands(devices: List<UsoEntry>): List<Cmd> {
        val out = ArrayList<Cmd>()

        // Разрешаем изменение конфигурации: write:0 на АДРЕС ПРИБОРА
        // со значением 0x11111111. Адрес берётся из PpkNetwork.addr —
        // тот же, на котором прошёл опрос.
        out.add(Cmd(0, """{"addr":$ADDR,"write":0,"value":$START_MAGIC}"""))

        // ── Фаза 0: очистка внутренних сущностей ППК (249..252) ──
        // По политике проекта при ПНР они не привязываются — стираем в ноль.
        // Список слотов задаётся снаружи: writer.cleanInternalSlots = listOf(...)
        // Список может быть пуст — тогда фаза не добавляет ни одной команды.
        for (slot in cleanInternalSlots) {
            val base = USO_BASE + slot * SLOT_SIZE
            for (off in 0 until SLOT_SIZE) {
                val reg = base + off
                out.add(
                    if (off == 10 || off == 11) Cmd(reg, cmdStr(reg, ""))
                    else Cmd(reg, cmd(reg, 0))
                )
            }
            if (writeZones) {
                out.add(Cmd(ZONE_BASE + 2 * slot, cmd(ZONE_BASE + 2 * slot, 0)))
                out.add(Cmd(ZONE_BASE + 2 * slot + 1, cmd(ZONE_BASE + 2 * slot + 1, 0)))
            }
        }

        for (d in devices) {
            // base — первый регистр текущего слота.
            // Слот приходит УЖЕ в индексной нумерации 0..249 (PpkPickActivity
            // передаёт r.num - 1), поэтому второго вычета здесь БЫТЬ НЕ ДОЛЖНО:
            // раньше было (d.slot - 1), и таблица №1 уходила в регистр 33435 —
            // мимо таблицы слотов. Исправлено 23.12 (фикс двойного вычета).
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
            // HEX уже проверен в validate() — разбор не может провалиться.
            // Бывший «?: continue» удалён: он молча оставлял слот стёртым (P0-1).
            val serial = d.serialHex.trim()
                .removePrefix("0x").removePrefix("0X").toLong(16)

            out.add(Cmd(base, cmd(base, serial))) // серийник

            // Тип пишем только если он реально определён (см. шапку);
            // validate() уже гарантировал devType > 0.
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
            // Пишется ВСЕГДА — это политика принудительной заливки:
            // «на пути стирается всё, наше УСО и его маска — записываются».
            // Ноль не пишем — стирание слота уже обнулило регистр.
            val mask = if (d.reactionMask != 0) d.reactionMask
                       else defaultReactionMask(d.devType)
            android.util.Log.d("USO_MASK", "slot=${d.slot + 1} devType=${d.devType} mask=$mask")
            if (mask != 0) out.add(Cmd(base + 4, cmd(base + 4, mask)))

            // Запоминаем принадлежность регистров слоту — для отчёта об отказах:
            // прибор отвечает номером регистра, а пользователю нужен СЛОТ.
            // Храним индекс 0..249; в сообщениях показываем как № строки (+1).
            for (off in 0 until SLOT_SIZE) slotOfReg[base + off] = d.slot
        }

        // Блокируем конфигурацию обратно: write:0 со значением 0
        out.add(Cmd(0, """{"addr":$ADDR,"write":0,"value":0}"""))
        return out
    }

    // ─── Генераторы JSON-команд ──────────────────────────────────────────────
    // P1 из ревью: кавычка или обратная косая черта в имени (например, в названии
    // группы) ломали JSON. Экранируем оба символа для ВСЕХ строковых команд.
    private fun jsonEsc(s: String) =
        s.replace("\\", "\\\\").replace("\"", "\\\"")

    // Число:  {"addr":X,"write":REG,"value":ЧИСЛО} — X = адрес прибора
    private fun cmd(reg: Int, value: Any) = """{"addr":$ADDR,"write":$reg,"value":$value}"""

    // Строка: {"addr":X,"write":REG,"value":"СТРОКА"}  — так пишется имя
    private fun cmdStr(reg: Int, value: String) =
        """{"addr":$ADDR,"write":$reg,"value":"${jsonEsc(value)}"}"""

    /**
     * pump() — двигатель очереди: добирает команды в окно отправки.
     * Условие sentRegs.size < WINDOW = «в полёте меньше WINDOW команд».
     * Раньше окно считалось как (sent − ackedCount), но ack мог прийти
     * с отказом или дублем — счётчик разъезжался с реальностью (P0-2).
     * Теперь окно — это ровно стек неотвеченных регистров.
     *
     * Вызывается после onOpen и после каждого успешного ack.
     * При каждом запуске перезапускаем таймер тишины: пока команды уходят
     * и подтверждаются — таймер не срабатывает; встала очередь — сработает.
     */
    @Synchronized
    private fun pump() {
        if (stopped) return // после отказа очередь заморожена навсегда этой сессии

        while (queue.isNotEmpty() && sentRegs.size < WINDOW) {
            val c = queue.poll() ?: break
            sentRegs.addLast(c.reg)
            logWs(">>>", c.json)
            val sentOk = ws.send(c.json)
            if (!sentOk) {
                // P1 из ревью: возврат send раньше молча игнорировался —
                // команда пропадала, а окно ждало ack, который не придёт.
                finishWithProblem(
                    "Не удалось отправить команду в прибор (регистр ${c.reg}). " +
                    "Проверьте связь и повторите заливку."
                )
                return
            }
        }
        onProgress(ackedCount.coerceAtMost(total), total) // прогресс UI

        // Таймер тишины: работает только пока есть неотвеченные команды.
        handler.removeCallbacks(ackTimeout)
        if (sentRegs.isNotEmpty()) handler.postDelayed(ackTimeout, ACK_TIMEOUT_MS)
    }

    /** Слушатель WebSocket: подтверждения, пинг, разрыв. */
    private val listener = object : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            pump() // канал открыт — запускаем первый пакет команд
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            logWs("<<<", text) // сырой ответ прибора — в журнал (диагностика)
            when {
                // Ответ на запись: содержит "result" (успех/ошибка конкретного регистра)
                text.contains("\"result\"") -> {
                    // Вытаскиваем номер регистра из ответа — для сопоставления
                    // с отправленной командой (P0-2: раньше поле могли и не смотреть)
                    val reg = Regex("\"write\":(\\d+)").find(text)
                        ?.groupValues?.get(1)?.toIntOrNull()
                    val ok = text.contains("\"result\":true")

                    // ── ОТКАЗ ПРИБОРА: главный фикс P0-2 ──
                    // Раньше ackedCount++ срабатывал на ЛЮБОЙ result — и все
                    // 3000 отказов превращались в «Заливка завершена».
                    // Теперь первый false останавливает всё и даёт частичный отчёт.
                    if (!ok) {
                        val slot = reg?.let { slotOfReg[it] }
                        // reg == 0 — это не слот, а команда разблокировки/блокировки
                        // (write:0 на адрес прибора). Даём человеческое имя.
                        val what = when {
                            reg == 0 -> "команда разблокировки/блокировки конфигурации (addr=$ADDR)"
                            slot != null -> "регистр $reg (слот ${slot + 1})"
                            else -> "регистр $reg"
                        }
                        failedRegs.add("$what: прибор ответил отказом")
                        if (reg != null) onResult(reg, false)
                        finishWithProblem(
                            "Прибор отклонил $what. " +
                            "Заливка остановлена: подтверждено $ackedCount из $total команд."
                        )
                        return
                    }

                    if (reg != null) onResult(reg, true)

                    // Сопоставляем ack с отправленной командой (P0-2).
                    // Если протокол прислал ответ БЕЗ номера регистра — отличить его
                    // от дубля нечем; принимаем, но окно всё равно опирается
                    // на порядок, а таймаут страхует от зависания.
                    if (reg == null || sentRegs.removeFirstOccurrence(reg)) {
                        ackedCount++ // слот окна освободился
                        pump()       // проталкиваем очередь дальше

                        // Очередь исчерпана → закрываемся и сообщаем об успехе.
                        // Успех объявляем ТОЛЬКО когда все команды подтверждены.
                        if (total > 0 && ackedCount >= total && !doneNotified) {
                            finishSuccess()
                        }
                    } else {
                        // Повтор уже учтённого ack или посторонний регистр:
                        // счётчик не двигаем, окно не освобождаем — только в лог.
                        android.util.Log.d("USO_ACK", "повторный/посторонний ack: reg=$reg")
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
                if (!doneNotified) finishSuccess()
                return
            }
            // Настоящий разрыв посреди заливки — завершаем с частичным отчётом
            finishWithProblem(
                "Соединение потеряно: ${t.message}. " +
                "Подтверждено $ackedCount из $total команд. " +
                "Повторите заливку — уже записанные регистры перезапишутся без вреда."
            )
        }
    }

    /**
     * Единственная точка полного успеха: все команды подтверждены result:true.
     * Отдаём отчёт с зелёными слотами, закрываем соединение, зовём onComplete.
     */
    private fun finishSuccess() {
        doneNotified = true
        handler.removeCallbacks(ackTimeout)
        onFillReport(
            FillReport(
                okSlots = slotOfReg.values.distinct().sorted(),
                failedRegs = emptyList(),
                hadFullSuccess = true
            )
        )
        try { ws.close(1000, "done") } catch (_: Exception) {}
        onComplete()
    }

    /**
     * Единственная точка отказа: стоп очереди, частичный отчёт, честное
     * сообщение. Защита doneNotified гарантирует «ровно один раз» —
     * таймаут, разрыв и отказ прибора не могут задвоить завершение.
     */
    private fun finishWithProblem(message: String) {
        if (doneNotified) return
        doneNotified = true
        stopped = true
        handler.removeCallbacks(ackTimeout)
        // Зелёные слоты при отказе НЕ объявляем: сессия оборвана, честный
        // статус только один — «заливка не завершена, повторите».
        onFillReport(
            FillReport(
                okSlots = emptyList(),
                failedRegs = failedRegs.toList(),
                hadFullSuccess = false
            )
        )
        onError(message)
        try { ws.close(1000, "error") } catch (_: Exception) {}
        onComplete()
    }

    /** Явное закрытие соединения. Вызывать из onDestroy активности. */
    fun close() {
        handler.removeCallbacks(ackTimeout) // убираем таймер, чтобы не сработал после закрытия
        if (::ws.isInitialized) try { ws.close(1000, "done") } catch (_: Exception) {}
        client?.dispatcher?.executorService?.shutdown()
    }
}
