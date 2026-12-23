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
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.devicescanner.R
import com.example.devicescanner.data.KnownNetworks
import com.example.devicescanner.data.PpkNetwork
import com.example.devicescanner.data.PpkProbe
import com.google.zxing.integration.android.IntentIntegrator

/**
 * Подключение к сети прибора: скан эфира, известные сети, пароль/QR.
 *
 * Правки по ревью 21.12:
 *  — P1: WifiNetworkSpecifier — это API 29. При minSdk 21 на Android 9
 *    и ниже метод валиден на бумаге, но системный сервис такой specifier
 *    не знает, и подключение молча не работает. Теперь при SDK < 29 сразу
 *    показываем понятное сообщение вместо тихого сбоя.
 *  — P1: на Android 12+ одиночный запрос только ACCESS_FINE_LOCATION может
 *    быть системой проигнорирован — запрашиваем ОБЕ детализации
 *    (fine + coarse) одной пачкой, с обработкой отказа.
 *  — P1: повторный onAvailable не запускает опрос второй раз — опрос
 *    защищён флагом verifyStarted. Раннюю версию «снимаем колбэк сразу
 *    после первого срабатывания» отменили: она освобождала запрос сети
 *    WifiNetworkSpecifier, и сеть прибора рвала соединение посреди опроса
 *    (EPERM / Software caused connection abort). Колбэк теперь держится
 *    зарегистрированным до нового запроса подключения (фикс 23.12).
 */
class WifiConnectActivity : AppCompatActivity() {

    private lateinit var adapter: ApAdapter
    private var pendingSsid: String? = null
    private var modeKnown = false

    /** Предохранитель от повторного запуска опроса (см. connect()/verifyDevice). */
    private var verifyStarted = false

    /** Ссылка на активный колбэк запроса сети. Снимаем ПРЕДЫДУЩУЮ
     *  регистрацию перед новым запросом подключения — и только там.
     *  Снимать колбэк сразу после onAvailable нельзя (регресс P1 от 21.12):
     *  сеть запроса WifiNetworkSpecifier живёт, пока жив запрос, и её
     *  освобождение рвёт соединение с прибором — отсюда EPERM и
     *  "Software caused connection abort" на демо 23.12. */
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
     * Разрешения местоположения (P1 ревью):
     *  — сканирование Wi-Fi требует точного местоположения;
     *  — на Android 12+ запрос только FINE может быть проигнорирован,
     *    поэтому пачкой просим FINE + COARSE;
     *  — отказ = объяснение, без повторного навязывания запроса.
     * Результат приходит в onRequestPermissionsResult ниже.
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
            // Отказ: не молчим и не уходим в цикл запросов — объясняем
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

        val items = names.map { ssid ->
            val isPpk = ssid.startsWith("ППК", ignoreCase = true) ||
                    ssid.startsWith("PPC", ignoreCase = true) ||
                    ssid.startsWith("КС", ignoreCase = true) ||
                    ssid.startsWith("KC", ignoreCase = true)
            ApAdapter.ApItem(if (isPpk) "▶ $ssid" else ssid, if (isPpk) "ППК/КС" else "")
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
     * Подключение к сети прибора. WifiNetworkSpecifier существует с API 29
     * (P1 ревью: раньше при minSdk 21 вызов на Android 9 просто падал или
     * тихо не работал). Ниже 29 — честное сообщение о требовании.
     *
     * Регресс 21.12 → фикс 23.12: колбэк НЕ снимается после onAvailable.
     * Сеть, запрошенная через WifiNetworkSpecifier, живёт, пока жив запрос;
     * снятие регистрации освобождало сеть прямо посреди опроса прибора —
     * OkHttp получал EPERM / "Software caused connection abort". Теперь
     * старая регистрация снимается только ПЕРЕД новым запросом.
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
        // держим в connectCb до следующего вызова connect() — сеть
        // запроса должна жить весь сеанс опроса и заливки.
        connectCb?.let { old ->
            try { connectivity.unregisterNetworkCallback(old) } catch (_: Exception) {}
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Регистрацию здесь НЕ снимаем — см. комментарий выше.
                // Повторный onAvailable безопасен: опрос защищён флагом
                // verifyStarted, повторного запуска не будет.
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
                // Сеть не получена — запрос можно и нужно освободить
                try { connectivity.unregisterNetworkCallback(this) } catch (_: Exception) {}
                connectCb = null
                runOnUiThread {
                    Toast.makeText(
                        this@WifiConnectActivity,
                        "Не подключилось: проверьте пароль",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        connectCb = callback
        // Разрываем системное Wi-Fi-подключение перед specifier-запросом:
        // на телефонах с одним радиомодулем два одновременных подключения
        // держать нельзя, и specifier-сеть умирает сразу после поднятия
        // (EPERM "Binding socket to network ... failed").
        try { wifi.disconnect() } catch (_: Exception) {}
        connectivity.requestNetwork(req, callback)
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
     * Сверка прибора: жив ли, сколько УСО на борту.
     * Если по SSID нашёлся «левый» прибор или роутер — запросы останутся
     * без ответа, и пользователь узнает об этом до заливки, а не после.
     *
     * P1 ревью: опрос теперь возвращает ПОЛНОТУ (сколько слотов ответили).
     * Полный опрос = 250 ответов → обычный путь. Неполный → предупреждение
     * с числом ответивших: «0 занятых» больше не выдаётся за истину,
     * если прибор успел ответить лишь на часть слотов.
     */
    private fun verifyDevice(network: Network) {
        // Одноразовый запуск: повторный onAvailable отфильтрован флагом
        // (колбэк сети остаётся зарегистрированным — это норма), но
        // страховка не помешает.
        if (verifyStarted) return
        verifyStarted = true

        PpkProbe(
            socketFactory = network.socketFactory,
            onDone = { count, answered ->
                                // Диагностика нумерации слотов: ППК против КС. Пройдёт молча,
                // всё ляжет в crash_log.txt — пришлите файл после опроса.
                PpkProbe.readSlotDiag(
                    socketFactory = network.socketFactory,
                    logFile = java.io.File(getExternalFilesDir(null), "crash_log.txt")
                )

                runOnUiThread {
                    if (answered >= 250) {
                        // Полный опрос — результату доверяем
                        Toast.makeText(
                            this,
                            "Прибор отвечает. Занятых слотов УСО: $count",
                            Toast.LENGTH_LONG
                        ).show()
                        startActivity(Intent(this@WifiConnectActivity, PpkPickActivity::class.java))
                    } else {
                        // Неполный опрос (таймаут/разрыв посреди опроса).
                        // Показываем фактическое состояние и выбор пользователя.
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
                                verifyDevice(network)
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
                verifyStarted = false // вернёмся на экран — можно повторить
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Прибор не отвечает")
                        .setMessage(
                            "$msg\n\nВозможно, подключение попало на точку с таким же именем, " +
                                    "но это не ППК/КС. Продолжить всё равно?"
                        )
                        .setPositiveButton("Продолжить") { _, _ ->
                            startActivity(Intent(this@WifiConnectActivity, PpkPickActivity::class.java))
                        }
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
