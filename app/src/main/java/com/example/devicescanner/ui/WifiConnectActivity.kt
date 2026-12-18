package com.example.devicescanner.ui

import android.app.AlertDialog
import android.content.Intent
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
import com.example.devicescanner.data.PpkNetwork
import com.example.devicescanner.data.WifiCredentials
import com.google.zxing.integration.android.IntentIntegrator

class WifiConnectActivity : AppCompatActivity() {

    private lateinit var adapter: ApAdapter
    private var pendingSsid: String? = null
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val wifi by lazy {
        applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_wifi_connect)

            adapter = ApAdapter { ssid -> showPasswordDialog(ssid) }
            findViewById<RecyclerView>(R.id.apList).layoutManager = LinearLayoutManager(this)
            findViewById<RecyclerView>(R.id.apList).adapter = adapter

            findViewById<TextView>(R.id.btnRescan).setOnClickListener { startScan() }

            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                startScan()
            } else {
                requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION), 1)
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
            android.content.pm.PackageManager.PERMISSION_GRANTED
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
                if (p != null) {
                    showPasswordDialog(ssid, p)
                } else {
                    Toast.makeText(this, "Пароль с сайта не получен — введите вручную", Toast.LENGTH_LONG).show()
                    showPasswordDialog(ssid, null)
                }
            }
        } else {
            Toast.makeText(this, "В QR не найден идентификатор устройства", Toast.LENGTH_LONG).show()
        }
    }

    // Локальный разбор: HEX вида 1c21cf63 → DEC → последние 8 цифр
    private fun extractPassword(raw: String): String? {
        Regex("(?i)\\b[0-9a-f]{8}\\b").findAll(raw).firstOrNull()?.let { m ->
            m.value.toULongOrNull(16)?.toString()?.let { dec ->
                return dec.padStart(8, '0').takeLast(8)
            }
        }
        return null
    }

    // Загрузка страницы devices.rubetek.com/sn/<серийник> и разбор HEX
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

    private fun startScan() {
        val results = wifi.scanResults

        val names = results
            .mapNotNull { it.SSID }
            .map { it.replace('\u00A0', ' ').replace('\u202F', ' ').trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()

        val marked = names.map { ssid ->
            val isPpk = ssid.startsWith("ППК", ignoreCase = true) ||
                    ssid.startsWith("PPC", ignoreCase = true) ||
                    ssid.startsWith("КС", ignoreCase = true)  ||
                    ssid.startsWith("KC", ignoreCase = true)
            if (isPpk) "▶ $ssid" else ssid
        }

        adapter.submit(marked)
        if (marked.isEmpty()) {
            Toast.makeText(this, "Сети не найдены", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPasswordDialog(ssid: String, preset: String? = null) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 32, 64, 0)
        }
        val passwordInput = EditText(this).apply {
            hint = "Пароль"
            (preset ?: WifiCredentials.get(this@WifiConnectActivity, ssid))?.let { setText(it) }
        }
        container.addView(passwordInput)

        AlertDialog.Builder(this)
            .setTitle("Подключение к $ssid")
            .setView(container)
            .setPositiveButton("Подключить") { _, _ -> connect(ssid, passwordInput.text.toString()) }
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
                WifiCredentials.save(this@WifiConnectActivity, ssid, password)
                runOnUiThread {
                    Toast.makeText(this@WifiConnectActivity, "Подключено к $ssid", Toast.LENGTH_SHORT).show()
                    startActivity(Intent(this@WifiConnectActivity, ConfigPickActivity::class.java))
                }
            }

            override fun onUnavailable() {
                runOnUiThread {
                    Toast.makeText(this@WifiConnectActivity, "Не подключилось: проверьте пароль", Toast.LENGTH_LONG).show()
                }
            }
        })
    }
}

// ---------- Адаптер списка точек (лежит в этом же файле) ----------
class ApAdapter(private val onClick: (ssid: String) -> Unit) :
    RecyclerView.Adapter<ApAdapter.VH>() {

    private val items = mutableListOf<String>()

    fun submit(list: List<String>) {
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
        holder.view.text = items[position]
        holder.view.setOnClickListener { onClick(items[position].removePrefix("▶ ").trim()) }
    }
}
