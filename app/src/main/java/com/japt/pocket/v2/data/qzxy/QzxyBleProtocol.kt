package com.japt.pocket.v2.data.qzxy

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * 趣智蓝牙水控设备帧协议（纯函数，可单测，基于 MIT 开源项目 yehu-imei/linyu）：
 * - 二进制帧：`0x60 0x00 (data.size+3) 0x80 cmd 0x00 data[...] crc 0x16`
 * - 线上帧：`#` + 二进制帧大写 HEX 文本 + `\n`
 */
object QzxyBleFrame {
    const val HEAD = 0x60
    const val TAIL = 0x16
    const val WIRE_START = 0x23
    const val WIRE_END = 0x0A
    private const val FLAG = 0x80
    private const val HEX = "0123456789ABCDEF"

    fun build(cmd: Int, data: ByteArray = ByteArray(0)): ByteArray {
        require(data.size <= 252) { "BLE frame payload too large: ${data.size}" }
        val len = data.size + 3
        val frame = ByteArray(data.size + 8)
        frame[0] = HEAD.toByte()
        frame[1] = 0
        frame[2] = len.toByte()
        frame[3] = FLAG.toByte()
        frame[4] = cmd.toByte()
        frame[5] = 0
        System.arraycopy(data, 0, frame, 6, data.size)
        var sum = 0
        for (b in data) sum += b.toInt() and 0xFF
        frame[6 + data.size] = ((sum + FLAG + cmd) % 256).toByte()
        frame[7 + data.size] = TAIL.toByte()
        return frame
    }

    fun toWire(frame: ByteArray): ByteArray {
        val hex = toHex(frame).toByteArray(Charsets.US_ASCII)
        val out = ByteArray(hex.size + 2)
        out[0] = WIRE_START.toByte()
        System.arraycopy(hex, 0, out, 1, hex.size)
        out[out.size - 1] = WIRE_END.toByte()
        return out
    }

    fun cmdToWire(cmd: Int, data: ByteArray = ByteArray(0)): ByteArray = toWire(build(cmd, data))

    fun verify(frame: ByteArray): Boolean {
        if (frame.size < 8) return false
        if ((frame[0].toInt() and 0xFF) != HEAD) return false
        val len = frame[2].toInt() and 0xFF
        if (frame.size != len + 5) return false
        if ((frame.last().toInt() and 0xFF) != TAIL) return false
        val dataLen = len - 3
        if (dataLen < 0) return false
        var sum = 0
        for (i in 0 until dataLen) sum += frame[6 + i].toInt() and 0xFF
        val expected = (sum + (frame[3].toInt() and 0xFF) + (frame[4].toInt() and 0xFF)) % 256
        return (frame[frame.size - 2].toInt() and 0xFF) == expected
    }

    fun parseWire(wire: ByteArray): ByteArray? {
        if (wire.isEmpty() || (wire.last().toInt() and 0xFF) != WIRE_END) return null
        val lastStartIdx = wire.indexOfLast { (it.toInt() and 0xFF) == WIRE_START }
        val start = if (lastStartIdx >= 0) lastStartIdx + 1 else 0
        val hexLen = wire.size - start - 1
        if (hexLen <= 0 || hexLen % 2 != 0) return null
        val frame = fromHex(String(wire, start, hexLen, Charsets.US_ASCII)) ?: return null
        return if (verify(frame)) frame else null
    }

    fun cmdOf(frame: ByteArray): Int = frame[4].toInt() and 0xFF

    fun payloadOf(frame: ByteArray): ByteArray? {
        if (!verify(frame)) return null
        val dataLen = (frame[2].toInt() and 0xFF) - 3
        if (dataLen < 0) return null
        return frame.copyOfRange(6, 6 + dataLen)
    }

    fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v shr 4]).append(HEX[v and 0xF])
        }
        return sb.toString()
    }

    fun fromHex(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hexDigit(hex[i * 2]) ?: return null
            val lo = hexDigit(hex[i * 2 + 1]) ?: return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexDigit(c: Char): Int? = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> null
    }
}

data class QzxyBleQueryState(
    val protocolType: String,
    val randomNumber: String,
    val state: Int,
    val devType: Int,
    val a1: Int,
)

object QzxyBleQueryParser {
    fun requestData(): ByteArray = byteArrayOf(0)

