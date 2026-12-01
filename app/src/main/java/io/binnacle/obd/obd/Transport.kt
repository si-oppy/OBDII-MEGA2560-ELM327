package io.binnacle.obd.obd

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import kotlinx.coroutines.*
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Byte pipe to an ELM327-compatible adapter. */
abstract class Transport {
    protected val rx = LinkedBlockingQueue<ByteArray>()
    abstract val label: String
    abstract suspend fun open()
    abstract fun write(data: ByteArray)
    abstract fun close()

    fun clearInput() = rx.clear()

    /** Read until the ELM '>' prompt or timeout. */
    suspend fun readUntilPrompt(timeoutMs: Long): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw ElmTimeout(sb.toString())
            val chunk = rx.poll(minOf(left, 50L), TimeUnit.MILLISECONDS) ?: continue
            for (b in chunk) {
                val ch = (b.toInt() and 0xFF).toChar()
                if (ch == '>') return@withContext sb.toString()
                if (ch != '\u0000') sb.append(ch)
            }
        }
        @Suppress("UNREACHABLE_CODE") sb.toString()
    }

    protected fun pumpStream(input: InputStream, scope: CoroutineScope) = scope.launch(Dispatchers.IO) {
        val buf = ByteArray(1024)
        try {
            while (isActive) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) rx.put(buf.copyOf(n))
            }
        } catch (_: Exception) { }
        disconnected = true
    }

    @Volatile var disconnected = false
        protected set
}

class ElmTimeout(val partial: String) : Exception("Adapter timeout")

/** Classic Bluetooth SPP adapters (most ELM327 clones, OBDLink LX/MX, Veepeak). */
@SuppressLint("MissingPermission")
class BtClassicTransport(private val ctx: Context, private val address: String) : Transport() {
    private val spp = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private var socket: BluetoothSocket? = null
    private var out: OutputStream? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override val label = "Bluetooth $address"

    override suspend fun open() = withContext(Dispatchers.IO) {
        val mgr = ctx.getSystemService(BluetoothManager::class.java)
        val adapter = mgr?.adapter ?: error("Bluetooth not available")
        if (!adapter.isEnabled) error("Bluetooth is off")
        adapter.cancelDiscovery()
        val dev = adapter.getRemoteDevice(address)
        var lastErr: Exception? = null
        var connectedSocket: BluetoothSocket? = null
        val attempts: List<() -> BluetoothSocket> = listOf(
            { dev.createRfcommSocketToServiceRecord(spp) },
            { dev.createInsecureRfcommSocketToServiceRecord(spp) },
            {
                @Suppress("DiscouragedPrivateApi")
                val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                m.invoke(dev, 1) as BluetoothSocket
            },
            {
                @Suppress("DiscouragedPrivateApi")
                val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                m.invoke(dev, 2) as BluetoothSocket
            }
        )
        for (make in attempts) {
            var s: BluetoothSocket? = null
            try {
                s = make()
                s.connect()
                connectedSocket = s
                break
            } catch (e: Exception) {
                lastErr = e
                runCatching { s?.close() }
            }
        }
        val s = connectedSocket ?: throw IllegalStateException("Bluetooth connect failed ($address): ${lastErr?.message ?: "device unreachable"}")
        socket = s
        out = s.outputStream
        pumpStream(s.inputStream, scope)
        Unit
    }

    override fun write(data: ByteArray) { out?.write(data); out?.flush() }
    override fun close() { scope.cancel(); runCatching { socket?.close() } }
}

/** WiFi adapters (default 192.168.0.10:35000). */
class WifiTransport(private val host: String, private val port: Int) : Transport() {
    private var socket: Socket? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override val label = "WiFi $host:$port"
    override suspend fun open() = withContext(Dispatchers.IO) {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, port), 6000)
        socket = s
        pumpStream(s.getInputStream(), scope)
        Unit
    }
    override fun write(data: ByteArray) { socket?.getOutputStream()?.apply { write(data); flush() } }
    override fun close() { scope.cancel(); runCatching { socket?.close() } }
}

/** Bluetooth LE adapters (Vgate iCar Pro BLE, OBDLink CX, Veepeak BLE, generic FFE0/FFF0). */
@SuppressLint("MissingPermission")
class BleTransport(private val ctx: Context, private val address: String) : Transport() {
    override val label = "BLE $address"
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val ready = CompletableDeferred<Unit>()
    private val writeLock = Object()
    @Volatile private var writePending = false
    @Volatile private var discovered = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val knownServices = listOf("fff0", "ffe0", "18f0", "e7810a71-73ae-499d-8c15-faa9aef0c3f2", "6e400001-b5a3-f393-e0a9-e50e24dcca9e")
    private val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private fun triggerDiscover(g: BluetoothGatt) {
        if (!discovered) {
            discovered = true
            g.discoverServices()
        }
    }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                // Request larger MTU, but fall back to discoverServices() if MTU callback never fires
                val requested = runCatching { g.requestMtu(185) }.getOrDefault(false)
                if (!requested) {
                    triggerDiscover(g)
                } else {
                    scope.launch {
                        delay(1500)
                        if (!discovered && !disconnected) triggerDiscover(g)
                    }
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                disconnected = true
                if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException("BLE disconnected (status $status)"))
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { triggerDiscover(g) }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException("BLE service discovery failed (status $status)"))
                return
            }
            val services = g.services.filter { s ->
                val u = s.uuid.toString().lowercase()
                !(u.startsWith("00001800") || u.startsWith("00001801") || u.startsWith("0000180a"))
            }.sortedBy { s ->
                val u = s.uuid.toString().lowercase()
                val i = knownServices.indexOfFirst { k -> if (k.length == 4) u.startsWith("0000$k") else u == k }
                if (i < 0) 99 else i
            }
            for (s in services) {
                val notify = s.characteristics.firstOrNull { it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 }
                val write = s.characteristics.firstOrNull { it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0 }
                if (notify != null && write != null) {
                    writeChar = write
                    g.setCharacteristicNotification(notify, true)
                    notify.getDescriptor(cccd)?.let { d ->
                        val v = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v) else {
                            @Suppress("DEPRECATION") d.value = v
                            @Suppress("DEPRECATION") g.writeDescriptor(d)
                        }
                    } ?: ready.complete(Unit)
                    return
                }
            }
            if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException("No ELM327 serial service found on BLE device"))
        }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (!ready.isCompleted) ready.complete(Unit)
        }
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") c.value?.let { rx.put(it.copyOf()) }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { rx.put(value.copyOf()) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            synchronized(writeLock) { writePending = false; writeLock.notifyAll() }
        }
    }

    override suspend fun open() {
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: error("Bluetooth not available")
        if (!adapter.isEnabled) error("Bluetooth is off")
        val dev = adapter.getRemoteDevice(address)
        gatt = dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
        withTimeout(15000) { ready.await() }
    }

    override fun write(data: ByteArray) {
        val g = gatt ?: return
        val c = writeChar ?: return
        val noResp = c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
        val type = if (noResp) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        data.toList().chunked(20).forEach { part ->
            val bytes = part.toByteArray()
            synchronized(writeLock) {
                writePending = true
                if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, bytes, type) else {
                    @Suppress("DEPRECATION") c.writeType = type
                    @Suppress("DEPRECATION") c.value = bytes
                    @Suppress("DEPRECATION") g.writeCharacteristic(c)
                }
                val until = System.currentTimeMillis() + 500
                while (writePending && System.currentTimeMillis() < until) writeLock.wait(50)
            }
        }
    }

    override fun close() { scope.cancel(); runCatching { gatt?.disconnect(); gatt?.close() } }
}
