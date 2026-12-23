package com.example.devicescanner.ui

// ─── Импорты ────────────────────────────────────────────────────────────────
// Сетевой блок: привязка соединения к конкретному Wi-Fi сети прибора
// через ConnectivityManager (только Android 10+ — см. проверку версии ниже).
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.data.DeviceTypes
import com.example.devicescanner.data.FillReport
import com.example.devicescanner.data.KnownNetworks
import com.example.devicescanner.data.KeepAlive
import com.example.devicescanner.data.PpkNetwork
import com.example.devicescanner.data.UsoConfigWriter
import com.example.devicescanner.data.UsoEntry
import android.os.Handler
import android.os.Looper
import com.example.devicescanner.data.CurrentWifi
import java.io.File

/**
 * Экран выбора таблицы для заливки: ЖК/Дом → ППК/КС → подтверждение → заливка.
 * Читает таблицы приложения напрямую (CSV), без промежуточных файлов.
 * HEX частей блоков АМР-4 вычисляется от HEX базы; если в таблице пуст
 * и сама база — HEX берётся с сайта по её производственному серийнику.
 *
 * Правки по ревью 21.12:
 *  — P0-3: в окне подтверждения явно перечислено, что сотрётся на слотах;
 *  — P1: повторное onAvailable больше не запускает заливку второй раз —
 *    заливка защищена флагом fillStarted. Раннюю версию «снимаем колбэк сразу
 *    после первого срабатывания» отменили (фикс 23.12): снятие регистрации
 *    освобождало сеть WifiNetworkSpecifier, и соединение с прибором рвалось
 *    посреди заливки (EPERM / Software caused connection abort).
 *  — P1: неполный набор HEX останавливает заливку со списком пропущенных
 *    строк, вместо «краткого уведомления и записи дальше»;
 *  — P1: тип устройства определяется ТОЛЬКО по заводскому серийнику —
 *    HEX больше не подставляется вместо серийника (см. devTypeFor);
 *  — итог заливки показывается по отчёту писателя (FillReport):
 *    зелёный только при полном подтверждении, красный со списком отказов.
 *  — фикс 23.12: сырой журнал обмена WebSocket пишется в ws_log.txt
 *    (диагностика прибора: отказ в записи первой служебной команды).
 *  — фикс 23.12: двойное окно об одном отказе («Ошибка заливки» поверх
 *    «Заливка НЕ завершена») убрано — ошибка показывается, только если
 *    отчёт ещё не пришёл.
 *
 * Keep-alive (гипотеза 23.12: AP прибора умирает через ~5 минут бездействия):
 *  — экран выбора таблицы — главный источник «бездействия»: пользователь
 *    листает ЖК/Дома и таблицы по много минут, и в прибор не летит ни
 *    одного пакета;
 *  — KeepAlive раз в минуту шлёт безобидное чтение на адрес прибора —
 *    точка доступа не засыпает;
 *  — ПЕРЕД заливкой keep-alive останавливается (шина RS-485 одна,
 *    рабочая сессия без конкурентов), ПОСЛЕ отчёта — включается обратно.
 *  — ДИАГНОСТИКА 23.12: keep-alive ВЫКЛЮЧЕН флагом KEEPALIVE_ENABLED —
 *    отдельное WS-соединение прибивает сессии других компонентов шлюза
 *    и может провоцировать «переезды» адресов. После стабилизации вернуть
 *    в true.
 */
class PpkPickActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout

    /**
     * Предохранитель от повторного запуска заливки (P1 ревью).
     * Android может доставить событие доступности сети дважды; без флага
     * каждый запуск собирал бы нового писателя поверх работающего.
     * Ставится в true при первом заходе в write(); сбрасывается, когда
     * пользователю снова разрешено повторить заливку руками.
     */
    private var fillStarted = false

    /** Признак «итоговый отчёт уже показан». Если отчёт писателя пришёл,
     *  он уже показал итог — второе окно об ошибке не нужно (фикс 23.12). */
    private var reportShown = false

    /** Ссылка на активный колбэк запроса сети в reconnect(). Снимаем
     *  ПРЕДЫДУЩУЮ регистрацию перед новым запросом — и только там.
     *  Снимать колбэк в onAvailable нельзя (регресс P1 от 21.12): сеть
     *  запроса WifiNetworkSpecifier живёт, пока жив запрос, и её
     *  освобождение рвало соединение с прибором посреди заливки. */
    private var reconnectCb: ConnectivityManager.NetworkCallback? = null

    /** Keep-alive точки доступа прибора. Живёт всё время экрана, кроме
     *  активной заливки — тогда прибору шлём только команды заливки. */
    private var keepAlive: KeepAlive? = null

    // Строка таблицы в сыром виде — до вычисления HEX
    private class RawRow(
        val num: Int, val type: String, val serial: String,
        val prodSerial: String, val group: Int,
        val parentCode: String, val name: String
    )

    private class TableData(
        val section: String, val floor: String,
        val devices: List<UsoEntry>,      // готовые к заливке
        val pending: List<RawRow>,        // части блоков: HEX посчитаем после загрузки базы
        val lookup: Map<String, String>,  // блок (parentCode) → серийник базы для запроса на сайт
        val skippedNoHex: Int             // плановые/офлайн без HEX и без блока
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 32)
        }
        scroll.addView(listContainer)
        setContentView(scroll)
        showFolders()
        startKeepAlive()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Экран закрывается — освобождаем запрос сети, если он ещё висит
        reconnectCb?.let { cb ->
            try {
                getSystemService(ConnectivityManager::class.java)
                    .unregisterNetworkCallback(cb)
            } catch (_: Exception) {}
        }
        reconnectCb = null
        // И keep-alive: он привязан к этому экрану и не должен жить дольше
        keepAlive?.stop()
        keepAlive = null
    }

    /**
     * Запуск keep-alive точки доступа. Адрес прибора берём из PpkNetwork —
     * тот же, на котором пройдёт заливка. Если адрес не определён
     * (прямой заход на экран без подключения), KeepAlive сам молча не
     * стартует — будить некого.
     */
    private fun startKeepAlive() {
        // ── Флаг-убийца keep-alive (диагностика 23.12) ──
        // Причина: KeepAlive держит ОТДЕЛЬНОЕ WS-соединение к шлюзу. Если у
        // шлюза один WS-клиент за раз, соединение keep-alive прибивает сессии
        // других компонентов (и наоборот) и может провоцировать пересканирование
        // шины RS-485 — отсюда «переезды» адресов 225/227. На время диагностики
        // выключен. После стабилизации адресов вернуть в true.
        val KEEPALIVE_ENABLED = false
        if (!KEEPALIVE_ENABLED) return

        keepAlive?.stop()
        keepAlive = KeepAlive(
            socketFactory = PpkNetwork.network?.socketFactory,
            addr = PpkNetwork.addr
        ).also { it.start() }
    }

    // ---------- Уровень 1: список ЖК/Дом ----------

    private fun showFolders() {
        title = "Выбор ЖК/Дома"
        listContainer.removeAllViews()
        val root = getExternalFilesDir(null) ?: return
        val folders = root.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: return
        listContainer.addView(button("← Назад") { finish() })
        if (folders.isEmpty()) {
            listContainer.addView(label("Нет ЖК/Домов. Сначала создайте их в главном меню."))
            return
        }
        folders.forEach { f ->
            val count = tablesIn(f).size
            listContainer.addView(
                button("${f.name} — ППК/КС: $count", big = true) { showTables(f) }
            )
        }
    }

    // ---------- Уровень 2: список ППК/КС внутри ЖК ----------

    private fun showTables(folder: File) {
        title = folder.name
        listContainer.removeAllViews()
        listContainer.addView(button("← Назад к ЖК/Домам") { showFolders() })
        val tables = tablesIn(folder)
        if (tables.isEmpty()) {
            listContainer.addView(label("В этом ЖК/Доме нет ППК/КС"))
            return
        }
        tables.forEach { t ->
            val d = parseTable(t)
            if (d == null) return@forEach
            val meta = buildString {
                if (d.section.isNotBlank() || d.floor.isNotBlank())
                    append("секция ${d.section}, этаж ${d.floor} — ")
                append("залить: ${d.devices.size + d.pending.size}")
                if (d.lookup.isNotEmpty()) append(", HEX баз с сайта: ${d.lookup.size}")
                if (d.skippedNoHex > 0) append(", пропущено без HEX: ${d.skippedNoHex}")
            }
            listContainer.addView(
                button("${t.nameWithoutExtension} — $meta", big = true) {
                    confirmAndWrite(t, d)
                }
            )
        }
    }

    // ---------- Разбор таблицы (формат как в loadTable) ----------

    private fun parseTable(file: File): TableData? {
        return try {
            var section = ""
            var floor = ""
            var mode = "DEVICES"
            var headerSeen = false
            val groupNames = HashMap<Int, String>()
            val raw = ArrayList<RawRow>()

            file.readLines().forEach { rawLine ->
                val t = rawLine.trim()
                when {
                    t.startsWith("#TABLE") -> {
                        val p = t.split(";")
                        section = p.firstOrNull { it.startsWith("Секция=") }
                            ?.removePrefix("Секция=")?.trim() ?: ""
                        floor = p.firstOrNull { it.startsWith("Этаж=") }
                            ?.removePrefix("Этаж=")?.trim() ?: ""
                        return@forEach
                    }
                    t.startsWith("#GROUPS") -> { mode = "GROUPS"; return@forEach }
                    t.startsWith("#DEVICES") -> { mode = "DEVICES"; return@forEach }
                    t.isEmpty() -> return@forEach
                }
                if (mode == "GROUPS") {
                    val p = t.split(";")
                    if (p.size >= 2) {
                        val no = p[0].trim().toIntOrNull() ?: return@forEach
                        groupNames[no] = p[1].trim()
                    }
                    return@forEach
                }
                val p = t.split(";")
                if (p[0].trim() == "№") { headerSeen = true; return@forEach }
                val num = p[0].trim().toIntOrNull() ?: return@forEach

                var type = ""
                var serial = ""
                var prodSerial = ""
                var group = 0
                var parentCode = ""
                when {
                    // Новый формат: №;Тип;Серийный;HEX;№группы;Блок
                    headerSeen && p.size >= 5 -> {
                        type = p[1].trim()
                        prodSerial = p[2].trim()
                        serial = p[3].trim()
                        group = p[4].trim().toIntOrNull() ?: 0
                        parentCode = p.getOrNull(5)?.trim() ?: ""
                    }
                    // Старая раскладка: №;Этаж;Квартира;Группа;Тип;Серийный
                    p.size >= 6 -> { type = p[4].trim(); serial = p[5].trim() }
                    // Старый devices: №;Тип;HEX
                    p.size >= 3 -> { type = p[1].trim(); serial = p[2].trim() }
                    else -> return@forEach
                }
                // Имя слота — та же формула, что и в карточке таблицы:
                // № + Тип + НазваниеГруппы (без группы — без хвоста).
                // Примеры: «4ИПДкор1», «20АМР», «6ИПД».
                // У приборного лимита 15 символов запас большой; резку на
                // регистры (7 + 8) делает UsoConfigWriter.
                // Формулу считаем ЗДЕСЬ, один раз: оба места заливки
                // (обычная и после догрузки HEX с сайта) берут готовый r.name.
                val groupName = groupNames[group]?.takeIf { it.isNotBlank() } ?: ""
                raw.add(
                    RawRow(
                        num, type, serial, prodSerial, group, parentCode,
                        "$num$type$groupName"
                    )
                )
            }

            // ---- HEX: готовые записи + вычисление частей блоков ----
            val resolved = HashMap<Int, String>()
            raw.forEach { r ->
                if (r.serial.isNotBlank() && r.serial != "0") resolved[r.num] = r.serial.uppercase()
            }
            val lookup = LinkedHashMap<String, String>()
            raw.filter { it.parentCode.isNotBlank() }.groupBy { it.parentCode }
                .forEach { (parent, blockRows) ->
                    val base = blockRows.firstOrNull { it.prodSerial.isNotBlank() }
                    val baseHex = base?.serial?.takeIf { it.isNotBlank() }
                    if (baseHex != null) {
                        // База известна — раскладываем части локально: baseHex − offset
                        blockRows.forEach { r ->
                            if (resolved.containsKey(r.num)) return@forEach
                            val hex = if (r.prodSerial.isNotBlank()) baseHex
                                      else DeviceTypes.AMR4.subDevices
                                          .firstOrNull { it.title == r.type }
                                          ?.let { DeviceTypes.partHex(baseHex, it.offset) }
                            if (hex != null) resolved[r.num] = hex.uppercase()
                        }
                    } else {
                        // База без HEX — возьмём с сайта по её серийнику
                        base?.prodSerial?.takeIf { it.isNotBlank() }?.let { lookup[parent] = it }
                    }
                }

            val devices = ArrayList<UsoEntry>()
            val pending = ArrayList<RawRow>()
            var skipped = 0
            raw.forEach { r ->
                val hex = resolved[r.num]
                if (hex != null) {
                    devices.add(
                        UsoEntry(
                            // Слот — номер строки минус 1 (индексная нумерация 0..249).
                            // Согласовано с UsoConfigWriter: validate() проверяет 0..249,
                            // а buildCommands() берёт d.slot БЕЗ второго вычета (P0-4).
                            slot = r.num - 1,
                            serialHex = hex,
                            // P1 ревью: тип определяем ТОЛЬКО по заводскому серийнику.
                            // Раньше при пустом серийнике подставлялся HEX — строка
                            // «123119» разбиралась как код 119 → тип 50 (несуществующий
                            // УДП). Теперь HEX в devTypeFor не попадает: пустой
                            // серийник у несоставного УСО даст devType 0, и такую
                            // строку отсечёт validate() с внятной причиной.
                            // Для частей блоков (АМРвход1, МДА-201-2 №3) тип берётся
                            // по названию субдевайса — серийник там и не нужен.
                            devType = DeviceTypes.devTypeFor(r.prodSerial, r.type) ?: 0,
                            name = r.name,
                            group = r.group
                        )
                    )
                } else if (r.parentCode.isNotBlank()) {
                    pending.add(r) // HEX посчитаем после загрузки базы
                } else {
                    skipped++ // плановые и офлайн-привязки — заливать нечего
                }
            }

            if (devices.isEmpty() && pending.isEmpty()) null
            else TableData(section, floor, devices, pending, lookup, skipped)
        } catch (e: Exception) {
            null
        }
    }

    // ---------- Подтверждение и заливка ----------

    /**
     * Окно подтверждения (P0-3 ревью: пользователь должен знать, ЧТО сотрётся).
     * Режим заливки — принудительный: слоты берутся ровно из таблицы,
     * всё, что стоит на них сейчас (реакции, события, привязки других
     * устройств), стирается и перезаписывается. Оговорка про внутренние
     * слоты прибора: они чистятся только если задан cleanInternalSlots.
     */
    private fun confirmAndWrite(table: File, d: TableData) {
        val msg = buildString {
            if (d.section.isNotBlank() || d.floor.isNotBlank())
                append("секция ${d.section}, этаж ${d.floor}\n")
            append("Устройств: ${d.devices.size + d.pending.size}")
            if (d.lookup.isNotEmpty())
                append("\nHEX баз блоков возьму с сайта: ${d.lookup.size}")
            if (d.skippedNoHex > 0)
                append("\nПропущено без HEX (плановые): ${d.skippedNoHex}")
            append("\n\nВнимание: указанные слоты будут перезаписаны целиком — ")
            append("реакции, события и прежние привязки на них стираются безвозвратно. ")
            append("Восстановить можно только контрольным экспортом, снятым до заливки.")
        }
        AlertDialog.Builder(this)
            .setTitle("Залить в ППК: ${table.nameWithoutExtension}?")
            .setMessage(msg)
            .setPositiveButton("Залить") { _, _ -> startWrite(d) }
            .setNegativeButton("Отмена", null) // явный отказ до старта — на прибор не идём
            .show()
    }

    /**
     * Догрузка HEX баз блоков с сайта производителя.
     *
     * P1 ревью: раньше при частичном результате (часть баз получена, часть
     * нет) заливка продолжалась с усечённым набором. Теперь ЛЮБАЯ неполнота
     * останавливает заливку целиком с перечнем пропущенных строк — прибор
     * не трогаем, пока состав пакета не будет окончательным.
     */
    private fun startWrite(d: TableData) {
        if (d.lookup.isEmpty()) { write(d.devices); return }
        title = "Получаю HEX баз с сайта…"
        Thread {
            val fetched = HashMap<String, String>()
            // Названия блоков для читаемого отчёта: parentCode → серийник базы
            d.lookup.forEach { (parent, sn) ->
                val hex = fetchHexFromSite(sn)
                if (hex != null) fetched[parent] = hex.uppercase()
            }
            runOnUiThread {
                if (fetched.isEmpty() && d.lookup.isNotEmpty()) {
                    Toast.makeText(
                        this,
                        "HEX баз блоков не получен с сайта — заливка отменена",
                        Toast.LENGTH_LONG
                    ).show()
                    return@runOnUiThread
                }

                // Собираем итоговый состав и список «чего не хватило»
                val all = ArrayList(d.devices)
                val missing = mutableListOf<String>() // строки, которые НЕ попали в пакет
                d.pending.groupBy { it.parentCode }.forEach { (parent, rows) ->
                    val baseHex = fetched[parent]
                    if (baseHex == null) {
                        // База так и не получена — все её части в список пропущенных
                        rows.forEach { r ->
                            missing.add("${r.name} — HEX базы не получен с сайта")
                        }
                        return@forEach
                    }
                    rows.forEach { r ->
                        val hex = if (r.prodSerial.isNotBlank()) baseHex
                                  else DeviceTypes.AMR4.subDevices
                                      .firstOrNull { it.title == r.type }
                                      ?.let { DeviceTypes.partHex(baseHex, it.offset) }
                        if (hex == null) {
                            missing.add("${r.name} — HEX части не вычислен от базы")
                            return@forEach
                        }
                        all.add(
                            UsoEntry(
                                slot = r.num - 1,
                                serialHex = hex.uppercase(),
                                // Только заводской серийник (см. комментарий в parseTable)
                                devType = DeviceTypes.devTypeFor(r.prodSerial, r.type) ?: 0,
                                name = r.name,
                                group = r.group
                            )
                        )
                    }
                }
                all.sortBy { it.slot }

                // Неполный состав = заливка отменена целиком (P1 ревью).
                // Показываем КАЖДУЮ пропущенную строку — инженер сразу увидит,
                // что дополучить (повторный запрос на сайт, скан QR и т.п.).
                if (missing.isNotEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("HEX получен не для всех блоков")
                        .setMessage(
                            "Заливка отменена, прибор не тронут. Не хватает HEX для:\n\n" +
                            missing.joinToString("\n") +
                            "\n\nПовторите заливку после того, как HEX появится у этих строк."
                        )
                        .setPositiveButton("Понятно", null)
                        .show()
                    return@runOnUiThread
                }

                write(all)
            }
        }.start()
    }

    /**
     * Запуск заливки: валидация → подключение к сети прибора → writer.
     * Валидация выполняется ДО reconnect: нет смысла тратить время на сеть,
     * если пакет уже сломан. При любой ошибке — диалог со списком проблем,
     * в прибор не уходит ни одной команды.
     */
    private fun write(devices: List<UsoEntry>) {
        // P1 ревью: одноразовый запуск. Второй onAvailable сюда не пройдёт.
        if (fillStarted) return
        fillStarted = true
        reportShown = false // новый сеанс — отчёта ещё не было

        if (devices.isEmpty()) {
            Toast.makeText(this, "Заливать нечего", Toast.LENGTH_LONG).show()
            return
        }

        // Keep-alive остановлен: во время заливки прибор получает команды
        // постоянно (окно по 8, подтверждения ежесекундно), а конкурентов
        // на RS-485-шине быть не должно
        keepAlive?.stop()

        // Писатель создаём заранее: валидация не требует соединения,
        // а писать он начнёт только в writeUso после успешного reconnect.
        val writer = UsoConfigWriter(
            onProgress = { done, total ->
                runOnUiThread {
                    barRef?.max = total
                    barRef?.progress = done
                    textRef?.text = "Заливка: $done из $total"
                }
            },
            onResult = { _, _ -> /* подробности идут в отчёт; здесь только лог при желании */ },
            onError = { msg ->
                runOnUiThread {
                    dialogRef?.dismiss()
                    // Отчёт уже показал итог («Заливка НЕ завершена») — второе
                    // окно об одной и той же ошибке только путает (фикс 23.12).
                    if (!reportShown) {
                        AlertDialog.Builder(this)
                            .setTitle("Ошибка заливки")
                            .setMessage(msg)
                            .setPositiveButton("Ок", null)
                            .show()
                    }
                    // После неудачи пользователь снова может бездействовать —
                    // точка доступа не должна уснуть до повторной попытки
                    startKeepAlive()
                }
            },
            onFillReport = { report ->
                // Отчёт приходит И на успех, И на отказ — ровно один раз.
                // Итоговый экран строим только по нему (P0-2 ревью:
                // «все команды приняты» теперь возможно лишь при полном подтверждении).
                runOnUiThread {
                    reportShown = true
                    showFillReport(report)
                    // Заливка завершена (успех или нет) — keep-alive обратно:
                    // пока пользователь читает отчёт и решает следующее действие,
                    // точка доступа должна оставаться бодрой
                    startKeepAlive()
                }
            },
            onComplete = {
                runOnUiThread {
                    // Только убираем окно прогресса; итоговое сообщение — в showFillReport.
                    dialogRef?.dismiss()
                    dialogRef = null
                }
            }
        )

        // ── Сырой журнал обмена WebSocket — диагностика прибора (фикс 23.12) ──
        // Файл очищается в начале каждой заливки, чтобы лог был свежим.
        // После прогона присылаем ws_log.txt из Android/data/…/files/.
        try {
            File(getExternalFilesDir(null), "ws_log.txt").delete()
        } catch (_: Exception) {}
        writer.logSink = { line ->
            try {
                File(getExternalFilesDir(null), "ws_log.txt")
                    .appendText(
                        java.text.SimpleDateFormat(
                            "HH:mm:ss.SSS", java.util.Locale.US
                        ).format(java.util.Date()) + " " + line + "\n"
                    )
            } catch (_: Exception) {}
        }

        // Предпроверка до сети: мгновенный отказ с полным списком проблем
        val problems = writer.validate(devices)
        if (problems.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Заливка отменена — прибор не тронут")
                .setMessage("Проверьте таблицу:\n\n" + problems.joinToString("\n"))
                .setPositiveButton("Ок", null)
                .show()
            // Валидация провалилась до сети — прибор не тронут, бездействие
            // впереди возможно; keep-alive остаётся работать
            return
        }

        title = "Подключаюсь к прибору…"
        reconnect { factory ->
            if (factory == null) {
                Toast.makeText(
                    this,
                    "Не подключилось к ППК/КС — запустите «Подключиться по Wi-Fi» ещё раз",
                    Toast.LENGTH_LONG
                ).show()
                fillStarted = false // дали пользователю шанс повторить руками
                startKeepAlive() // бездействие впереди — точку доступа бодрим
                return@reconnect
            }
            // Окно прогресса: полоса, счётчик команд; итог — отдельным окном по отчёту
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(64, 48, 64, 8)
            }
            val text = TextView(this).apply {
                text = "Подготовка команд…"
                textSize = 15f
            }
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1
                progress = 0
            }
            container.addView(text)
            container.addView(bar)
            val dialog = AlertDialog.Builder(this)
                .setTitle("Заливка в ППК")
                .setView(container)
                .setCancelable(false) // отмену обеспечивает таймаут и обработка разрыва в писателе
                .create()
            dialog.show()
            dialogRef = dialog
            barRef = bar
            textRef = text

            // Проверка версии уже сделана в reconnect; здесь просто пишем.
            writer.writeUso(devices, socketFactory = factory)
        }
    }

    // Ссылки на элементы окна прогресса — для колбэков писателя (см. выше).
    // Писатель вызывает их с фонового потока OkHttp, поэтому всегда через runOnUiThread.
    private var dialogRef: AlertDialog? = null
    private var barRef: ProgressBar? = null
    private var textRef: TextView? = null

    /** Итоговый экран заливки по отчёту писателя: зелёный или красный. */
    private fun showFillReport(report: FillReport) {
        // Отчёт получен — сессия заливки завершена в любом исходе.
        // Снимаем предохранитель: без этого повторное «Залить» из этого же
        // экрана молча не запускалось бы (fillStarted оставался в true).
        fillStarted = false

        if (report.hadFullSuccess) {
            // Зелёный: каждый регистр каждого слота подтверждён result:true.
            AlertDialog.Builder(this)
                .setTitle("Заливка подтверждена прибором")
                .setMessage(
                    "Все команды приняты: слотов ${report.okSlots.size}.\n" +
                    "Переподключитесь по Wi-Fi и сверьте занятость слотов."
                )
                .setPositiveButton("Ок", null)
                .show()
        } else {
            // Красный: сессия оборвана (отказ регистра / таймаут / разрыв).
            // Зелёных слотов сознательно не показываем — заливку нужно повторить.
            AlertDialog.Builder(this)
                .setTitle("Заливка НЕ завершена")
                .setMessage(
                    (if (report.failedRegs.isNotEmpty())
                        report.failedRegs.joinToString("\n") + "\n\n"
                    else "") +
                    "Повторите заливку — уже записанные регистры перезапишутся без вреда."
                )
                .setPositiveButton("Ок", null)
                .show()
        }
    }

    /**
     * Подключение к сети прибора перед заливкой.
     *
     * Быстрый путь (фикс 23.12): если телефон УЖЕ подключён системным Wi-Fi
     * к сети прибора — specifier не нужен, берём готовое подключение как есть.
     * Это основной сценарий для инженеров: они подключаются к прибору ради
     * веб-интерфейса, и приложение ничего не разрывает и не забывает.
     *
     * Specifier-путь остаётся запасным: перед запросом текущее Wi-Fi
     * ВРЕМЕННО разрывается (сеть сохраняется, телефон вернётся сам),
     * попытка при неудаче повторяется до 3 раз.
     */
    private fun reconnect(onReady: (javax.net.SocketFactory?) -> Unit) {

        val ssid = PpkNetwork.ssid
        val pass = ssid?.let { KnownNetworks.password(this, it) }

        // ── БЫСТРЫЙ ПУТЬ: системное Wi-Fi-подключение к сети прибора уже есть
        val existing = CurrentWifi.deviceNetwork(this)
        if (existing != null && CurrentWifi.currentSsid(this) == ssid) {
            val cm = getSystemService(ConnectivityManager::class.java)
            // Страховка: сеть должна быть ещё жива на момент заливки
            if (cm.getNetworkCapabilities(existing) != null) {
                PpkNetwork.network = existing
                onReady(existing.socketFactory)
                return
            }
        }

        if (ssid.isNullOrBlank() || pass.isNullOrBlank()) {
            // Не знаем сеть — используем последнюю удачную привязку, если есть
            onReady(PpkNetwork.network?.socketFactory)
            return
        }
        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(
                    WifiNetworkSpecifier.Builder()
                        .setSsid(ssid)
                        .setWpa2Passphrase(pass)
                        .build()
                ).build()

            // Снимаем ПРЕДЫДУЩУЮ регистрацию (если была)
            reconnectCb?.let { old ->
                try { cm.unregisterNetworkCallback(old) } catch (_: Exception) {}
            }

            // ВРЕМЕННОЕ отключение текущего Wi-Fi: specifier-сеть не должна
            // воевать с сохранённой (сеть НЕ забывается — телефон вернётся сам).
            try {
                applicationContext
                    .getSystemService(android.net.wifi.WifiManager::class.java)
                    ?.disconnect()
            } catch (_: Exception) {}

            val retryHandler = Handler(Looper.getMainLooper())
            var attempts = 0
            fun request() {
                attempts++
                val callback = object : ConnectivityManager.NetworkCallback() {
                    private var delivered = false

                    override fun onAvailable(network: Network) {
                        if (delivered) return
                        delivered = true
                        // Регистрацию НЕ снимаем: сеть запроса живёт, пока
                        // жив запрос; снятие рвёт соединение посреди заливки.
                        PpkNetwork.network = network
                        runOnUiThread { onReady(network.socketFactory) }
                    }

                    override fun onUnavailable() {
                        if (delivered) return
                        delivered = true
                        try { cm.unregisterNetworkCallback(this) } catch (_: Exception) {}
                        reconnectCb = null
                        if (attempts < 3) {
                            retryHandler.postDelayed({ request() }, 1500)
                        } else {
                            runOnUiThread { onReady(null) }
                        }
                    }

                    override fun onLost(network: Network) {
                        if (!delivered) onUnavailable()
                    }
                }
                reconnectCb = callback
                cm.requestNetwork(req, callback)
            }
            request()
        } catch (e: Exception) {
            onReady(PpkNetwork.network?.socketFactory)
        }
    }



    // HEX базы по производственному серийнику — тот же запрос, что в привязке
    private fun fetchHexFromSite(sn: String): String? {
        return try {
            val conn = java.net.URL("https://devices.rubetek.com/sn/$sn")
                .openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val text = org.jsoup.Jsoup.parse(html, "https://devices.rubetek.com/sn/$sn").text()
            "HEX:\\s*([a-fA-F0-9]+)".toRegex().find(text)?.groupValues?.get(1)
                ?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    // ---------- Вспомогательное ----------

    private fun tablesIn(folder: File): List<File> =
        folder.listFiles { f -> f.isFile && f.extension == "csv" }
            ?.sortedBy { it.name } ?: emptyList()

    private fun label(txt: String) = TextView(this).apply {
        text = txt
        textSize = 14f
        setPadding(0, 24, 0, 24)
    }

    private fun button(txt: String, big: Boolean = false, onClick: () -> Unit) =
        TextView(this).apply {
            text = txt
            textSize = 16f
            setPadding(0, if (big) 32 else 20, 0, if (big) 32 else 20)
            setOnClickListener { onClick() }
        }
}
