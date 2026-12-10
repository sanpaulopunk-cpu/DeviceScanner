package com.example.devicescanner.data.printer

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

// BLE-драйвер Niimbot. Протокол по вики niim.blue:
// кадр 55 55 | cmd | len | data | XOR-контрольная сумма | aa aa
class NiimbotPrinter private constructor() {

    companion object {
        // UUID официального BLE-сервиса Niimbot
        private val SERVICE_UUID = UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2")
        private val CHAR_UUID = UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f")

        const val CMD_PRINT_START = 0x01
        const val CMD_SET_PAGE_SIZE = 0x13
        const val CMD_GET_RFID = 0x1A
        const val CMD_SET_DENSITY = 0x21
        const val CMD_SET_LABEL_TYPE = 0x23
        const val CMD_PRINT_STATUS = 0xA3
        const val CMD_ROW_INDEXED = 0x83
        const val CMD_EMPTY_ROW = 0x84
        const val CMD_BITMAP_ROW = 0x85
        const val CMD_HEARTBEAT = 0xDC
        const val CMD_PAGE_END = 0xE3
        const val CMD_PRINT_END = 0xF3

        @Volatile private var instance: NiimbotPrinter? = null
        fun get(): NiimbotPrinter = instance ?: synchronized(this) {
            instance ?: NiimbotPrinter().also { instance = it }
        }
    }

    interface Listener {
        fun onConnected(name: String)
        fun onDisconnected(reason: String)
        fun onLog(line: String)
    }

    var listener: Listener? = null

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val rx = ByteArrayOutputStream()
    private val lastResponse = AtomicReference<Pair<Int, ByteArray>?>(null)
    private val writeLock = Object()

    var connected = false
        private set
    var deviceName = ""
        private set

    // ---------- подключение ----------

    @SuppressLint("MissingPermission")
    fun connect(context: Context, device: BluetoothDevice) {
        disconnect("")
        deviceName = device.name ?: device.address
        gatt = device.connectGatt(
            context.applicationContext, false, callback, BluetoothDevice.TRANSPORT_LE
        )
    }

    @SuppressLint("MissingPermission")
    fun disconnect(reason: String) {
        connected = false
        try { gatt?.disconnect() } catch (e: Exception) {}
        try { gatt?.close() } catch (e: Exception) {}
        gatt = null
        writeChar = null
        synchronized(rx) { rx.reset() }
        if (reason.isNotEmpty()) handler.post { listener?.onDisconnected(reason) }
    }

