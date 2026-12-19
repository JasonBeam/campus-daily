package com.beamjason.xiaorichang.ble

import android.Manifest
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
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.beamjason.xiaorichang.core.AmmeterFrameDecoder
import com.beamjason.xiaorichang.core.AmmeterProtocol
import com.beamjason.xiaorichang.core.AmmeterReading
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

interface AmmeterTransport {
    suspend fun scanAmmeters(expectedName: String? = null, hintAddress: String? = null): List<BleCandidate>
    suspend fun readMeter(address: String): AmmeterReading
    fun disconnect()
}

class BleAmmeterTransport(private val context: Context) : AmmeterTransport {
    private val adapter: BluetoothAdapter
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: error("此设备不支持蓝牙")

    @Volatile private var generation = 0L
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var writeCharacteristic: BluetoothGattCharacteristic? = null
    @Volatile private var notifyCharacteristics: List<BluetoothGattCharacteristic> = emptyList()
    @Volatile private var pendingNotifyIndex = 0
    @Volatile private var pending: PendingExchange? = null
    private var decoder = AmmeterFrameDecoder()

    private data class PendingExchange(
        val ack: CompletableDeferred<Unit> = CompletableDeferred(),
        val frame: CompletableDeferred<ByteArray> = CompletableDeferred()
    )

    private data class RankedCandidate(val candidate: BleCandidate, val priority: Int)

    @SuppressLint("MissingPermission")
    override suspend fun scanAmmeters(expectedName: String?, hintAddress: String?): List<BleCandidate> =
        withContext(Dispatchers.Main) {
            permissions(scan = true)
            check(adapter.isEnabled) { "请先打开手机蓝牙" }
            if (Build.VERSION.SDK_INT < 31) {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                check(
                    lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                        lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
                ) { "此安卓版本扫描蓝牙电表需要开启定位服务" }
            }
            val scanner = adapter.bluetoothLeScanner ?: error("BLE 扫描器不可用")
            val normalizedHint = normalizeBluetoothAddress(hintAddress)
            val cleanExpected = expectedName?.trim()?.takeIf(String::isNotEmpty)
            val found = ConcurrentHashMap<String, RankedCandidate>()
            val done = CompletableDeferred<Unit>()

            val callback = object : ScanCallback() {
                private fun collect(result: ScanResult) {
                    val address = result.device.address ?: return
                    val advertised = result.scanRecord?.deviceName?.trim().orEmpty()
                    val cached = runCatching { result.device.name?.trim().orEmpty() }.getOrDefault("")
                    val label = advertised.ifBlank { cached }
                    val hasFee9 = result.scanRecord?.serviceUuids?.any {
                        it.uuid == AmmeterProtocol.SERVICE_UUID
                    } == true
                    val matchesName = cleanExpected != null && (
                        advertised.equals(cleanExpected, ignoreCase = true) ||
                            cached.equals(cleanExpected, ignoreCase = true)
                        )
                    val sameBuildingNumeric = cleanExpected != null &&
                        cleanExpected.length >= 4 &&
                        Regex("^[0-9]{4,7}$").matches(label) &&
                        label.startsWith(cleanExpected.take(2))
                    val matchesHint = normalizedHint != null &&
                        normalizeBluetoothAddress(address) == normalizedHint

                    if (!matchesHint && !matchesName && !hasFee9 && !sameBuildingNumeric) return

                    val rank = when {
                        matchesHint -> 0
                        matchesName -> 1
                        hasFee9 && Regex("^[0-9A-Za-z_-]{3,16}$").matches(label) -> 2
                        hasFee9 -> 3
                        else -> 4
                    }
                    val displayName = label.ifBlank { cleanExpected ?: "蓝牙电表" }
                    val previous = found[address]
                    val candidate = BleCandidate(address, displayName, result.rssi)
                    found[address] = if (previous != null) {
                        RankedCandidate(
                            candidate = if (previous.candidate.name == "蓝牙电表" && displayName != "蓝牙电表") {
                                candidate
                            } else {
                                candidate.copy(name = previous.candidate.name.ifBlank { displayName })
                            },
                            priority = minOf(previous.priority, rank)
                        )
                    } else {
                        RankedCandidate(candidate, rank)
                    }
                }

                override fun onScanResult(callbackType: Int, result: ScanResult) = collect(result)
                override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::collect)
                override fun onScanFailed(errorCode: Int) {
                    done.completeExceptionally(IllegalStateException("蓝牙电表扫描失败 ($errorCode)"))
                }
            }

