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
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.devicescanner.data.PpkNetwork
import com.google.android.material.button.MaterialButton
import com.example.devicescanner.R

class WifiConnectActivity : AppCompatActivity() {

    private lateinit var adapter: ApAdapter
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val wifi by lazy { applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wifi_connect)   // список RecyclerView + кнопка «Обновить»

        adapter = ApAdapter { ssid, isSecured -> showPasswordDialog(ssid) }
        findViewById<RecyclerView>(R.id.apList).layoutManager = LinearLayoutManager(this)
        findViewById<RecyclerView>(R.id.apList).adapter = adapter

        findViewById<MaterialButton>(R.id.btnRescan).setOnClickListener { startScan() }
        startScan()
    }

    private fun startScan() {
        // Нужны ACCESS_FINE_LOCATION + CHANGE_WIFI_STATE в манифесте,
        // и включённая геолокация — иначе scanResults будет пустым
        val results = wifi.scanResults
            .filter { it.SSID?.startsWith("PPC", true) == true ||
                      it.SSID?.startsWith("KC", true) == true }
            .map { it.SSID.orEmpty() }
        adapter.submit(results)
        if (results.isEmpty()) Toast.makeText(this, "Точек ППК/КС не найдено", Toast.LENGTH_SHORT).show()
    }

    // ============================================================
    // ДИАЛОГ ПАРОЛЯ — вот сюда встаёт код подсказки из серийника
    // ============================================================
    private fun showPasswordDialog(ssid: String) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 32, 64, 0)
        }
        val passwordInput = EditText(this).apply {
            hint = "Пароль"
            // подставляем сохранённый пароль, если уже подключались
            WifiCredentials.get(this@WifiConnectActivity, ssid)?.let { setText(it) }
        }
        container.addView(passwordInput)

        AlertDialog.Builder(this)
            .setTitle("Подключение к $ssid")
            .setView(container)
            .setPositiveButton("Подключить") { _, _ ->
                connect(ssid, passwordInput.text.toString())
            }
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
                PpkNetwork.network = network; PpkNetwork.ssid = ssid
                WifiCredentials.save(this@WifiConnectActivity, ssid, password)  // ← добавили
                runOnUiThread { /* как было: тост + переход к выбору конфига */ 
            
                    // Дальше — выбор конфигурации:
                    // ConfigPickActivity.start(this@WifiConnectActivity, ssid)
                }
            }
            override fun onUnavailable() {
                runOnUiThread { Toast.makeText(this@WifiConnectActivity, "Не подключилось: проверьте пароль", Toast.LENGTH_LONG).show() }
            }
        })
    }
}
