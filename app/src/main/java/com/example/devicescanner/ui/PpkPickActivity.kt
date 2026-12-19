package com.example.devicescanner.ui

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.data.DeviceTypes
import com.example.devicescanner.data.PpkNetwork
import com.example.devicescanner.data.UsoConfigWriter
import com.example.devicescanner.data.UsoEntry
import java.io.File
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import com.example.devicescanner.data.KnownNetworks
import android.widget.ProgressBar

// Экран выбора таблицы для заливки: ЖК/Дом → ППК/КС → подтверждение → заливка.
// Читает таблицы приложения напрямую (CSV), без промежуточных файлов.
// HEX частей блоков АМР-4 вычисляется от HEX базы; если в таблице пуст
// и сама база — HEX берётся с сайта по её производственному серийнику.
class PpkPickActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout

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
                // регистры (7 + 8) делает splitName в UsoConfigWriter.
                // Формулу считаем ЗДЕСЬ, один раз: оба места заливки
                // (обычная и после догрузки HEX с сайта) берут готовый r.name.
                val groupName = groupNames[r.group]?.takeIf { it.isNotBlank() } ?: ""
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
                            slot = r.num - 1,
                            serialHex = hex,
                            devType = DeviceTypes.devTypeFor(
                                r.prodSerial.ifBlank { hex }, r.type
                            ) ?: 0,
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

    private fun confirmAndWrite(table: File, d: TableData) {
        val msg = buildString {
            if (d.section.isNotBlank() || d.floor.isNotBlank())
                append("секция ${d.section}, этаж ${d.floor}\n")
            append("Устройств: ${d.devices.size + d.pending.size}")
            if (d.lookup.isNotEmpty())
                append("\nHEX баз блоков возьму с сайта: ${d.lookup.size}")
            if (d.skippedNoHex > 0)
                append("\nПропущено без HEX (плановые): ${d.skippedNoHex}")
        }
        AlertDialog.Builder(this)
            .setTitle("Залить в ППК: ${table.nameWithoutExtension}?")
            .setMessage(msg)
            .setPositiveButton("Залить") { _, _ -> startWrite(d) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun startWrite(d: TableData) {
        if (d.lookup.isEmpty()) { write(d.devices); return }
        title = "Получаю HEX баз с сайта…"
        Thread {
            val fetched = HashMap<String, String>()
            var failBlocks = 0
            d.lookup.forEach { (parent, sn) ->
                val hex = fetchHexFromSite(sn)
                if (hex != null) fetched[parent] = hex.uppercase() else failBlocks++
            }
            runOnUiThread {
                if (fetched.isEmpty()) {
                    Toast.makeText(
                        this,
                        "HEX баз блоков не получен с сайта — заливка отменена",
                        Toast.LENGTH_LONG
                    ).show()
                    return@runOnUiThread
                }
                val all = ArrayList(d.devices)
                var stillMissing = 0
                d.pending.groupBy { it.parentCode }.forEach { (parent, rows) ->
                    val baseHex = fetched[parent] ?: return@forEach
                    rows.forEach { r ->
                        val hex = if (r.prodSerial.isNotBlank()) baseHex
                                  else DeviceTypes.AMR4.subDevices
                                      .firstOrNull { it.title == r.type }
                                      ?.let { DeviceTypes.partHex(baseHex, it.offset) }
                        if (hex == null) { stillMissing++; return@forEach }
                        all.add(
                            UsoEntry(
                                slot = r.num - 1,
                                serialHex = hex.uppercase(),
                                devType = DeviceTypes.devTypeFor(
                                    r.prodSerial.ifBlank { hex }, r.type
                                ) ?: 0,
                                name = r.name,
                                group = r.group
                            )
                        )
                    }
                }
                all.sortBy { it.slot }
                if (failBlocks > 0 || stillMissing > 0) {
                    Toast.makeText(
                        this,
                        "Блоков без HEX: $failBlocks (строк пропущено: $stillMissing)",
                        Toast.LENGTH_LONG
                    ).show()
                }
                write(all)
            }
        }.start()
    }

        private fun write(devices: List<UsoEntry>) {
        if (devices.isEmpty()) {
            Toast.makeText(this, "Заливать нечего", Toast.LENGTH_LONG).show()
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
                return@reconnect
            }

            // Окно прогресса: полоса, счётчик команд, финал отдельным окном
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
                .setCancelable(false)
                .create()
            dialog.show()

            val writer = UsoConfigWriter(
                onProgress = { done, total ->
                    runOnUiThread {
                        bar.max = total
                        bar.progress = done
                        text.text = "Заливка: $done из $total"
                    }
                },
                onError = { msg ->
                    runOnUiThread {
                        dialog.dismiss()
                        AlertDialog.Builder(this)
                            .setTitle("Ошибка заливки")
                            .setMessage(msg)
                            .setPositiveButton("Ок", null)
                            .show()
                    }
                },
                onComplete = {
                    runOnUiThread {
                        bar.progress = bar.max
                        text.text = "Готово: ${bar.max} из ${bar.max}"
                        AlertDialog.Builder(this)
                            .setTitle("Заливка завершена")
                            .setMessage(
                                "Все команды приняты прибором.\n" +
                                        "Переподключитесь по Wi-Fi и сверьте занятость слотов."
                            )
                            .setPositiveButton("Ок") { _, _ -> dialog.dismiss() }
                            .show()
                    }
                }
            )
            writer.writeUso(devices, socketFactory = factory)
        }
    }

    // Повторное подключение к той же сети прибора: SSID и пароль берём
    // из сохранённых сетей — пароль вводить заново не нужно
        private fun reconnect(onReady: (javax.net.SocketFactory?) -> Unit) {

        val ssid = PpkNetwork.ssid
        val pass = ssid?.let { KnownNetworks.password(this, it) }
        if (ssid.isNullOrBlank() || pass.isNullOrBlank()) {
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
            cm.requestNetwork(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    PpkNetwork.network = network
                    runOnUiThread { onReady(network.socketFactory) }
                }

                override fun onUnavailable() {
                    runOnUiThread { onReady(null) }
                }
            })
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
