package com.example.devicescanner.ui

// ─── Импорты ────────────────────────────────────────────────────────────────
import android.content.Intent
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

/**
 * Экран «Приборы в сети RS-485» (новая задача 23.12).
 *
 * Появляется после подключения к сети прибора вместо прямого опроса:
 *   1. DeviceDiscovery опрашивает адреса 0..250 и собирает всех ответивших.
 *   2. Список показывает найденные приборы: адрес (+ имя/тип, когда регистры
 *      будут подтверждены — см. DeviceDiscovery).
 *   3. Выбор прибора записывает его адрес в PpkNetwork.addr — дальше опрос
 *      слотов и заливка автоматически идут на ВЫБРАННОМ приборе:
 *      PpkProbe читает адрес из PpkNetwork, UsoConfigWriter — тоже.
 *   4. Кнопка «Пересканировать» повторяет поиск (прибор мог включиться
 *      или уйти из сети между прогонами).
 *
 * UI собирается программно, как в PpkPickActivity, — без макета XML.
 */
class DevicePickActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout

    /** Предохранитель от повторного запуска опроса (аналог verifyStarted). */
    private var probeStarted = false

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

        listContainer.removeAllViews()
        listContainer.addView(button("⟳ Пересканировать сеть") { startScan() })
        listContainer.addView(label("Ищу приборы в сети RS-485… (до ~35 секунд)"))

        DeviceDiscovery(
            socketFactory = net.socketFactory,
            onDone = { devices -> runOnUiThread { showDevices(devices) } },
            onFail = { msg -> runOnUiThread { showScanFail(msg) } }
        ).start()
    }

    /** Отрисовка найденных приборов. */
    private fun showDevices(devices: List<FoundDevice>) {
        // Убираем строку «Ищу приборы…» — она первая после кнопки пересканирования
        if (listContainer.childCount > 1) listContainer.removeViewAt(1)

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
        devices.forEach { d ->
            // Пока регистры имени/типа не подтверждены, показываем адрес.
            // После подтверждения NAME_REG/KIND_REG здесь появятся имя и тип.
            val title = buildString {
                append("Прибор · адрес ${d.addr}")
                if (d.addr == 0) append(" (заводской)")
                if (d.name != null) append(" — ${d.name}")
                if (d.kind != null) append(" · ${d.kind}")
            }
            val subtitle = if (d.name != null || d.kind != null)
                "адрес ${d.addr} в RS-485-сети" else ""
            listContainer.addView(
                button(title, big = true) { pickDevice(d) },
                // Вставляем после кнопки пересканирования и подписи,
                // чтобы порядок был: кнопка → счётчик → приборы
                listContainer.childCount
            )
        }
    }

    /** Выбор прибора: адрес в PpkNetwork → опрос слотов на этом адресе. */
    private fun pickDevice(device: FoundDevice) {
        if (probeStarted) return
        PpkNetwork.addr = device.addr
        Toast.makeText(
            this,
            "Выбран прибор, адрес ${device.addr}. Опрашиваю слоты…",
            Toast.LENGTH_SHORT
        ).show()
        startProbe()
    }

    /** Опрос слотов выбранного прибора — адрес берётся из PpkNetwork.addr. */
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
        listContainer.addView(button("⟳ Пересканировать сеть") { startScan() })
        listContainer.addView(label("Ошибка поиска: $msg"))
    }

    // ---------- Вспомогательное ----------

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
