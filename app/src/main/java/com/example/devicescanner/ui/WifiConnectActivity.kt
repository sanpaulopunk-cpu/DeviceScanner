package com.example.devicescanner.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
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

class WifiConnectActivity : AppCompatActivity() {

    private lateinit var adapter: ApAdapter
    private var pendingSsid: String? = null
    private var modeKnown = false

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
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
                ) startScan()
                else requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 1)
            }
            findViewById<TextView>(R.id.btnKnownMode).setOnClickListener {
                modeKnown = true
                showKnown()
            }
            findViewById<TextView>(R.id.btnWifiToggle).setOnClickListener { openWifiPanel() }

            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                startScan()
            } else {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 1)
            }
        } catch (e: Exception) {
            try {
                java.io.File(getExternalFilesDir(null), "crash_log.txt")
                    .appendText("${java.util.Date()}: ${e.stackTraceToString()}\n\n")
            } catch (_: Exception) {}
            Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && grantResults.firstOrNull() ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startScan()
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

    private fun connect(ssid: String, password: String) {
        if (password.isBlank()) {
            showPasswordDialog(ssid)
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

        connectivity.requestNetwork(req, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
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
                runOnUiThread {
                    Toast.makeText(
                        this@WifiConnectActivity,
                        "Не подключилось: проверьте пароль",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        })
    }

    // Программно выключить Wi-Fi Android 10+ запрещает — открываем системную
    // панель, где переключатель дёргается одним тапом, эфир пересканируется
    private fun openWifiPanel() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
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

    // Сверка прибора: жив ли, сколько УСО на борту.
    // Если по SSID нашёлся «левый» прибор или роутер — запросы останутся
    // без ответа, и пользователь узнает об этом до заливки, а не после.
    private fun verifyDevice(network: Network) {
        PpkProbe(
            socketFactory = network.socketFactory,
            onDone = { count ->
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Прибор отвечает. Занятых слотов УСО: $count",
                        Toast.LENGTH_LONG
                    ).show()
                    startActivity(Intent(this@WifiConnectActivity, ConfigPickActivity::class.java))
                }
            },
            onFail = { msg ->
                try {
                    java.io.File(getExternalFilesDir(null), "crash_log.txt")
                        .appendText("${java.util.Date()}: ОПРОС: $msg\n")
                } catch (_: Exception) {}
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Прибор не отвечает")
                        .setMessage(
                            "$msg\n\nВозможно, подключение попало на точку с таким же именем, " +
                                    "но это не ППК/КС. Продолжить всё равно?"
                        )
                        .setPositiveButton("Продолжить") { _, _ ->
                            startActivity(Intent(this@WifiConnectActivity, ConfigPickActivity::class.java))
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
