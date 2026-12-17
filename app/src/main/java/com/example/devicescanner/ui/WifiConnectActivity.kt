class WifiConnectActivity : AppCompatActivity() {
    private lateinit var adapter: ApAdapter

    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val wifi by lazy { applicationContext.getSystemService(WifiManager::class.java) }

    // Сетевой объект подключённой точки — его надо отдать writer'у!
    object PpkNetwork { var network: Network? = null; var ssid: String? = null }

    override fun onCreate(savedInstanceState: Bundle?) {
        // ... разметка: RecyclerView со списком точек + кнопка «Подключиться»
        startScan()
    }

    private fun startScan() {
        // Нужны ACCESS_FINE_LOCATION + CHANGE_WIFI_STATE, скан на эмуляторе не работает
        val results = wifi.scanResults
            .filter { it.SSID?.startsWith("PPC", true) == true ||
                      it.SSID?.startsWith("KC", true) == true }
            .map { it.SSID to it.capabilities?.contains("WPA") == true }
        adapter.submit(results)
    }

    private fun connect(ssid: String, password: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
                    runOnUiThread {
                        // Далее: выбор конфига — Activity для выбора или диалог
                        ConfigPickActivity.start(this@WifiConnectActivity, ssid)
                    }
                }
                override fun onUnavailable() {
                    runOnUiThread { toast("Не подключилось: проверьте пароль") }
                }
            })
        } else {
            // Для API < 29 — WifiManager.addNetwork/changeNetwork (ваш минимум, если нужно)
        }
    }
}
