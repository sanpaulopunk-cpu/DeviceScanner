package com.example.devicescanner.ui

// ─── Импорты ────────────────────────────────────────────────────────────────
import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.devicescanner.R
import com.example.devicescanner.data.CurrentWifi
import com.example.devicescanner.data.KnownNetworks
import com.example.devicescanner.data.PpkNetwork
import com.example.devicescanner.data.PpkProbe
import com.google.zxing.integration.android.IntentIntegrator

/**
 * Подключение к сети прибора: скан эфира, известные сети, пароль/QR.
 *
 * Стратегия подключения (фикс 23.12, «анти-EPERM»):
 *  — БЫСТРЫЙ ПУТЬ: если телефон уже подключён системным Wi-Fi к сети
 *    прибора (инженеры держат такое подключение ради веб-интерфейса),
 *    specifier НЕ используется — работаем через существующую сеть.
 *    Ничего не отключается, ничего не забывается.
 *  — SPECIFIER-ПУТЬ (сеть прибора ещё не подключена): перед запросом
 *    текущее Wi-Fi-подключение ВРЕМЕННО разрывается (сеть остаётся
 *    сохранённой — телефон вернётся в неё сам, когда запрос снимется),
 *    а неудачная попытка повторяется до 3 раз.
 *  — Раннюю версию «снимаем колбэк после первого onAvailable» отменили:
 *    снятие регистрации освобождало сеть WifiNetworkSpecifier и рвало
 *    соединение посреди опроса (EPERM / connection abort).
 *
 * ЦЕПОЧКА ПОСЛЕ ПОДКЛЮЧЕНИЯ (фикс 23.12, адрес прибора):
 *  1. Сброс PpkNetwork.addr в -1 — новый прибор, адрес ещё неизвестен.
 *  2. PpkProbe.detectAddr: перебор адресов 0..250 пачками; отвечает только
 *     живой прибор. Найденный адрес сохраняется в PpkNetwork.addr.
 *  3. Никто не ответил → прибор не найден: диалог с отказом и БЕЗ кнопки
 *     «Продолжить» — продолжать на неопознанном устройстве нельзя, записи
 *     ушли бы в чужой адрес.
 *  4. Адрес найден → опрос слотов на этом адресе (PpkProbe).
 *  5. Дальше заливка (UsoConfigWriter) берёт адрес из PpkNetwork.addr.
 *
 * Практика 23.12: VPN-агент на телефоне перехватывает трафик и ломает
 * привязку сокета к сети прибора (EPERM «Binding socket…»). Подсказка
 * про VPN добавлена в диалог «Прибор не отвечает».
 */
class WifiConnectActivity : AppCompatActivity() {

    private lateinit var adapter: ApAdapter
    private var pendingSsid: String? = null
    private var modeKnown = false

    /** Предохранитель от повторного запуска опроса (см. connect()/verifyDevice). */
    private var verifyStarted = false

    /** Ссылка на активный колбэк запроса сети. Снимаем ПРЕДЫДУЩУЮ
     *  регистрацию перед новым запросом подключения — и только там.
     *  Снимать колбэк сразу после onAvailable нельзя: сеть запроса
     *  WifiNetworkSpecifier живёт, пока жив запрос, и её освобождение
     *  рвёт соединение с прибором. */
    private var connectCb: ConnectivityManager.NetworkCallback? = null

    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val wifi by lazy {
        applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_wifi_connect)

            adapter = ApAdapter(
                onClick = { item ->
                    if (modeKnown) {
                        val pass = KnownNetworks.password(this, item.title)
                        if (!pass.isNullOrBlank()) connect(item.title, pass)
                        else showPasswordDialog(item.title)
                    } else {
                        showPasswordDialog(item.title.removePrefix("▶ ").trim())
                    }
                },
                onLongClick = { item -> if (modeKnown) showKnownActions(item.title) }
            )
            findViewById<RecyclerView>(R.id.apList).layoutManager = LinearLayoutManager(this)
            findViewById<RecyclerView>(R.id.apList).adapter = adapter

            findViewById<TextView>(R.id.btnRescan).setOnClickListener {
                modeKnown = false
                ensureLocationPermission { startScan() }
            }
            findViewById<TextView>(R.id.btnKnownMode).setOnClickListener {
                modeKnown = true
                showKnown()
            }
            findViewById<TextView>(R.id.btnWifiToggle).setOnClickListener { openWifiPanel() }