    private val callback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> g.discoverServices()
                BluetoothProfile.STATE_DISCONNECTED -> {
                    val was = connected
                    connected = false
                    if (was) handler.post { listener?.onDisconnected("соединение потеряно") }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                handler.post { listener?.onDisconnected("GATT: ошибка сервисов") }
                return
            }
            // Сначала пробуем официальные UUID Niimbot,
            // иначе ищем любую характеристику NOTIFY + WRITE_NO_RESPONSE
            var ch = g.getService(SERVICE_UUID)?.getCharacteristic(CHAR_UUID)
            if (ch == null) {
                outer@ for (svc in g.services) {
                    if (svc.uuid.toString().length <= 8) continue // стандартные сервисы пропускаем
                    for (c in svc.characteristics) {
                        if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 &&
                            c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
                        ) { ch = c; break@outer }
                    }
                }
            }
            if (ch == null) {
                handler.post { listener?.onDisconnected("это не принтер Niimbot") }
                return
            }
            writeChar = ch
            g.setCharacteristicNotification(ch, true)
            for (d in ch.descriptors) {
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(d)
            }
            connected = true
            handler.post { listener?.onConnected(deviceName) }
        }

        // Новый колбэк (Android 13+)
        override fun onCharacteristicChanged(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray
        ) {
            feedRx(value)
        }

        // Старый колбэк (Android 12 и ниже): система вызывает именно его,
        // без него данные от принтера не доходили бы до feedRx
        @Deprecated("Совместимость с Android < 13")
        override fun onCharacteristicChanged(
            g: BluetoothGatt, c: BluetoothGattCharacteristic
        ) {
            @Suppress("DEPRECATION")
            val v = c.value
            if (v != null) feedRx(v)
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int
        ) {
            synchronized(writeLock) { writeLock.notifyAll() }
        }
    }

    // ---------- приём кадров ----------

    private fun feedRx(chunk: ByteArray) {
        synchronized(rx) {
            rx.write(chunk)
            val all = rx.toByteArray()
            var i = 0
            while (i + 4 <= all.size) {
                if (all[i] != 0x55.toByte() || all[i + 1] != 0x55.toByte()) { i++; continue }
                val cmd = all[i + 2].toInt() and 0xFF
                val len = all[i + 3].toInt() and 0xFF
                val end = i + 4 + len + 3
                if (end > all.size) break // недокадр — ждём остаток
                val data = all.copyOfRange(i + 4, i + 4 + len)
                var cs = cmd xor len
                for (b in data) cs = cs xor (b.toInt() and 0xFF)
                if (cs == (all[end - 3].toInt() and 0xFF)) onFrame(cmd, data)
                i = end
            }
            rx.reset()
            if (i < all.size) rx.write(all, i, all.size - i)
        }
    }

    private fun onFrame(cmd: Int, data: ByteArray) {
        if (cmd == 0xD3) return // незатребованный прогресс строки — игнорируем
        lastResponse.set(Pair(cmd, data))
    }

    // ---------- запись ----------

    @SuppressLint("MissingPermission")
    private fun writeBytes(payload: ByteArray) {
        val ch = writeChar ?: throw IllegalStateException("нет BLE-характеристики")
        var off = 0
        while (off < payload.size) {
            val n = minOf(20, payload.size - off)
            ch.value = payload.copyOfRange(off, off + n)
            if (gatt?.writeCharacteristic(ch) != true)
                throw IllegalStateException("BLE: не удалось отправить")
            synchronized(writeLock) { writeLock.wait(50) }
            off += n
        }
    }

    private fun frame(cmd: Int, data: ByteArray): ByteArray {
        val len = data.size
        val buf = ByteArray(len + 7)
        buf[0] = 0x55; buf[1] = 0x55
        buf[2] = cmd.toByte(); buf[3] = len.toByte()
        data.copyInto(buf, 4)
        var cs = cmd xor len
        for (b in data) cs = cs xor (b.toInt() and 0xFF)
        buf[len + 4] = cs.toByte()
        buf[len + 5] = 0xAA.toByte(); buf[len + 6] = 0xAA.toByte()
        return buf
    }

    private fun transceive(
        cmd: Int, data: ByteArray, expect: IntArray, timeoutMs: Long = 2000
    ): ByteArray? {
        lastResponse.set(null)
        writeBytes(frame(cmd, data))
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            lastResponse.get()?.let { (op, d) ->
                if (op in expect) return d
                if (op == 0xDB) throw IllegalStateException("принтер: ${dbError(d)}")
                if (op == 0x00) return null // команда не поддержана
            }
            Thread.sleep(20)
        }
        return null
    }

    private fun dbError(d: ByteArray): String {
        val code = if (d.isNotEmpty()) d[0].toInt() and 0xFF else -1
        return when (code) {
            0x0d -> "нет ленты"
            0x10 -> "не та бумага"
            0x11 -> "ошибка установки бумаги"
            0x13 -> "плотность не поддержана"
            0x16 -> "ошибка связи"
            0x1b -> "B3S: нестандартный выход бумаги"
            0x22 -> "RFID не поддерживается"
            else -> "код ошибки 0x${"%02x".format(code)}"
        }
    }

    // ---------- печать ----------

    fun printBitmap(bmp: Bitmap, copies: Int, density: Int, onDone: (String?) -> Unit) {
        executor.execute {
            var err: String? = null
            try {
                if (!connected) throw IllegalStateException("принтер не подключён")
                val w = bmp.width; val h = bmp.height
                if (w > 384) throw IllegalStateException("ширина этикетки превышает печатающую головку")
                val mono = LabelRenderer.toMonochrome(bmp)

                // 1. RFID рулона — опционально, печатаем и без него
                try {
                    transceive(CMD_GET_RFID, byteArrayOf(0x01), intArrayOf(0x1B), 1500)
                } catch (e: Exception) { /* без RFID печатаем дальше */ }
                // 2. Heartbeat
                transceive(CMD_HEARTBEAT, ByteArray(4), intArrayOf(0xD9, 0xDE), 2000)
                // 3. Тип этикетки: 1 = с зазором (die-cut)
                transceive(CMD_SET_LABEL_TYPE, byteArrayOf(0x01), intArrayOf(0x33), 2000)
                // 4. Плотность 1..5
                transceive(CMD_SET_DENSITY, byteArrayOf(density.toByte()), intArrayOf(0x31), 2000)
                // 5. PrintStart, 7-байтовый вариант для B-серии
                val ps = ByteArray(7)
                ps[0] = (copies shr 8).toByte(); ps[1] = copies.toByte()
                // ps[2..5] нули, ps[6] = 0 (чёрно-белая печать)
                transceive(CMD_PRINT_START, ps, intArrayOf(0x02), 3000)
                // 6. Пинг статуса
                transceive(CMD_PRINT_STATUS, byteArrayOf(0x01), intArrayOf(0xB3), 2000)
                // 7. SetPageSize: высота, ширина, копии (u16 BE)
                val sp = ByteArray(6)
                sp[0] = (h shr 8).toByte(); sp[1] = h.toByte()
                sp[2] = (w shr 8).toByte(); sp[3] = w.toByte()
                sp[4] = (copies shr 8).toByte(); sp[5] = copies.toByte()
                transceive(CMD_SET_PAGE_SIZE, sp, intArrayOf(0x14), 3000)
                // 8. Строки битмапа
                encodeAndSend(mono, w, h)
                // 9. PageEnd
                transceive(CMD_PAGE_END, byteArrayOf(0x01), intArrayOf(0xE4), 3000)
                // 10. Ждём подтверждение по счётчику напечатанных страниц
                val deadline = System.currentTimeMillis() + 30_000
                var done = false
                while (System.currentTimeMillis() < deadline) {
                    val st = transceive(CMD_PRINT_STATUS, byteArrayOf(0x01), intArrayOf(0xB3), 1500)
                    if (st != null && st.size >= 2) {
                        val printed = ((st[0].toInt() and 0xFF) shl 8) or (st[1].toInt() and 0xFF)
                        if (printed >= copies) { done = true; break }
                    }
                    Thread.sleep(90)
                }
                if (!done) throw IllegalStateException("принтер не подтвердил печать за 30 с")
                // 11. PrintEnd
                transceive(CMD_PRINT_END, byteArrayOf(0x01), intArrayOf(0xF4), 3000)
            } catch (e: Exception) {
                err = e.message ?: "неизвестная ошибка печати"
            }
            val e2 = err
            handler.post { onDone(e2) }
        }
    }

    private fun encodeAndSend(mono: BooleanArray, w: Int, h: Int) {
        var r = 0
        while (r < h) {
            val bits = BooleanArray(w)
            for (x in 0 until w) bits[x] = mono[r * w + x]
            val black = bits.count { it }
            if (black == 0) {
                // Пустые строки посылаем командой пропуска с счётчиком
                var cnt = 1
                while (r + cnt < h && cnt < 255) {
                    var any = false
                    for (x in 0 until w) if (mono[(r + cnt) * w + x]) { any = true; break }
                    if (any) break
                    cnt++
                }
                writeBytes(frame(CMD_EMPTY_ROW, byteArrayOf(
                    (r shr 8).toByte(), r.toByte(), cnt.toByte()
                )))
                r += cnt
            } else if (black <= 5) {
                // Мало чёрных точек — индексированные координаты
                val d = ByteArrayOutputStream()
                d.write((r shr 8) and 0xFF); d.write(r and 0xFF)
                val (c1, c2, c3) = popcounts(bits, w)
                d.write(c1); d.write(c2); d.write(c3)
                d.write(1) // repeat
                for (x in 0 until w) if (bits[x]) {
                    d.write((x shr 8) and 0xFF); d.write(x and 0xFF)
                }
                writeBytes(frame(CMD_ROW_INDEXED, d.toByteArray()))
                r++
            } else {
                // Обычная растровая строка
                val d = ByteArrayOutputStream()
                d.write((r shr 8) and 0xFF); d.write(r and 0xFF)
                val (c1, c2, c3) = popcounts(bits, w)
                d.write(c1); d.write(c2); d.write(c3)
                d.write(1)
                var acc = 0; var nb = 0
                for (x in 0 until w) {
                    acc = (acc shl 1) or (if (bits[x]) 1 else 0); nb++
                    if (nb == 8) { d.write(acc); acc = 0; nb = 0 }
                }
                if (nb > 0) d.write(acc shl (8 - nb))
                writeBytes(frame(CMD_BITMAP_ROW, d.toByteArray()))
                r++
            }
        }
    }

    private fun popcounts(bits: BooleanArray, w: Int): Triple<Int, Int, Int> {
        val t = w / 3
        fun cnt(from: Int, to: Int) = bits.slice(from until to).count { it }
        return Triple(cnt(0, t), cnt(t, 2 * t), cnt(2 * t, w))
    }
}