    fun parse(payload: ByteArray): QzxyBleQueryState? {
        if (payload.isEmpty() || (payload[0].toInt() and 0xFF) != 0x80) return null
        return when {
            payload.size == 28 -> QzxyBleQueryState(
                protocolType = "",
                randomNumber = QzxyBleFrame.toHex(payload.copyOfRange(21, 23)),
                state = payload[19].toInt() and 0xFF,
                devType = payload[23].toInt() and 0xFF,
                a1 = payload[24].toInt() and 0xFF,
            )
            payload.size >= 31 -> QzxyBleQueryState(
                protocolType = "%02X".format(payload[19].toInt() and 0xFF),
                randomNumber = QzxyBleFrame.toHex(payload.copyOfRange(24, 28)),
                state = payload[28].toInt() and 0xFF,
                devType = payload[29].toInt() and 0xFF,
                a1 = payload[30].toInt() and 0xFF,
            )
            else -> null
        }
    }
}

data class NearbyBleDevice(
    val macPlain: String,
    val macColon: String,
    val bleName: String,
    val rssi: Int,
)

sealed interface BleConnectOutcome {
    data object Ready : BleConnectOutcome
    data object NoWaterService : BleConnectOutcome
    data class Failed(val reason: String) : BleConnectOutcome
}

@SuppressLint("MissingPermission")
class QzxyBleScanner(context: Context) {
    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val _devices = MutableStateFlow<List<NearbyBleDevice>>(emptyList())
    val devices: StateFlow<List<NearbyBleDevice>> = _devices.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val seen = LinkedHashMap<String, NearbyBleDevice>()

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.device?.name ?: result.scanRecord?.deviceName ?: ""
            if (!name.contains("KLCXKJ-Water", ignoreCase = true)) return
            val addr = result.device?.address ?: return
            val plain = QzxyCrypto.normalizeMacPlain(addr) ?: return
            val colon = QzxyCrypto.normalizeMacColon(plain) ?: addr
            synchronized(seen) {
                seen[plain] = NearbyBleDevice(plain, colon, name, result.rssi)
                _devices.value = seen.values.sortedByDescending { it.rssi }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            _scanning.value = false
        }
    }

    fun startScan(): Result<Unit> {
        val a = adapter ?: return Result.failure(IllegalStateException("本机不支持蓝牙"))
        if (!a.isEnabled) return Result.failure(IllegalStateException("请先开启手机蓝牙"))
        val scanner = a.bluetoothLeScanner ?: return Result.failure(IllegalStateException("蓝牙扫描器暂不可用"))
        stopScan()
        synchronized(seen) { seen.clear() }
        _devices.value = emptyList()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        return runCatching {
            scanner.startScan(null, settings, callback)
            _scanning.value = true
        }
    }

    fun stopScan() {
        if (!_scanning.value) return
        _scanning.value = false
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
    }
}

/** 每次连接独占一个单调递增的代次；旧 GATT 回调代次不匹配即丢弃。 */
internal class QzxyBleConnectionGate {
    private val lock = Any()
    private var current = 0L

    fun begin(): Long = synchronized(lock) {
        current += 1
        current
    }

    fun invalidate() = synchronized(lock) {
        current += 1
    }

    fun isCurrent(generation: Long): Boolean = synchronized(lock) {
        generation != 0L && generation == current
    }

    fun snapshot(): Long = synchronized(lock) { current }
}

