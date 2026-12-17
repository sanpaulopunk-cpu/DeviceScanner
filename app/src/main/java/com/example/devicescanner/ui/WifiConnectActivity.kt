package com.example.devicescanner.ui

import android.app.AlertDialog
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
import android.content.Intent

class WifiConnectActivity : AppCompatActivity() {

    private lateinit var adapter: ApAdapter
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
        android.content.pm.PackageManager.PERMISSION_GRANTED) {
        startScan()
    }
}

    private fun startScan() {
    val results = wifi.scanResults
    Toast.makeText(this, "Скан: ${results.size} сетей", Toast.LENGTH_SHORT).show()
    results.forEach {
        android.util.Log.d("APSCAN", "SSID='${it.SSID}'")
    }

    val filtered = results
        .mapNotNull { it.SSID }
        .map { it.replace('\u00A0', ' ').replace('\u202F', ' ').trim() }
        .filter { ssid ->
            ssid.startsWith("ППК", ignoreCase = true) ||
            ssid.startsWith("ППК", ignoreCase = true) ||
            ssid.startsWith("PPC", ignoreCase = true) ||
            ssid.startsWith("KC", ignoreCase = true)  ||
            ssid.startsWith("КС", ignoreCase = true)  ||
            ssid.startsWith("KS", ignoreCase = true)
        }

    adapter.submit(filtered)
    if (filtered.isEmpty()) {
        Toast.makeText(this, "Точек ППК/КС не найдено", Toast.LENGTH_SHORT).show()
    }
}

    private fun showPasswordDialog(ssid: String) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 32, 64, 0)
        }
        val passwordInput = EditText(this).apply {
            hint = "Пароль"
            WifiCredentials.get(this@WifiConnectActivity, ssid)?.let { setText(it) }
        }
        container.addView(passwordInput)

        AlertDialog.Builder(this)
            .setTitle("Подключение к $ssid")
            .setView(container)
            .setPositiveButton("Подключить") { _, _ -> connect(ssid, passwordInput.text.toString()) }
            .setNegativeButton("Отмена", null)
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
        holder.view.setOnClickListener { onClick(items[position]) }
    }
}
