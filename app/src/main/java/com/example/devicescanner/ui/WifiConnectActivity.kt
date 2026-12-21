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
import com.example.devicescanner.data.WifiLease
import com.google.zxing.integration.android.IntentIntegrator

/** Выбор Wi-Fi, подключение и проверка прибора до открытия списка таблиц. */
class WifiConnectActivity : AppCompatActivity() {

    private lateinit var adapter: ApAdapter
    private var pendingSsid: String? = null
    private var modeKnown = false

    private var lease: WifiLease<Network>? = null
    private var probe: PpkProbe? = null
    private var probeDialog: AlertDialog? = null
    private var pendingConnect: Pair<String, String>? = null
    private val connectivity by lazy {
        applicationContext.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }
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

    private fun permitted(permission: String) =
        androidx.core.content.ContextCompat.checkSelfPermission(this, permission) ==
                PackageManager.PERMISSION_GRANTED

    private fun ensureLocationPermission(onGranted: () -> Unit) {
        if (permitted(Manifest.permission.ACCESS_FINE_LOCATION)) onGranted()
        else androidx.core.app.ActivityCompat.requestPermissions(
            this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            1 -> if (permitted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                if (!modeKnown) startScan()
            } else {
                notice("Для поиска Wi-Fi разрешите точное местоположение и включите геолокацию.")
            }
            2 -> {
                val args = pendingConnect
                pendingConnect = null
                if (args != null && permitted(Manifest.permission.NEARBY_WIFI_DEVICES)) {
                    connect(args.first, args.second)
                } else {
                    notice("Для подключения к Wi-Fi разрешите доступ к устройствам поблизости.")
                }
            }
        }
    }

    private fun notice(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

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

        val results = try { wifi.scanResults } catch (_: SecurityException) {
            notice("Разрешите точное местоположение и включите геолокацию для поиска сетей.")
            return
        }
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
        if (Build.VERSION.SDK_INT >= 33 && !permitted(Manifest.permission.NEARBY_WIFI_DEVICES)) {
            pendingConnect = ssid to password
            requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), 2)
            return
        }
        stopConnection()
        try {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(
                    WifiNetworkSpecifier.Builder()
                        .setSsid(ssid)
                        .setWpa2Passphrase(password)
                        .build()
                ).build()
            lease = PpkNetwork.request(connectivity, req, connected = { network ->
                if (!isFinishing && !isDestroyed) {
                    KnownNetworks.save(this, ssid, password)
                    Toast.makeText(this, "Подключено к $ssid, опрашиваю прибор…", Toast.LENGTH_SHORT).show()
                    verifyDevice(network)
                }
            }, failed = { reason ->
                stopConnection()
                if (!isFinishing && !isDestroyed) notice(reason)
            })
        } catch (_: IllegalArgumentException) {
            notice("Проверьте имя сети и формат пароля Wi-Fi.")
        } catch (_: SecurityException) {
            notice("Android запретил подключение. Проверьте разрешения Wi-Fi и геолокации для PRIME.")
        } catch (_: RuntimeException) {
            notice("Android не принял запрос Wi-Fi. Проверьте, включён ли Wi-Fi, и повторите.")
        }
    }

    private fun stopConnection() {
        probeDialog?.dismiss()
        probeDialog = null
        probe?.cancel()
        probe = null
        lease?.close()
        lease = null
    }

    override fun onDestroy() {
        stopConnection()
        pendingConnect = null
        super.onDestroy()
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

    private fun openTables(current: WifiLease<Network>) {
        if (current !== lease || isFinishing || isDestroyed || !current.handOff()) return
        lease = null  // теперь сеть удерживает экран таблиц
        try {
            startActivity(Intent(this, PpkPickActivity::class.java).putExtra(PpkNetwork.SESSION, current.id))
        } catch (_: RuntimeException) {
            current.close()
            notice("Не удалось открыть список таблиц. Подключитесь снова.")
        }
    }

    private fun verifyDevice(network: Network) {
        val current = lease ?: return
        if (probe != null || network != current.network || isFinishing || isDestroyed) return
        lateinit var attempt: PpkProbe
        // A timeout and a late socket callback may race. Only the current attempt may open UI.
        fun complete(action: () -> Unit) {
            runOnUiThread {
                if (current !== lease || current.network != network || attempt !== probe) return@runOnUiThread
                probe = null
                attempt.cancel()
                if (isFinishing || isDestroyed) { stopConnection(); return@runOnUiThread }
                action()
            }
        }
        attempt = PpkProbe(
            socketFactory = network.socketFactory,
            onDone = { count, answered -> complete {
                if (answered == 250) {
                    notice("Прибор отвечает. Занятых слотов УСО: $count")
                    openTables(current)
                } else {
                    probeDialog = AlertDialog.Builder(this)
                        .setTitle("Опрос прибора неполный")
                        .setMessage("Получено ответов: $answered из 250. Найдено занятых слотов: $count. Повторите проверку перед записью.")
                        .setPositiveButton("Повторить опрос") { _, _ -> verifyDevice(network) }
                        .setNegativeButton("Вернуться") { _, _ -> stopConnection() }
                        .setOnCancelListener { stopConnection() }
                        .show()
                }
            } },
            onFail = { msg -> complete {
                stopConnection()
                val denied = msg.contains("EPERM", ignoreCase = true)
                val details = if (denied) {
                    "Android запретил использовать Wi-Fi прибора (EPERM). Проверьте разрешения PRIME и ограничения сети на телефоне."
                } else msg
                probeDialog = AlertDialog.Builder(this)
                    .setTitle(if (denied) "Нет доступа к Wi-Fi прибора" else "Прибор не ответил")
                    .setMessage(details + "\n\nЗапись не запускалась. Выберите сеть прибора заново.")
                    .setPositiveButton("Вернуться", null)
                    .show()
            } }
        )
        probe = attempt
        try {
            attempt.start()
        } catch (_: RuntimeException) {
            stopConnection()
            notice("Не удалось начать опрос. Подключитесь к сети прибора заново.")
        }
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
