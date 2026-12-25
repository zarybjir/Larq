package cz.hladina.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Spojení s láhví. Pouze čte a přihlašuje odběr oznámení. Do vlastních charakteristik láhve
 * nic nezapisuje a služby pro nahrání firmwaru úplně vynechává.
 * Všechen stav se mění jen na hlavním vlákně.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class Ble(private val ctx: Context, private val emit: (JSONObject) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? get() = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private var gatt: BluetoothGatt? = null
    private var scanning = false
    private var ready = false

    private class Op(val run: () -> Boolean)
    private val queue = ArrayDeque<Op>()
    private var current: Op? = null

    private fun ev(type: String, vararg pairs: Pair<String, Any?>) =
        emit(JSONObject().put("t", type).apply { pairs.forEach { put(it.first, it.second) } })

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            ev("found", "addr" to r.device.address, "name" to (r.scanRecord?.deviceName ?: r.device.name ?: ""), "rssi" to r.rssi)
        }
        override fun onScanFailed(errorCode: Int) { main.post { scanning = false; ev("scan", "on" to false, "error" to "Hledání selhalo (kód $errorCode).") } }
    }
    private val scanEnd = Runnable { stopScan() }

    fun startScan() {
        if (scanning) return
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
            ?: return ev("scan", "on" to false, "error" to "Bluetooth je vypnutý.")
        scanning = true
        ev("scan", "on" to true)
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
        main.postDelayed(scanEnd, 25_000)
    }

    fun stopScan() {
        if (!scanning) return
        scanning = false
        main.removeCallbacks(scanEnd)
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        ev("scan", "on" to false)
    }

    fun connect(address: String) {
        stopScan()
        close()
        val device = runCatching { adapter?.getRemoteDevice(address) }.getOrNull()
            ?: return ev("state", "s" to "off", "error" to "Láhev se nepodařilo otevřít.")
        ev("state", "s" to "connecting")
        gatt = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    fun close() {
        main.removeCallbacks(poll)
        main.removeCallbacks(timeout)
        queue.clear()
        current = null
        ready = false
        gatt?.let { it.disconnect(); it.close() }
        gatt = null
    }

    fun disconnect() { close(); ev("state", "s" to "off") }

    // Bluetooth zvládá jednu operaci naráz, další čekají ve frontě.
    private fun add(run: () -> Boolean) { queue.add(Op(run)); pump() }
    private val timeout = Runnable { done() }
    private fun pump() {
        while (current == null) {
            val op = queue.removeFirstOrNull() ?: return
            current = op
            if (op.run()) main.postDelayed(timeout, 5_000) else current = null
        }
    }
    private fun done() { main.removeCallbacks(timeout); current = null; pump() }

    /** Opakované čtení vlastních charakteristik láhve. */
    private val poll = object : Runnable {
        override fun run() {
            val g = gatt ?: return
            if (ready && queue.isEmpty() && current == null) {
                g.services.filter { !isStandard(it.uuid) && !isFirmware(it.uuid) }
                    .flatMap { it.characteristics }.filter { it.canRead() }
                    .forEach { c -> add { g.readCharacteristic(c) } }
            }
            main.postDelayed(this, 2_000)
        }
    }

    private fun BluetoothGattCharacteristic.canRead() = properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
    private fun BluetoothGattCharacteristic.canNotify() = properties and
        (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0

    private fun setup(g: BluetoothGatt) {
        val list = JSONArray()
        for (s in g.services) {
            val chars = JSONArray()
            for (c in s.characteristics) chars.put(JSONObject().put("uuid", c.uuid.toString()).put("props", c.properties))
            list.put(JSONObject().put("uuid", s.uuid.toString()).put("firmware", isFirmware(s.uuid)).put("chars", chars))
        }
        ev("services", "list" to list)
        for (s in g.services) {
            if (isFirmware(s.uuid)) continue
            for (c in s.characteristics) {
                if (c.canRead()) add { g.readCharacteristic(c) }
                val d = c.getDescriptor(CCCD)
                if (c.canNotify() && d != null) add {
                    g.setCharacteristicNotification(c, true)
                    d.value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    g.writeDescriptor(d)
                }
            }
        }
        add { ready = true; ev("state", "s" to "on"); false }
        main.postDelayed(poll, 2_000)
    }

    private fun value(c: BluetoothGattCharacteristic, bytes: ByteArray?, push: Boolean) {
        val hex = bytes?.joinToString("") { "%02x".format(it) } ?: return
        ev("value", "uuid" to c.uuid.toString(), "hex" to hex, "push" to push, "ts" to System.currentTimeMillis())
    }

    private val callback = object : BluetoothGattCallback() {
        private fun on(g: BluetoothGatt, block: () -> Unit) = main.post { if (g === gatt) block() }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            on(g) {
                if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    if (!g.requestMtu(247)) g.discoverServices()
                } else {
                    close()
                    ev("state", "s" to "off", "error" to if (status == 0) "" else "Spojení se přerušilo (kód $status).")
                }
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { on(g) { if (g.services.isEmpty()) g.discoverServices() } }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            on(g) {
                if (status == BluetoothGatt.GATT_SUCCESS) setup(g)
                else { close(); ev("state", "s" to "off", "error" to "Služby láhve se nepodařilo načíst (kód $status).") }
            }
        }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            val bytes = c.value?.copyOf()
            on(g) { if (status == BluetoothGatt.GATT_SUCCESS) value(c, bytes, false); done() }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val bytes = c.value?.copyOf()
            on(g) { value(c, bytes, true) }
        }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { on(g) { done() } }
    }

    companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val SIG = "-0000-1000-8000-00805f9b34fb"

        /** Obecné služby Bluetooth (název, výrobce, baterie): stačí přečíst jednou. */
        fun isStandard(u: UUID) = u.toString().let { it.startsWith("000018") && it.endsWith(SIG) }

        /** Známé služby pro nahrání firmwaru (Nordic DFU, MCUmgr, Silicon Labs, TI, Espressif). */
        fun isFirmware(u: UUID) = u.toString().let { s ->
            listOf("0000fe59", "00001530-1212", "8e400001", "8d53dc1d", "1d14d6ee", "f000ffc0", "00008018").any { s.startsWith(it) }
        }
    }
}