@SuppressLint("MissingPermission")
class QzxyBleController(private val context: Context) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000FF00-0000-1000-8000-00805F9B34FB")
        val NOTIFY_UUID: UUID = UUID.fromString("0000FF01-0000-1000-8000-00805F9B34FB")
        val WRITE_UUID: UUID = UUID.fromString("0000FF02-0000-1000-8000-00805F9B34FB")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val CHUNK = 20
        private const val CHUNK_GAP_MS = 20L
        const val CMD_QUERY = 0x23
        const val CMD_RATE = 0x21
        const val CMD_CLOSE = 0x22
        const val CMD_COLLECT = 0x85
        const val CMD_WRITE_BACK = 0x86
        private const val ACK_OK = 0x80
    }

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val stateLock = Any()
    private val connectionGate = QzxyBleConnectionGate()
    private val replyGate = QzxyBleReplyGate()
    private val rxBuf = ByteArrayOutputStream()
    private var notifySignal: CompletableDeferred<Boolean>? = null
    private var writeSignal: CompletableDeferred<Boolean>? = null
    @Volatile private var ready = false
    @Volatile private var sawNoService = false
    @Volatile private var connectedMacPlain: String? = null

    val isReady: Boolean get() = synchronized(stateLock) { ready && connectedMacPlain != null }

    suspend fun ensureConnected(mac: String, timeoutMs: Long = 15_000L): BleConnectOutcome {
        val plain = QzxyCrypto.normalizeMacPlain(mac)
        val alreadyReady = synchronized(stateLock) { ready && plain != null && connectedMacPlain == plain }
        if (alreadyReady) return BleConnectOutcome.Ready
        return connect(mac, timeoutMs)
    }

    suspend fun connect(mac: String, timeoutMs: Long = 15_000L): BleConnectOutcome {
        val a = adapter ?: return BleConnectOutcome.Failed("本机无蓝牙适配器")
        if (!a.isEnabled) return BleConnectOutcome.Failed("蓝牙未开启")
        val plain = QzxyCrypto.normalizeMacPlain(mac) ?: return BleConnectOutcome.Failed("设备 MAC 无效")
        val colon = QzxyCrypto.normalizeMacColon(plain) ?: return BleConnectOutcome.Failed("设备 MAC 无效")
        val device = runCatching { a.getRemoteDevice(colon) }.getOrNull()
            ?: return BleConnectOutcome.Failed("无法定位蓝牙设备")

        disconnect()
        val signal = CompletableDeferred<Boolean>()
        val generation: Long
        synchronized(stateLock) {
            generation = connectionGate.begin()
            ready = false
            sawNoService = false
            notifySignal = signal
        }

        return try {
            withTimeout(timeoutMs) {
                val connection = device.connectGatt(
                    context,
                    false,
                    callbackFor(generation),
                    BluetoothDevice.TRANSPORT_LE,
                )
                if (connection == null) {
                    signal.complete(false)
                } else {
                    val owned = synchronized(stateLock) {
                        if (connectionGate.isCurrent(generation)) {
                            gatt = connection
                            true
                        } else {
                            false
                        }
                    }
                    if (!owned) {
                        runCatching { connection.disconnect() }
                        runCatching { connection.close() }
                    }
                }
                val connected = signal.await() && synchronized(stateLock) {
                    if (connectionGate.isCurrent(generation) && ready) {
                        connectedMacPlain = plain
                        true
                    } else {
                        false
                    }
                }
                when {
                    connected -> BleConnectOutcome.Ready
                    !connectionGate.isCurrent(generation) -> BleConnectOutcome.Failed("蓝牙连接已取消")
                    sawNoService -> BleConnectOutcome.NoWaterService
                    else -> BleConnectOutcome.Failed("蓝牙连接中断")
                }
            }
        } catch (_: TimeoutCancellationException) {
            if (!connectionGate.isCurrent(generation)) BleConnectOutcome.Failed("蓝牙连接已取消")
            else if (sawNoService) BleConnectOutcome.NoWaterService
            else BleConnectOutcome.Failed("蓝牙连接超时，请靠近水表重试")
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            BleConnectOutcome.Failed("蓝牙连接异常：${t.message ?: t.javaClass.simpleName}")
        } finally {
            val shouldDisconnect = synchronized(stateLock) {
                if (notifySignal === signal) notifySignal = null
                connectionGate.isCurrent(generation) && (sawNoService || !ready)
            }
            if (shouldDisconnect) disconnect()
        }
    }

    fun disconnect() {
        val oldGatt: BluetoothGatt?
        val notify: CompletableDeferred<Boolean>?
        val writer: CompletableDeferred<Boolean>?
        synchronized(stateLock) {
            connectionGate.invalidate()
            ready = false
            connectedMacPlain = null
            replyGate.reset()
            oldGatt = gatt
            gatt = null
            writeChar = null
            notify = notifySignal
            writer = writeSignal
            synchronized(rxBuf) { rxBuf.reset() }
        }
        runCatching { oldGatt?.disconnect() }
        runCatching { oldGatt?.close() }
        notify?.takeIf { !it.isCompleted }?.complete(false)
        writer?.takeIf { !it.isCompleted }?.complete(false)
    }

    suspend fun queryState(timeoutMs: Long = 8_000L): QzxyBleQueryState? {
        val payload = sendAndAwait(CMD_QUERY, QzxyBleQueryParser.requestData(), timeoutMs = timeoutMs) ?: return null
        return QzxyBleQueryParser.parse(payload)
    }

    /**
     * 0x21 开阀应答：不再把超时/断连/取消/空载荷折叠成 false。
     * 只有明确状态码才判定成功或拒绝，其余一律 UNKNOWN 交给仓库进入待确认。
     */
    suspend fun writeRate(downData: ByteArray, timeoutMs: Long = 8_000L): QzxyBleAckOutcome =
        classifyQzxyBleRateAck(sendAndAwait(CMD_RATE, downData, timeoutMs = timeoutMs))

    /**
     * 0x22 关阀应答：0x80/0x81 为明确成功；超时、断连、取消、空载荷等为 UNKNOWN。
     */
    suspend fun closeValve(timeoutMs: Long = 8_000L): QzxyBleAckOutcome =
        classifyQzxyBleCloseAck(sendAndAwait(CMD_CLOSE, byteArrayOf(0), timeoutMs = timeoutMs))

    suspend fun collectConsumeData(timeoutMs: Long = 8_000L): ByteArray? =
        sendAndAwait(CMD_COLLECT, byteArrayOf(0), timeoutMs = timeoutMs)

    suspend fun writeBack(data: ByteArray, timeoutMs: Long = 8_000L): Boolean {
        val p = sendAndAwait(CMD_WRITE_BACK, data, timeoutMs = timeoutMs) ?: return false
        return p.isNotEmpty() && (p[0].toInt() and 0xFF) == ACK_OK
    }

    private suspend fun sendAndAwait(
        cmd: Int,
        data: ByteArray,
        replyCmd: Int = cmd,
        timeoutMs: Long,
    ): ByteArray? {
        val connectionGeneration = synchronized(stateLock) {
            if (ready && writeChar != null && gatt != null) connectionGate.snapshot() else 0L
        }
        if (connectionGeneration == 0L) return null
        val generation = replyGate.beginOperation()
        synchronized(rxBuf) { rxBuf.reset() }
        return try {
            if (!writeWire(QzxyBleFrame.cmdToWire(cmd, data), connectionGeneration, generation)) return null
            withTimeout(timeoutMs) {
                while (true) {
                    replyGate.poll(generation, replyCmd)?.let { return@withTimeout it }
                    if (!replyGate.isActive(generation)) return@withTimeout null
                    delay(5L)
                }
                @Suppress("UNREACHABLE_CODE") null
            }
        } catch (_: TimeoutCancellationException) {
            null
        } finally {
            replyGate.endOperation(generation)
        }
    }

    private suspend fun writeWire(
        wire: ByteArray,
        connectionGeneration: Long,
        replyGeneration: Long,
    ): Boolean {
        var offset = 0
        while (offset < wire.size) {
            val len = minOf(CHUNK, wire.size - offset)
            val isLastChunk = offset + len >= wire.size
            val chunk = wire.copyOfRange(offset, offset + len)
            val sig = CompletableDeferred<Boolean>()
            var c: BluetoothGattCharacteristic? = null
            var g: BluetoothGatt? = null
            synchronized(stateLock) {
                if (connectionGate.isCurrent(connectionGeneration) && ready) {
                    c = writeChar
                    g = gatt
                    if (c != null && g != null) writeSignal = sig
                }
            }
            val targetGatt = g ?: return false
            val targetChar = c ?: return false
            if (isLastChunk) {
                // 在提交最后一包（含 '\n'）前打开接收屏障，避免 MCU 快速回包在 Dispatchers.IO 恢复前被丢弃。
                if (!replyGate.markWriteComplete(replyGeneration)) {
                    synchronized(stateLock) { if (writeSignal === sig) writeSignal = null }
                    return false
                }
            }
            val accepted = runCatching { writeChunk(targetGatt, targetChar, chunk) }.getOrDefault(false)
            if (!accepted) {
                synchronized(stateLock) { if (writeSignal === sig) writeSignal = null }
                return false
            }
            val ok = try {
                withTimeout(3_000L) { sig.await() }
            } catch (_: TimeoutCancellationException) {
                false
            } finally {
                synchronized(stateLock) { if (writeSignal === sig) writeSignal = null }
            }
            if (!ok) return false
            offset += len
            if (offset < wire.size) delay(CHUNK_GAP_MS)
        }
        return true
    }

    private fun writeChunk(g: BluetoothGatt, c: BluetoothGattCharacteristic, chunk: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            c.value = chunk
            @Suppress("DEPRECATION")
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            g.writeCharacteristic(c)
        }

    private fun callbackFor(generation: Long) = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (!connectionGate.isCurrent(generation)) return
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    val discovered = status == BluetoothGatt.GATT_SUCCESS &&
                        runCatching { g.discoverServices() }.getOrDefault(false)
                    if (!discovered) {
                        val notify = synchronized(stateLock) {
                            if (connectionGate.isCurrent(generation)) notifySignal else null
                        }
                        notify?.takeIf { !it.isCompleted }?.complete(false)
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (g !== gatt && !connectionGate.isCurrent(generation)) return
                    val notify: CompletableDeferred<Boolean>?
                    val writer: CompletableDeferred<Boolean>?
                    val shouldCloseGatt: Boolean
                    synchronized(stateLock) {
                        if (!connectionGate.isCurrent(generation)) return
                        ready = false
                        connectedMacPlain = null
                        replyGate.reset()
                        shouldCloseGatt = (gatt === g)
                        if (shouldCloseGatt) {
                            gatt = null
                            writeChar = null
                        }
                        notify = notifySignal
                        writer = writeSignal
                    }
                    if (shouldCloseGatt) runCatching { g.close() }
                    notify?.takeIf { !it.isCompleted }?.complete(false)
                    writer?.takeIf { !it.isCompleted }?.complete(false)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val signal: CompletableDeferred<Boolean>?
            synchronized(stateLock) {
                if (!connectionGate.isCurrent(generation)) return
                signal = notifySignal
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                signal?.takeIf { !it.isCompleted }?.complete(false)
                return
            }
            val svc = g.getService(SERVICE_UUID)
            val notify = svc?.getCharacteristic(NOTIFY_UUID)
            val write = svc?.getCharacteristic(WRITE_UUID)
            if (svc == null || notify == null || write == null) {
                synchronized(stateLock) {
                    if (connectionGate.isCurrent(generation)) sawNoService = true
                }
                signal?.takeIf { !it.isCompleted }?.complete(false)
                return
            }
            synchronized(stateLock) {
                if (!connectionGate.isCurrent(generation)) return
                writeChar = write
            }
            val notifyEnabled = runCatching { g.setCharacteristicNotification(notify, true) }.getOrDefault(false)
            val cccd = notify.getDescriptor(CCCD_UUID)
            if (!notifyEnabled || cccd == null) {
                signal?.takeIf { !it.isCompleted }?.complete(false)
                return
            }
            val writeAccepted = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(cccd)
                }
            }.getOrDefault(false)
            if (!writeAccepted) {
                signal?.takeIf { !it.isCompleted }?.complete(false)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            val ok = status == BluetoothGatt.GATT_SUCCESS
            val signal: CompletableDeferred<Boolean>?
            synchronized(stateLock) {
                if (!connectionGate.isCurrent(generation)) return
                signal = notifySignal
                if (ok && descriptor.uuid == CCCD_UUID && writeChar != null) ready = true
                else if (!ok) ready = false
            }
            if (ok && descriptor.uuid != CCCD_UUID) return
            signal?.takeIf { !it.isCompleted }?.complete(ok)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            val signal: CompletableDeferred<Boolean>?
            synchronized(stateLock) {
                if (!connectionGate.isCurrent(generation) || characteristic.uuid != WRITE_UUID) return
                signal = writeSignal
            }
            signal?.takeIf { !it.isCompleted }?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == NOTIFY_UUID) dispatchBytes(value, generation)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val bytes = characteristic.value ?: return
            if (characteristic.uuid == NOTIFY_UUID) dispatchBytes(bytes, generation)
        }
    }

    private fun dispatchBytes(bytes: ByteArray, generation: Long) {
        if (!connectionGate.isCurrent(generation)) return
        val frames = mutableListOf<ByteArray>()
        synchronized(rxBuf) {
            rxBuf.write(bytes)
            val all = rxBuf.toByteArray()
            var start = 0
            for (i in all.indices) {
                if ((all[i].toInt() and 0xFF) == QzxyBleFrame.WIRE_END) {
                    frames += all.copyOfRange(start, i + 1)
                    start = i + 1
                }
            }
            rxBuf.reset()
            if (start < all.size) rxBuf.write(all, start, all.size - start)
        }
        frames.forEach { raw ->
            val parsed = QzxyBleFrame.parseWire(raw) ?: return@forEach
            val cmd = QzxyBleFrame.cmdOf(parsed)
            val payload = QzxyBleFrame.payloadOf(parsed) ?: ByteArray(0)
            synchronized(stateLock) {
                if (connectionGate.isCurrent(generation)) replyGate.offer(cmd, payload)
            }
        }
    }
}