            scanner.startScan(
                null,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                callback
            )
            try {
                withTimeoutOrNull(5_000) { done.await() }
                found.values
                    .sortedWith(compareBy<RankedCandidate> { it.priority }.thenByDescending { it.candidate.rssi })
                    .map { it.candidate }
            } finally {
                runCatching { scanner.stopScan(callback) }
            }
        }

    @SuppressLint("MissingPermission")
    override suspend fun readMeter(address: String): AmmeterReading {
        permissions(scan = false)
        check(adapter.isEnabled) { "请先打开手机蓝牙" }
        val normalized = normalizeBluetoothAddress(address)
            ?: error("无效蓝牙地址: $address")
        require(BluetoothAdapter.checkBluetoothAddress(normalized)) { "无效蓝牙地址: $normalized" }

        disconnect()
        val device = adapter.getRemoteDevice(normalized)
        val token = synchronized(this) { ++generation }
        val connected = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<Unit>()

        val gattCallback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) =
                synchronized(this@BleAmmeterTransport) {
                    if (token != generation) return@synchronized
                    if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                        val lost = IllegalStateException("电表蓝牙连接已断开")
                        connected.completeExceptionally(lost)
                        ready.completeExceptionally(lost)
                        pending?.let {
                            it.ack.completeExceptionally(lost)
                            it.frame.completeExceptionally(lost)
                        }
                        return@synchronized
                    }
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        connected.complete(Unit)
                        try {
                            permissions(scan = false)
                            check(g.discoverServices()) { "无法读取电表服务" }
                        } catch (e: Exception) {
                            ready.completeExceptionally(e)
                        }
                    }
                }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) =
                synchronized(this@BleAmmeterTransport) {
                    if (token != generation) return@synchronized
                    try {
                        permissions(scan = false)
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            ready.completeExceptionally(IllegalStateException("电表服务发现失败"))
                            return@synchronized
                        }
                        val service = g.getService(AmmeterProtocol.SERVICE_UUID)
                        val write = service?.getCharacteristic(AmmeterProtocol.WRITE_UUID)
                        val notifies = service?.characteristics?.filter {
                            it.uuid == AmmeterProtocol.NOTIFY_UUID ||
                                (it.uuid != AmmeterProtocol.WRITE_UUID &&
                                    (it.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0)
                        }.orEmpty().sortedByDescending { it.uuid == AmmeterProtocol.NOTIFY_UUID }
                        if (write == null || notifies.isEmpty()) {
                            ready.completeExceptionally(IllegalStateException("所选设备不是支持的电表 (缺少 FEE9 通道)"))
                            return@synchronized
                        }
                        writeCharacteristic = write
                        notifyCharacteristics = notifies
                        pendingNotifyIndex = 0
                        if (!enableNextNotify(g)) {
                            ready.completeExceptionally(IllegalStateException("开启电表通知失败"))
                        }
                    } catch (e: Exception) {
                        ready.completeExceptionally(e)
                    }
                }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
                synchronized(this@BleAmmeterTransport) {
                    if (token != generation) return@synchronized
                    if (d.uuid == AmmeterProtocol.CCCD_UUID) {
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            ready.completeExceptionally(IllegalStateException("电表通知订阅被拒绝 ($status)"))
                            return@synchronized
                        }
                        if (pendingNotifyIndex < notifyCharacteristics.size) {
                            if (!enableNextNotify(g)) {
                                ready.completeExceptionally(IllegalStateException("订阅电表扩展通知失败"))
                            }
                        } else {
                            ready.complete(Unit)
                        }
                    }
                }

            override fun onCharacteristicWrite(
                g: BluetoothGatt,
                c: BluetoothGattCharacteristic,
                status: Int
            ) = synchronized(this@BleAmmeterTransport) {
                if (token != generation) return@synchronized
                if (c.uuid == writeCharacteristic?.uuid) {
                    pending?.let {
                        if (status == BluetoothGatt.GATT_SUCCESS) it.ack.complete(Unit)
                        else it.ack.completeExceptionally(IllegalStateException("电表指令发送失败 ($status)"))
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) =
                synchronized(this@BleAmmeterTransport) {
                    if (token != generation) return@synchronized
                    @Suppress("DEPRECATION")
                    if (notifyCharacteristics.any { it.uuid == c.uuid }) onNotify(c.value ?: return@synchronized)
                }

            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                c: BluetoothGattCharacteristic,
                value: ByteArray
            ) = synchronized(this@BleAmmeterTransport) {
                if (token != generation) return@synchronized
                if (notifyCharacteristics.any { it.uuid == c.uuid }) onNotify(value)
            }
        }

        synchronized(this) {
            check(token == generation) { "电表连接已取消" }
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }

        try {
            withTimeoutOrNull(12_000) { connected.await() } ?: error("电表连接超时，请靠近宿舍电表重试")
            withTimeoutOrNull(8_000) { ready.await() } ?: error("电表服务初始化超时")
            delay(300)

            val seq1 = AmmeterProtocol.randomHex(2)
            val tx1 = AmmeterProtocol.buildGetDeviceInfoFrame(seq1)
            val rx1 = exchangeFrame(tx1, responseTimeoutMs = 8_000)
            val info = AmmeterProtocol.parseDeviceInfo(seq1, rx1)

            val txSeq = AmmeterProtocol.randomHex(2)
            val tx2 = AmmeterProtocol.buildQueryBalanceAndEleFrame(info.nextSeqHex, txSeq)
            val rx2 = exchangeFrame(tx2, responseTimeoutMs = 12_000)
            return AmmeterProtocol.parseBalanceAndElectricity(txSeq, rx2)
        } finally {
            disconnect()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun exchangeFrame(frame: ByteArray, responseTimeoutMs: Long): ByteArray {
        val frameDeferred = CompletableDeferred<ByteArray>()
        val (g, c) = synchronized(this) {
            val g = gatt ?: error("电表未连接")
            val c = writeCharacteristic ?: error("电表写特征值缺失")
            check(pending == null) { "上一次电表查询尚未结束" }
            decoder.reset()
            g to c
        }
        try {
            val writeType = if ((c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            val chunks = AmmeterProtocol.chunkWritePayloads(frame, 20)
            for (index in chunks.indices) {
                val chunkAck = CompletableDeferred<Unit>()
                synchronized(this) {
                    pending = PendingExchange(ack = chunkAck, frame = frameDeferred)
                }
                val chunk = chunks[index]
                val initiated = if (Build.VERSION.SDK_INT >= 33) {
                    g.writeCharacteristic(c, chunk, writeType) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    c.writeType = writeType
                    @Suppress("DEPRECATION")
                    c.value = chunk
                    @Suppress("DEPRECATION")
                    g.writeCharacteristic(c)
                }
                check(initiated) { "电表指令写入失败" }
                withTimeoutOrNull(4_000) { chunkAck.await() } ?: error("电表指令写入超时")
                if (index < chunks.lastIndex) {
                    delay(20)
                }
            }
            return withTimeoutOrNull(responseTimeoutMs) { frameDeferred.await() }
                ?: error("电表响应超时，请靠近宿舍电表重试")
        } finally {
            synchronized(this) {
                if (pending?.frame === frameDeferred) pending = null
            }
        }
    }

    private fun onNotify(bytes: ByteArray) {
        try {
            val frames = decoder.append(bytes)
            if (frames.isNotEmpty()) {
                pending?.frame?.complete(frames.first())
            }
        } catch (t: Throwable) {
            pending?.frame?.completeExceptionally(t)
        }
    }

    @Synchronized
    override fun disconnect() {
        generation++
        val g = gatt
        gatt = null
        writeCharacteristic = null
        notifyCharacteristics = emptyList()
        pendingNotifyIndex = 0
        val err = IllegalStateException("BLE disconnected")
        pending?.let {
            it.ack.completeExceptionally(err)
            it.frame.completeExceptionally(err)
        }
        pending = null
        decoder.reset()
        try { g?.disconnect() } catch (_: SecurityException) {}
        try { g?.close() } catch (_: SecurityException) {}
    }

    @SuppressLint("MissingPermission")
    private fun enableNextNotify(g: BluetoothGatt): Boolean {
        val char = notifyCharacteristics.getOrNull(pendingNotifyIndex) ?: return false
        pendingNotifyIndex++
        if (!g.setCharacteristicNotification(char, true)) return false
        val descriptor = char.getDescriptor(AmmeterProtocol.CCCD_UUID) ?: return false
        val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(descriptor, enable) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = enable
            @Suppress("DEPRECATION")
            g.writeDescriptor(descriptor)
        }
    }

    private fun permissions(scan: Boolean) {
        val needed = if (Build.VERSION.SDK_INT >= 31) {
            listOfNotNull(
                Manifest.permission.BLUETOOTH_CONNECT,
                if (scan) Manifest.permission.BLUETOOTH_SCAN else null
            )
        } else if (scan) {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
            emptyList()
        }
        check(needed.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
            if (Build.VERSION.SDK_INT >= 31) "蓝牙权限已关闭，请允许附近设备权限后重试"
            else "此安卓版本需要定位权限才能连接蓝牙电表"
        }
    }
}
