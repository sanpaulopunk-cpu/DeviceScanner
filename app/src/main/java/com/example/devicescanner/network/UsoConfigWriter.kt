import okhttp3.*
import okhttp3.WebSocket
import java.util.concurrent.ArrayDeque
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Одно устройство для заливки. */
data class UsoEntry(
    val slot: Int,          // 0..249
    val serialHex: String,  // "062FC3" — конвертируется в DEC внутри
    val devType: Int,       // 183, 184, 186, 192, 249...
    val name: String,
    val group: Int          // 0..31, 0 = без группы
)

class UsoConfigWriter(
    private val host: String = "192.168.4.1",
    private val onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    private val onResult: (reg: Int, ok: Boolean) -> Unit = { _, _ -> },
    private val onError: (String) -> Unit = {}
) {
    // --- Карта регистров (подтверждена дампом) ---
    private val USO_BASE = 33447          // слот 0 начинается с serial
    private val SLOT_SIZE = 12
    private val ZONE_BASE = 37237         // evt_zone1/2 = ZONE_BASE + 2*slot, +1
    private val ADDR = 222
    private val START_MAGIC = 286331153   // 0x11111111
    private val WINDOW = 8                // неподтверждённых команд не больше

    // --- Опции «дописать позже» — пока все выключены ---
    var writeDisabled = false             // +2, false
    var writeReactionMask = false         // +4
    var writeFireReactions = false        // +5..+8
    var writeEvt = false                  // +9
    var writeZones = false                // отдельный блок

    data class Cmd(val reg: Int, val json: String)

    
    private lateinit var ws: WebSocket
    private val queue = ArrayDeque<Cmd>()
    private val acked = HashSet<Int>()
    private var total = 0
    private var started = false

    fun writeUso(devices: List<UsoEntry>, socketFactory: SocketFactory? = null) {
    val cmds = buildCommands(devices)
    acked.clear(); total = cmds.size; started = false
    queue.clear(); queue.addAll(cmds)

    // Клиент собираем в момент записи: фабрика сокетов известна только здесь
    val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .apply { socketFactory?.let { socketFactory(it) } }
        .build()

    ws = client.newWebSocket(
        Request.Builder().url("ws://$host:443").build(),
        listener
    )
}

    private fun buildCommands(devices: List<UsoEntry>): List<Cmd> {
        val out = ArrayList<Cmd>()
        out.add(Cmd(0, """{"addr":$ADDR,"write":0,"value":$START_MAGIC}"""))
        for (d in devices) {
            val base = USO_BASE + d.slot * SLOT_SIZE
            val serial = d.serialHex.toLong(16)          // "062FC3" -> 405443
            out.add(Cmd(base,      cmd(base, serial)))
            out.add(Cmd(base + 1,  cmd(base + 1, d.devType)))
            out.add(Cmd(base + 3,  cmd(base + 3, d.group)))
            out.add(Cmd(base + 10, cmdStr(base + 10, d.name.take(8))))
            out.add(Cmd(base + 11, cmdStr(base + 11, d.name.drop(8).take(8))))
            if (writeDisabled)      out.add(Cmd(base + 2, cmd(base + 2, "false")))
            if (writeReactionMask)  out.add(Cmd(base + 4, cmd(base + 4, 0)))
            if (writeFireReactions) {
                for (off in 5..8) out.add(Cmd(base + off, cmd(base + off, 0)))
            }
            if (writeEvt) out.add(Cmd(base + 9, cmd(base + 9, 0)))
            if (writeZones) {
                out.add(Cmd(ZONE_BASE + 2 * d.slot,     cmd(ZONE_BASE + 2 * d.slot, 0)))
                out.add(Cmd(ZONE_BASE + 2 * d.slot + 1, cmd(ZONE_BASE + 2 * d.slot + 1, 0)))
            }
        }
        out.add(Cmd(0, """{"addr":$ADDR,"write":0,"value":0}"""))
        return out
    }

    private fun cmd(reg: Int, value: Any) = """{"addr":$ADDR,"write":$reg,"value":$value}"""
    private fun cmdStr(reg: Int, value: String) =
        """{"addr":$ADDR,"write":$reg,"value":"$value"}"""

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket) {
            started = true
            pump()
        }
        override fun onMessage(webSocket: WebSocket, text: String) {
            when {
                text.contains("\"result\"") -> {
                    val reg = Regex("\"write\":(\\d+)").find(text)
                        ?.groupValues?.get(1)?.toIntOrNull()
                    if (reg != null) {
                        val ok = text.contains("\"result\":true")
                        onResult(reg, ok)
                        if (ok) acked.add(reg)
                        pump()
                    }
                }
                text.contains("\"ping\"") -> ws.send("""{"ping":0}""")
                // {"digest":...} — статусы прибора, пропускаем
            }
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            onError("Соединение потеряно: ${t.message}. " +
                    "Осталось отправить: ${total - acked.size}. Повторите заливку — уже записанные регистры перезапишутся без вреда.")
        }
    }

    private fun pump() {
        while (queue.isNotEmpty() && total - queue.size + WINDOW > acked.size + WINDOW) {
            // держим окно: непревышать WINDOW неподтверждённых
            val inFlight = queue.size - (total - acked.size).coerceAtLeast(0)
            val unacked = total - acked.size - queue.size
            if (unacked >= WINDOW) break
            val c = queue.poll() ?: break
            ws.send(c.json)
        }
        onProgress(acked.size, total)
    }

    fun close() {
    if (::ws.isInitialized) ws.close(1000, "done")
}
