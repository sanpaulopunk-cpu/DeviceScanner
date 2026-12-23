package com.example.devicescanner.ui

// ─── Импорты ────────────────────────────────────────────────────────────────
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.data.DeviceDiscovery
import com.example.devicescanner.data.FoundDevice
import com.example.devicescanner.data.PpkNetwork
import com.example.devicescanner.data.PpkProbe
import com.example.devicescanner.data.StatusPoller

/**
 * Экран «Приборы в сети RS-485» (новая задача 23.12).
 *
 * Появляется после подключения к сети прибора вместо прямого опроса:
 *   1. DeviceDiscovery опрашивает адреса 0..250 и собирает всех ответивших.
 *   2. Список показывает приборы ЦВЕТНЫМИ кнопками:
 *      зелёная — на связи (ответил в последнем статус-цикле),
 *      красная — отвалился (молчал в цикле).
 *   3. StatusPoller каждые 10 секунд переспрашивает известные адреса
 *      и обновляет цвета. Имена появятся, когда будут подтверждены
 *      регистры паспорта (см. DeviceDiscovery.NAME_REG).
 *   4. Выбор прибора: адрес в PpkNetwork.addr → опрос слотов → заливка
 *      на выбранном адресе. Перед этим StatusPoller ОБЯЗАТЕЛЬНО
 *      останавливается — шина RS-485 одна, статусный опрос мешал бы.
 *   5. Кнопка «Пересканировать сеть» — полный перебор заново.
 *
 * ── ФИКС 23.12 (1): молчаливый старт опроса ──────────────────────────────
 * Раньше pickDevice ставил probeStarted=true и вызывал startProbe(),
 * который первым же делом выходил по проверке «if (probeStarted) return» —
 * опрос никогда не стартовал: тост показывался, дальше тишина.
 * Теперь флагом управляет ТОЛЬКО startProbe: pickDevice лишь проверяет,
 * не запущен ли уже опрос, и передаёт управление дальше.
 *
 * ── ФИКС 23.12 (2): мёртвые кнопки после возврата ────────────────────────
 * После ухода на PpkPickActivity и возврата назад экземпляр DevicePickActivity
 * НЕ пересоздаётся: onCreate и startScan не выполняются, а probeStarted
 * оставался в true с прошлого опроса — pickDevice молча выходил, кнопки
 * казались мёртвыми. Лечение: onResume() сбрасывает флаг при каждом
 * показе экрана. Заодно тап при идущем опросе теперь не молчит, а
 * сообщает причину тостом.
 *
 * ── ДИАГНОСТИКА 23.12 ────────────────────────────────────────────────────
 * Фоновые WS-клиенты (StatusPoller, KeepAlive) могли перебивать сессии
 * друг друга на шлюзе с единственным WS-клиентом — приборы «переезжали»
 * по адресам (на деле — ложные адреса детектора, прибор стоит на месте).
 * На время диагностики статус-опрос ВЫКЛЮЧЕН флагом ниже: список
 * показывается один раз после полного поиска, живость проверяется
 * пересканированием руками. После стабилизации адресов вернуть в true.
 *
 * UI собирается программно, как в PpkPickActivity, — без макета XML.
 */
class DevicePickActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout

    /** Предохранитель от повторного запуска опроса. Управляется ТОЛЬКО
     *  в startProbe(): pickDevice проверяет, но не присваивает.
     *  Сбрасывается в onResume() и при пересканировании. */
    private var probeStarted = false

    /** Активный статус-опросник. Живёт, пока экран показывает список. */
    private var poller: StatusPoller? = null

    /**
     * Флаг-убийца фонового опроса (диагностика 23.12).
     * StatusPoller держит своё WS-соединение и тикает каждые 10 секунд.
     * Если у шлюза КС один WS-клиент за раз, каждое новое соединение
     * прибивает предыдущее и может провоцировать пересканирование шины
     * RS-485 — приборы «переезжают» по адресам. На время диагностики
     * статус-опрос ВЫКЛЮЧЕН. После стабилизации адресов вернуть в true.
     */
    private val STATUS_POLLER_ENABLED = false

    /** Кнопки приборов по адресу — для перекраски из колбэка статуса. */
    private val deviceButtons = HashMap<Int, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 32)
        }
        scroll.addView(listContainer)
        setContentView(scroll)
        title = "Приборы в сети"
        startScan()
    }

    override fun onResume() {
        super.onResume()
        // ФИКС 23.12: возврат на экран списка (например, назад из
        // PpkPickActivity) НЕ всегда пересоздаёт экземпляр — onCreate
        // не выполняется, а probeStarted мог остаться в true с прошлого
        // опроса. Тогда pickDevice молча выходил, и кнопки казались
        // мёртвыми (наблюдение: «первое нажатие срабатывает только после
        // пересканирования»). Сбрасываем при каждом показе экрана:
        // после возврата прибор можно выбирать заново.
        //
        // Гонки двойного тапа это не открывает: startProbe ставит флаг
        // синхронно в UI-потоке до любых колбэков, а повторный тап во время
        // идущего опроса с этого же экрана почти невозможен (экран занят
        // тостом/переходом). А тап, пришедший ПОСЛЕ завершения опроса,
        // теперь честно перезапускает опрос — чего пользователь и ждёт.
        probeStarted = false
    }

    override fun onDestroy() {
        super.onDestroy()
        // Статусный опрос не должен жить дольше экрана списка
        poller?.stop()
        poller = null
    }

    /** Поиск приборов в сети. Повторный запуск разрешён кнопкой пересканирования. */
    private fun startScan() {
        val net = PpkNetwork.network
        if (net == null) {
            // Процесс был убит и восстановлен, а глобальное состояние пусто —
            // подключение нужно пройти заново с экрана Wi-Fi.
            Toast.makeText(
                this,
                "Сеть прибора не установлена — вернитесь и подключитесь заново",
                Toast.LENGTH_LONG
            ).show()
            finish()
            return
        }

        // Пересканирование: старый статус-опросник не нужен — найдём заново
        poller?.stop(); poller = null
        deviceButtons.clear()
        probeStarted = false // новый скан — можно снова выбирать прибор

        listContainer.removeAllViews()
        listContainer.addView(button("⟳ Пересканировать сеть", colored = false) { startScan() })
        listContainer.addView(label("Ищу приборы в сети RS-485… (до ~35 секунд)"))

        DeviceDiscovery(
            socketFactory = net.socketFactory,
            onDone = { devices -> runOnUiThread { showDevices(devices) } },
            onFail = { msg -> runOnUiThread { showScanFail(msg) } }
        ).start()
    }

    /** Отрисовка найденных приборов цветными кнопками + запуск статус-опроса. */
    private fun showDevices(devices: List<FoundDevice>) {
        listContainer.removeAllViews()
        listContainer.addView(button("⟳ Пересканировать сеть", colored = false) { startScan() })

        if (devices.isEmpty()) {
            listContainer.addView(label(
                "Приборы не найдены.\n\n" +
                "Проверьте, что прибор включён, и нажмите «Пересканировать сеть». " +
                "Если список пуст и после пересканирования — прибор не отвечает " +
                "по RS-485 или шлюз не транслирует сеть."
            ))
            return
        }

        listContainer.addView(label("Найдено приборов: ${devices.size}"))
        deviceButtons.clear()

        devices.forEach { d ->
            val title = buildString {
                // Имя показываем, когда регистр паспорта подтверждён;
                // пока — адрес с пометкой заводского, если он 0.
                if (d.name != null) append("${d.name} · ")
                append("адрес ${d.addr}")
                if (d.addr == 0) append(" (заводской)")
                if (d.kind != null) append(" · ${d.kind}")
            }
            val btn = button(title, colored = true) { pickDevice(d) }
            listContainer.addView(btn)
            deviceButtons[d.addr] = btn
        }

        // Статусный опрос найденных приборов: каждые 10 секунд, обновление цветов.
        // На время диагностики выключен — см. STATUS_POLLER_ENABLED выше.
        if (STATUS_POLLER_ENABLED) {
            val pollerNet = PpkNetwork.network
            if (pollerNet != null) {
                poller = StatusPoller(
                    socketFactory = pollerNet.socketFactory,
                    addrs = devices.map { it.addr },
                    onStatus = { addr, alive ->
                        runOnUiThread { paintButton(addr, alive) }
                    }
                ).also { it.start() }
            }
        }
    }

    /**
     * Перекраска кнопки по статусу.
     * Зелёный — ответил на последний статус-цикл, красный — молчал.
     */
    private fun paintButton(addr: Int, alive: Boolean) {
        val btn = deviceButtons[addr] ?: return
        val bg = btn.background
        if (bg is GradientDrawable) {
            bg.setColor(if (alive) Color.rgb(46, 125, 50) else Color.rgb(183, 28, 28))
        }
    }

    /**
     * Выбор прибора: адрес в PpkNetwork.addr → опрос слотов на этом адресе.
     *
     * ФИКС 23.12: здесь НЕТ присвоения probeStarted — раньше оно делало
     * startProbe() молча выходить по его собственной проверке, и опрос
     * никогда не запускался. Защиту от двойного тапа несёт сам вызов
     * startProbe() (его проверка + его же присвоение).
     */
    private fun pickDevice(device: FoundDevice) {
        if (probeStarted) {
            // Диагностика 23.12: раньше это место молча выходило — кнопка
            // «не активировала подключение». Теперь сообщаем причину.
            Toast.makeText(
                this,
                "Опрос уже запущен — подождите или пересканируйте сеть",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        // Статус-опрос останавливаем: RS-485-шина одна, и опрос слотов должен
        // идти без конкурентов
        poller?.stop(); poller = null

        PpkNetwork.addr = device.addr
        Toast.makeText(
            this,
            "Выбран прибор, адрес ${device.addr}. Опрашиваю слоты…",
            Toast.LENGTH_SHORT
        ).show()
        startProbe()
    }

    /** Опрос слотов выбранного прибора — адрес берётся из PpkNetwork.addr.
     *  Единственное место, где пишется probeStarted. */
    private fun startProbe() {
        if (probeStarted) return
        probeStarted = true
        val net = PpkNetwork.network

        PpkProbe(
            socketFactory = net?.socketFactory,
            onDone = { count, answered ->
                runOnUiThread {
                    if (answered >= 250) {
                        Toast.makeText(
                            this,
                            "Прибор (адрес ${PpkNetwork.addr}) отвечает. Занятых слотов УСО: $count",
                            Toast.LENGTH_LONG
                        ).show()
                        startActivity(Intent(this, PpkPickActivity::class.java))
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("Опрос прибора неполный")
                            .setMessage(
                                "Прибор ответил на $answered из 250 слотов " +
                                "(занятых среди них: $count).\n\n" +
                                "Список таблиц мог получиться неполным. Продолжить всё равно?"
                            )
                            .setPositiveButton("Продолжить") { _, _ ->
                                startActivity(Intent(this, PpkPickActivity::class.java))
                            }
                            .setNegativeButton("Повторить") { _, _ ->
                                probeStarted = false
                                startProbe()
                            }
                            .show()
                    }
                }
            },
            onFail = { msg ->
                probeStarted = false
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Прибор не отвечает")
                        .setMessage(
                            "$msg\n\nПроверьте:\n" +
                            "— выключен ли VPN на телефоне (частая причина);\n" +
                            "— не занят ли прибор другим подключением (веб-интерфейс, второй телефон)."
                        )
                        .setPositiveButton("Вернуться", null)
                        .show()
                }
            }
        ).start()
    }

    private fun showScanFail(msg: String) {
        listContainer.removeAllViews()
        listContainer.addView(button("⟳ Пересканировать сеть", colored = false) { startScan() })
        listContainer.addView(label("Ошибка поиска: $msg"))
    }

    // ---------- Вспомогательное ----------

    private fun label(txt: String) = TextView(this).apply {
        text = txt
        textSize = 14f
        setPadding(0, 24, 0, 24)
    }

    /**
     * Кнопка. colored = true — цветная (статус прибора): зелёный фон по
     * умолчанию, перекрашивается в красный при потере связи. Полускруглённый
     * фон через GradientDrawable — цвет меняется программно без XML-ресурсов.
     * colored = false — обычная служебная кнопка (пересканирование), без фона.
     */
    private fun button(txt: String, big: Boolean = false, colored: Boolean = false,
                       onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = txt
            textSize = 16f
            if (colored) {
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = 24f
                    setColor(Color.rgb(46, 125, 50)) // зелёный по умолчанию
                }
                setPadding(48, 40, 48, 40)
            } else {
                setPadding(0, if (big) 32 else 20, 0, if (big) 32 else 20)
            }
            setOnClickListener { onClick() }
        }
    }
}
