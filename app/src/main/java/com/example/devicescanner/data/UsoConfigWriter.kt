package com.example.devicescanner.data

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Одно устройство для заливки. */
data class UsoEntry(
    val slot: Int,
    val serialHex: String,
    val devType: Int,
    val name: String,
    val group: Int
)

class UsoConfigWriter(
    private val host: String = "192.168.4.1",
    private val port: Int = 80,
    private val onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    private val onResult: (reg: Int, ok: Boolean) -> Unit = { _, _ -> },
    private val onError: (String) -> Unit = {},
    private val onComplete: () -> Unit = {}
) {
    // --- Карта регистров (подтверждена дампом) ---
    private val USO_BASE = 33447
    private val SLOT_SIZE = 12
    private val ZONE_BASE = 37237
    private val ADDR = 222
    private val START_MAGIC = 286331153
    private val WINDOW = 8

    var writeDisabled = false
    var writeReactionMask = false
    var writeFireReactions = false
    var writeEvt = false
    var writeZones = false

    private data class Cmd(val reg: Int, val json: String)

    private var client: OkHttpClient? = null
    private lateinit var ws: WebSocket
    private val queue = ArrayDeque<Cmd>()
    private var sent = 0
    private var ackedCount = 0
    private var total = 0
    private var doneNotified = false

    fun writeUso(devices: List<UsoEntry>, socketFactory: SocketFactory? = null) {
        val cmds = buildCommands(devices)
        sent = 0; ackedCount = 0; total = cmds.size; doneNotified = false
        queue.clear(); queue.addAll(cmds)

        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
        if (socketFactory != null) builder.socketFactory(socketFactory)
        val c = builder.build()
        client = c

        ws = c.newWebSocket(
            Request.Builder().url("ws://$host:$port/v2").build(),
            listener
        )
    }

    // Двухпроходная запись каждого слота: сначала стирание всех регистров
    // слота (нули и пустые строки), затем запись фактических значений.
    // Порядок держится на подтверждениях прибора: следующая команда уходит
    // только после ack предыдущей — фиксированные паузы не нужны.
    private fun buildCommands(devices: List<UsoEntry>): List<Cmd> {
        val out = ArrayList<Cmd>()
        out.add(Cmd(0, """{"addr":$ADDR,"write":0,"value":$START_MAGIC}"""))
        for (d in devices) {
            val base = USO_BASE + d.slot * SLOT_SIZE

            // --- проход 1: стирание слота ---
            for (off in 0 until SLOT_SIZE) {
                val reg = base + off
                out.add(
                    if (off == 10 || off == 11) Cmd(reg, cmdStr(reg, ""))
                    else Cmd(reg, cmd(reg, 0))
                )
            }
            if (writeZones) {
                out.add(Cmd(ZONE_BASE + 2 * d.slot, cmd(ZONE_BASE + 2 * d.slot, 0)))
                out.add(Cmd(ZONE_BASE + 2 * d.slot + 1, cmd(ZONE_BASE + 2 * d.slot + 1, 0)))
            }

            // --- проход 2: запись ---
            val serial = d.serialHex.toLongOrNull(16) ?: continue
            out.add(Cmd(base, cmd(base, serial)))
            // Тип пишем только если он реально определён: ноль прибор
            // игнорирует, а писать ноль поверх старого типа нельзя
            if (d.devType > 0) out.add(Cmd(base + 1, cmd(base + 1, d.devType)))
            out.add(Cmd(base + 3, cmd(base + 3, d.group)))
            val (n1, n2) = splitName(d.name)
            out.add(Cmd(base + 10, cmdStr(base + 10, n1)))
            if (n2.isNotEmpty()) out.add(Cmd(base + 11, cmdStr(base + 11, n2)))
            if (writeDisabled) out.add(Cmd(base + 2, cmd(base + 2, "false")))
            if (writeReactionMask) out.add(Cmd(base + 4, cmd(base + 4, 0)))
            if (writeFireReactions) for (off in 5..8) out.add(Cmd(base + off, cmd(base + off, 0)))
            if (writeEvt) out.add(Cmd(base + 9, cmd(base + 9, 0)))
        }
        out.add(Cmd(0, """{"addr":$ADDR,"write":0,"value":0}"""))
        return out
    }

    // Имя раскладывается по регистрам по БАЙТАМ, а не по символам:
    // кириллица в UTF-8 занимает 2 байта, и разрез по 8 символов рвал
    // слово посреди буквы — отсюда «куски» в названиях на приборе.
    // Регистр вмещает 8 байт: кириллических букв — до 4 на половину.
    private fun splitName(name: String): Pair<String, String> {
        fun takeWithin(s: String, maxBytes: Int): String {
            var b = 0
            var end = 0
            for (ch in s) {
                val need = ch.toString().toByteArray(Charsets.UTF_8).size
                if (b + need > maxBytes) break
                b += need; end++
            }
            return s.take(end)
        }
        val first = takeWithin(name, 8)
        val rest = name.substring(first.length)
        return first to takeWithin(rest, 8)
    }

    private fun cmd(reg: Int, value: Any) = """{"addr":$ADDR,"write":$reg,"value":$value}"""
    private fun cmdStr(reg: Int, value: String) = """{"addr":$ADDR,"write":$reg,"value":"$value"}"""

    @Synchronized
    private fun pump() {
        while (queue.isNotEmpty() && (sent - ackedCount) < WINDOW) {
            val c = queue.poll() ?: break
            sent++
            ws.send(c.json)
        }
        onProgress(ackedCount.coerceAtMost(total), total)
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            pump()
        }
        override fun onMessage(webSocket: WebSocket, text: String) {
            when {
                text.contains("\"result\"") -> {
                    val reg = Regex("\"write\":(\\d+)").find(text)
                        ?.groupValues?.get(1)?.toIntOrNull()
                    if (reg != null) onResult(reg, text.contains("\"result\":true"))
                    ackedCount++
                    pump()
                    if (total > 0 && ackedCount >= total && !doneNotified) {
                        doneNotified = true
                        try { ws.close(1000, "done") } catch (_: Exception) {}
                        onComplete()
                    }
                }
                text.contains("\"ping\"") -> ws.send("""{"ping":0}""")
            }
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            onError("Соединение потеряно: ${t.message}. " +
                    "Осталось отправить: ${total - ackedCount}. Повторите заливку — уже записанные регистры перезапишутся без вреда.")
        }
    }

    fun close() {
        if (::ws.isInitialized) try { ws.close(1000, "done") } catch (_: Exception) {}
        client?.dispatcher?.executorService?.shutdown()
    }
}