            // Первый запуск: та же проверка разрешений, что и при рескане
            ensureLocationPermission { startScan() }
        } catch (e: Exception) {
            try {
                java.io.File(getExternalFilesDir(null), "crash_log.txt")
                    .appendText("${java.util.Date()}: ${e.stackTraceToString()}\n\n")
            } catch (_: Exception) {}
            Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    /**
     * Разрешения местоположения: сканирование Wi-Fi требует точного
     * местоположения; на Android 12+ просим FINE + COARSE одной пачкой.
     */
    private fun ensureLocationPermission(onGranted: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            onGranted()
        } else {
            requestPermissions(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                1
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 &&
            grantResults.isNotEmpty() &&
            grantResults.contains(PackageManager.PERMISSION_GRANTED)
        ) {
            startScan()
        } else if (requestCode == 1) {
            Toast.makeText(
                this,
                "Без разрешения на местоположение список сетей недоступен",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val result = IntentIntegrator.parseActivityResult(resultCode, data) ?: return
        val raw = result.contents ?: return
        val ssid = pendingSsid ?: return

        // 1) HEX-идентификатор прямо в QR → пароль сразу
        val pass = extractPassword(raw)
        if (pass != null) {
            showPasswordDialog(ssid, pass)
            return
        }

        // 2) Ссылка/серийник → достаём HEX со страницы производителя
        val serial = Regex("\\d{12,}").findAll(raw).map { it.value }.firstOrNull()
        if (serial != null) {
            Toast.makeText(this, "Получаю пароль с сайта производителя…", Toast.LENGTH_SHORT).show()
            fetchPasswordFromSite(serial) { p ->
                if (p != null) showPasswordDialog(ssid, p)
                else {
                    Toast.makeText(this, "Пароль с сайта не получен — введите вручную", Toast.LENGTH_LONG).show()
                    showPasswordDialog(ssid, null)
                }
            }
        } else {
            Toast.makeText(this, "В QR не найден идентификатор устройства", Toast.LENGTH_LONG).show()
        }
    }

    private fun extractPassword(raw: String): String? {
        Regex("(?i)\\b[0-9a-f]{8}\\b").findAll(raw).firstOrNull()?.let { m ->
            m.value.toULongOrNull(16)?.toString()?.let { dec ->
                return dec.padStart(8, '0').takeLast(8)
            }
        }
        return null
    }

    private fun fetchPasswordFromSite(serial: String, onDone: (String?) -> Unit) {
        Thread {
            var result: String? = null
            try {
                val conn = java.net.URL("https://devices.rubetek.com/sn/$serial")
                    .openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.instanceFollowRedirects = true
                val html = conn.inputStream.bufferedReader().use { it.readText() }
                val hex = Regex("(?i)hex\\s*:?\\s*([0-9a-f]{8})").find(html)?.groupValues?.get(1)
                result = hex?.toULongOrNull(16)?.toString()
                    ?.padStart(8, '0')?.takeLast(8)
            } catch (_: Exception) {
                result = null
            }
            runOnUiThread { onDone(result) }
        }.start()
    }

    // ---------- Скан-режим ----------

    private fun startScan() {
        // Дёргаем свежее сканирование эфира; если система троттлит —
        // покажем то, что есть в кэше, пользователь повторит нажатие
        try { wifi.startScan() } catch (_: Exception) {}

        val results = wifi.scanResults
        val names = results
            .mapNotNull { it.SSID }
            .map { it.replace('\u00A0', ' ').replace('\u202F', ' ').trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()

        val curSsid = CurrentWifi.currentSsid(this)
        val items = names.map { ssid ->
            val isPpk = CurrentWifi.isDeviceSsid(ssid)
            val sub = when {
                isPpk && ssid == curSsid -> "ППК/КС — уже подключены, можно опросить сразу"
                isPpk -> "ППК/КС"
                else -> ""
            }
            ApAdapter.ApItem(if (isPpk) "▶ $ssid" else ssid, sub)
        }
        adapter.submit(items)
        if (items.isEmpty()) {
            Toast.makeText(
                this,
                "Сети не найдены — нажмите «Сканировать» ещё раз или проверьте Wi-Fi",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // ---------- Режим известных сетей ----------

    private fun showKnown() {
        val known = KnownNetworks.all(this)
        if (known.isEmpty()) {
            adapter.submit(emptyList())
            Toast.makeText(
                this,
                "Нет сохранённых сетей — подключитесь через сканирование первый раз",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        adapter.submit(known.map { ApAdapter.ApItem(it, "Пароль сохранён") })
    }

    private fun showKnownActions(ssid: String) {
        AlertDialog.Builder(this)
            .setTitle(ssid)
            .setItems(arrayOf("Изменить пароль", "Забыть сеть")) { _, which ->
                when (which) {
                    0 -> showPasswordDialog(ssid) // правка пароля с подключением
                    1 -> {
                        KnownNetworks.remove(this, ssid)
                        showKnown()
                    }
                }
            }
            .show()
    }

    // ---------- Пароль и подключение ----------

    private fun showPasswordDialog(ssid: String, preset: String? = null) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 32, 64, 0)
        }
        val passwordInput = EditText(this).apply {
            hint = "Пароль"
            (preset ?: KnownNetworks.password(this@WifiConnectActivity, ssid))?.let { setText(it) }
        }
        container.addView(passwordInput)

        AlertDialog.Builder(this)
            .setTitle("Подключение к $ssid")
            .setView(container)
            .setPositiveButton("Подключить") { _, _ ->
                connect(ssid, passwordInput.text.toString())
            }
            .setNegativeButton("Отмена", null)
            .setNeutralButton("QR") { _, _ ->
                pendingSsid = ssid
                IntentIntegrator(this@WifiConnectActivity)
                    .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                    .setPrompt("Наведите на QR-код на корпусе КС")
                    .setBeepEnabled(false)
                    .initiateScan()
            }
            .show()
    }

    /**
     * Подключение к сети прибора. WifiNetworkSpecifier существует с API 29;
     * ниже 29 — честное сообщение о требовании.
     *
     * Сначала — быстрый путь через уже установленное системное подключение.
     * Только если его нет — specifier, с временным разрывом текущего Wi-Fi
     * (сеть СОХРАНЯЕТСЯ — ничего не забывается) и до трёх попыток.
     */
    private fun connect(ssid: String, password: String) {
        if (password.isBlank()) {
            showPasswordDialog(ssid)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            AlertDialog.Builder(this)
                .setTitle("Нужен Android 10+")
                .setMessage(
                    "Точечное подключение к сети прибора (WifiNetworkSpecifier) " +
                    "работает только на Android 10 и новее. " +
                    "На этой версии устройства используйте обычное подключение " +
                    "к Wi-Fi системными средствами, затем вернитесь в приложение."
                )
                .setPositiveButton("Понятно", null)
                .show()
            return
        }

        // ── БЫСТРЫЙ ПУТЬ: телефон уже в сети этого прибора системным Wi-Fi.
        // Specifier не нужен — specifier-сеть здесь только воюет с текущим
        // подключением и умирает (EPERM). Берём Network как есть.
        val existing = CurrentWifi.deviceNetwork(this)
        if (existing != null && CurrentWifi.currentSsid(this) == ssid) {
            PpkNetwork.network = existing
            PpkNetwork.ssid = ssid
            KnownNetworks.save(this, ssid, password)
            verifyStarted = false // сеть та же, но опрос в этом заходе не шёл
            Toast.makeText(
                this,
                "$ssid уже подключён — опрашиваю прибор…",
                Toast.LENGTH_SHORT
            ).show()
            verifyDevice(existing)
            return
        }

        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(
                WifiNetworkSpecifier.Builder()
                    .setSsid(ssid)
                    .setWpa2Passphrase(password)
                    .build()
            ).build()

        // Снимаем ПРЕДЫДУЩУЮ регистрацию, если она была: повторное
        // подключение не должно плодить висящие запросы. Сам колбэк
        // держим в connectCb до следующего вызова connect().
        connectCb?.let { old ->
            try { connectivity.unregisterNetworkCallback(old) } catch (_: Exception) {}
        }

        // ВРЕМЕННОЕ отключение текущего Wi-Fi: specifier-сеть не должна
        // воевать с уже существующим подключением (причина EPERM).
        // Сеть остаётся СОХРАНЁННОЙ — когда запрос будет снят, телефон
        // сам вернётся в неё. Пароли и список сетей не трогаем.
        try { wifi.disconnect() } catch (_: Exception) {}

        val retryHandler = Handler(Looper.getMainLooper())
        var attempts = 0

        fun requestNetworkWithRetry() {
            attempts++
            val callback = object : ConnectivityManager.NetworkCallback() {
                private var delivered = false

                override fun onAvailable(network: Network) {
                    if (delivered) return
                    delivered = true
                    // Регистрацию здесь НЕ снимаем: сеть запроса живёт,
                    // пока жив запрос. Повторный onAvailable безопасен —
                    // опрос защищён флагом verifyStarted.
                    PpkNetwork.network = network
                    PpkNetwork.ssid = ssid
                    KnownNetworks.save(this@WifiConnectActivity, ssid, password)
                    runOnUiThread {
                        Toast.makeText(
                            this@WifiConnectActivity,
                            "Подключено к $ssid, опрашиваю прибор…",
                            Toast.LENGTH_SHORT
                        ).show()
                        verifyDevice(network)
                    }
                }

                override fun onUnavailable() {
                    if (delivered) return
                    delivered = true
                    try { connectivity.unregisterNetworkCallback(this) } catch (_: Exception) {}
                    connectCb = null
                    if (attempts < 3) {
                        runOnUiThread {
                            Toast.makeText(
                                this@WifiConnectActivity,
                                "Попытка $attempts не удалась, пробую ещё…",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        retryHandler.postDelayed({ requestNetworkWithRetry() }, 1500)
                    } else {
                        runOnUiThread {
                            Toast.makeText(
                                this@WifiConnectActivity,
                                "Не подключилось: проверьте пароль",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }

                override fun onLost(network: Network) {
                    // Сеть умерла, прежде чем мы ею воспользовались, —
                    // считаем попытку неудачной и пробуем ещё раз.
                    if (!delivered) onUnavailable()
                }
            }
            connectCb = callback
            connectivity.requestNetwork(req, callback)
        }
        requestNetworkWithRetry()
    }

    // Программно выключить Wi-Fi Android 10+ запрещает — открываем системную
    // панель, где переключатель дёргается одним тапом, эфир пересканируется
    private fun openWifiPanel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                startActivity(android.content.Intent(android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
            } catch (_: Exception) {
                @Suppress("DEPRECATION")
                startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS))
            }
        } else {
            @Suppress("DEPRECATION")
            startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS))
        }
    }

    /**
     * Сверка прибора: ЖИВОЙ ЛИ ОН и ЧТО ПЕРЕД НАМИ — определяет адрес.
     *
     * Полная цепочка (фикс 23.12):
     *  1. Диагностика пути в crash_log.txt (быстрый путь или specifier,
     *     свойства найденной сети — обычная или ограниченная).
     *  2. Сброс адреса: новый прибор — старый адрес недействителен.
     *  3. PpkProbe.detectAddr — перебор 0..250. Ответил кто-то → адрес
     *     сохранён, идём к опросу слотов. Не ответил никто → прибор
     *     не найден, без «продолжить всё равно»: запись на чужой адрес
     *     недопустима.
     *  4. startProbe — опрос слотов на найденном адресе.
     */
    private fun verifyDevice(network: Network) {
        if (verifyStarted) return
        verifyStarted = true

        // ── Диагностика пути подключения ──
        try {
            val caps = connectivity?.getNetworkCapabilities(network)
            val restricted =
                if (caps == null) "капабилити не прочитаны"
                else if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED))
                    "обычная" else "RESTRICTED (ограниченная!)"
            java.io.File(getExternalFilesDir(null), "crash_log.txt").appendText(
                "${java.util.Date()}: ПОДКЛЮЧЕНИЕ: netId=${network.networkHandle} сеть=$restricted\n"
            )
        } catch (_: Exception) {}

        // Журнал детектора адреса — в тот же файл
        PpkProbe.diagSink = { line ->
            try {
                java.io.File(getExternalFilesDir(null), "crash_log.txt")
                    .appendText("${java.util.Date()}: $line\n")
            } catch (_: Exception) {}
        }

        // ── Новый прибор: адрес неизвестен до детекта ──
        PpkNetwork.addr = -1

        // ── ШАГ 1: поиск адреса прибора (пачки 0..250, максимум ~25 с) ──
        PpkProbe.detectAddr(socketFactory = network.socketFactory) { foundAddr ->
            runOnUiThread {
                if (foundAddr == null) {
                    // Прибор не найден: ни один адрес не ответил.
                    // Продолжать нельзя — все команды ушли бы в никуда.
                    verifyStarted = false
                    AlertDialog.Builder(this)
                        .setTitle("Прибор не найден")
                        .setMessage(
                            "Подключение к сети прошло, но ни один адрес (0..250) " +
                            "не ответил на запросы.\n\n" +
                            "Проверьте:\n" +
                            "— это действительно сеть ППК/КС, а не точка с похожим именем;\n" +
                            "— выключен ли VPN на телефоне (он перехватывает трафик);\n" +
                            "— включён ли сам прибор."
                        )
                        .setPositiveButton("Вернуться", null)
                        .show()
                    return@runOnUiThread
                }
                // Адрес найден и уже сохранён в PpkNetwork.addr детектором
                Toast.makeText(
                    this,
                    "Прибор найден, адрес: $foundAddr",
                    Toast.LENGTH_SHORT
                ).show()

                // ── ШАГ 2: опрос слотов на найденном адресе ──
                verifyStarted = false
                startProbe(network)
            }
        }
    }

    /** Опрос слотов — после успешного детекта адреса. */
    private fun startProbe(network: Network) {
        if (verifyStarted) return
        verifyStarted = true

        PpkProbe(
            socketFactory = network.socketFactory,
            onDone = { count, answered ->
                runOnUiThread {
                    if (answered >= 250) {
                        Toast.makeText(
                            this,
                            "Прибор отвечает. Занятых слотов УСО: $count",
                            Toast.LENGTH_LONG
                        ).show()
                        startActivity(Intent(this@WifiConnectActivity, PpkPickActivity::class.java))
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("Опрос прибора неполный")
                            .setMessage(
                                "Прибор ответил на $answered из 250 слотов " +
                                "(занятых среди них: $count).\n\n" +
                                "Список таблиц мог получиться неполным. Продолжить всё равно?"
                            )
                            .setPositiveButton("Продолжить") { _, _ ->
                                startActivity(Intent(this@WifiConnectActivity, PpkPickActivity::class.java))
                            }
                            .setNegativeButton("Повторить") { _, _ ->
                                verifyStarted = false
                                startProbe(network)
                            }
                            .show()
                    }
                }
            },
            onFail = { msg ->
                try {
                    java.io.File(getExternalFilesDir(null), "crash_log.txt")
                        .appendText("${java.util.Date()}: ОПРОС: $msg\n")
                } catch (_: Exception) {}
                verifyStarted = false
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Прибор не отвечает")
                        .setMessage(
                            "$msg\n\nПроверьте:\n" +
                            "— выключен ли VPN на телефоне (частая причина);\n" +
                            "— не занят ли прибор другим подключением (веб-интерфейс, второй телефон)."
                        )
                        .setNegativeButton("Вернуться", null)
                        .show()
                }
            }
        ).start()
    }
}

// ---------- Адаптер списка (в этом же файле) ----------
class ApAdapter(
    private val onClick: (ApAdapter.ApItem) -> Unit,
    private val onLongClick: (ApAdapter.ApItem) -> Unit = {}
) : RecyclerView.Adapter<ApAdapter.VH>() {

    data class ApItem(val title: String, val subtitle: String = "")

    private val items = mutableListOf<ApItem>()

    fun submit(list: List<ApItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    class VH(val view: TextView) : RecyclerView.ViewHolder(view)

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH =
        VH(TextView(parent.context).apply {
            setPadding(48, 40, 48, 40)
            textSize = 16f
        })

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.view.text =
            if (item.subtitle.isBlank()) item.title else "${item.title}\n${item.subtitle}"
        holder.view.setOnClickListener { onClick(item) }
        holder.view.setOnLongClickListener { onLongClick(item); true }
    }
}
