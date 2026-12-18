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
    private val onError: (String) -> Unit = {}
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

    fun writeUso(devices: List<UsoEntry>, socketFactory: SocketFactory? = null) {
        val cmds = buildCommands(devices)
        sent = 0; ackedCount = 0; total = cmds.size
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

    private fun buildCommands(devices: List<UsoEntry>): List<Cmd> {
        val out = ArrayList<Cmd>()
        out.add(Cmd(0, """{"addr":$ADDR,"write":0,"value":$START_MAGIC}"""))
        for (d in devices) {
            val base = USO_BASE + d.slot * SLOT_SIZE
            val serial = d.serialHex.toLong(16)
            out.add(Cmd(base, cmd(base, serial)))
            out.add(Cmd(base + 1, cmd(base + 1, d.devType)))
            out.add(Cmd(base + 3, cmd(base + 3, d.group)))
            out.add(Cmd(base + 10, cmdStr(base + 10, d.name.take(8))))
            out.add(Cmd(base + 11, cmdStr(base + 11, d.name.drop(8).take(8))))
            if (writeDisabled) out.add(Cmd(base + 2, cmd(base + 2, "false")))
            if (writeReactionMask) out.add(Cmd(base + 4, cmd(base + 4, 0)))
            if (writeFireReactions) for (off in 5..8) out.add(Cmd(base + off, cmd(base + off, 0)))
            if (writeEvt) out.add(Cmd(base + 9, cmd(base + 9, 0)))
            if (writeZones) {
                out.add(Cmd(ZONE_BASE + 2 * d.slot, cmd(ZONE_BASE + 2 * d.slot, 0)))
                out.add(Cmd(ZONE_BASE + 2 * d.slot + 1, cmd(ZONE_BASE + 2 * d.slot + 1, 0)))
            }
        }
        out.add(Cmd(0, """{"addr":$ADDR,"write":0,"value":0}"""))
        return out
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
                    val ok = text.contains("\"result\":true")
                    if (reg != null) onResult(reg, ok)
                    if (ok) ackedCount++
                    pump()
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
        if (::ws.isInitialized) ws.close(1000, "done")
        client?.dispatcher?.executorService?.shutdown()
    }
}
