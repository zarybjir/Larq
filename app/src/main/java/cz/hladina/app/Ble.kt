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
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Spojení s láhví. Čte, přihlašuje odběr oznámení a posílá jen povolené zprávy (viz [ask]):
 * dotazy na data, nastavení připomínek a nočního klidu, hodiny, úsporný režim a spuštění čištění. Služby pro nahrání firmwaru úplně vynechává.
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
    private var started = false

    /** Reklamní pakety z posledního hledání podle adresy. Do záznamu jdou jen pakety vybrané láhve. */
    private val adverts = HashMap<String, LinkedHashMap<String, JSONObject>>()
    /** Kolikrát po sobě selhalo čtení charakteristiky. Po třech pokusech se do odpojení přeskakuje. */
    private val failures = HashMap<BluetoothGattCharacteristic, Int>()

    private class Op(val name: String, val run: () -> Boolean)
    private val queue = ArrayDeque<Op>()
    private var current: Op? = null

    private fun ev(type: String, vararg pairs: Pair<String, Any?>) =
        emit(JSONObject().put("t", type).apply { pairs.forEach { put(it.first, it.second) } })

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val hex = r.scanRecord?.bytes?.hex() ?: ""
            val seen = adverts.getOrPut(r.device.address) { LinkedHashMap() }
            if (hex !in seen && seen.size < 100) seen[hex] = JSONObject().put("t", "adv").put("ts", System.currentTimeMillis())
                .put("name", r.scanRecord?.deviceName ?: r.device.name ?: "").put("rssi", r.rssi).put("hex", hex)
            if (isLarq(r)) found(r)
        }
        override fun onScanFailed(errorCode: Int) { main.post { scanning = false; ev("scan", "on" to false, "error" to "Hledání selhalo (kód $errorCode).") } }
    }
    private fun nameOf(r: ScanResult) = r.scanRecord?.deviceName ?: r.device.name ?: ""
    /** Jen láhve: cizí zařízení (televize, pračka) by po připojení mohlo chtít PIN. */
    private fun isLarq(r: ScanResult) = nameOf(r).startsWith("LARQ", true) || r.scanRecord?.getManufacturerSpecificData(MAKER)?.contentEquals(CAP) == true
    private fun found(r: ScanResult) = ev("found", "addr" to r.device.address, "name" to nameOf(r).ifEmpty { "LARQ" }, "rssi" to r.rssi)
    /** Hledání vybrané láhve podle názvu. Adresu může láhev změnit, stejně ji hledá i aplikace LARQ. */
    private var seeker: ScanCallback? = null
    private var reseek: Runnable? = null
    private fun stopSeek() { reseek?.let(main::removeCallbacks); reseek = null; seeker?.let { s -> runCatching { adapter?.bluetoothLeScanner?.stopScan(s) } }; seeker = null }

    /**
     * Čeká bez časového limitu, až se láhev ozve, a připojí ji. Zároveň čeká na poslední známou adresu:
     * láhev připojená k aplikaci LARQ ve stejném telefonu se neohlašuje a hledání ji nevidí.
     */
    fun waitFor(address: String, name: String) {
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
            ?: return ev("state", "s" to "off", "stop" to true, "error" to "Bluetooth je vypnutý.")
        connect(address, true, true)
        seek(scanner, address, name)
    }

    private fun seek(scanner: BluetoothLeScanner, address: String, name: String) {
        stopSeek()
        val known = name.startsWith("LARQ_", true)
        val others = HashSet<String>()
        val s = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) { main.post {
                if (seeker !== this || !isLarq(r)) return@post
                val heard = nameOf(r)
                // Bez uloženého názvu stačí jakákoli láhev LARQ, jiná než vybraná se jen nabídne v seznamu.
                if (r.device.address != address && known && !heard.equals(name, true)) {
                    if (others.add(r.device.address + heard)) { ev("err", "op" to "seek", "error" to if (heard.isEmpty()) "láhev bez názvu" else "láhev s jiným názvem"); found(r) }
                    return@post
                }
                stopSeek()
                ev("addr", "addr" to r.device.address, "changed" to (r.device.address != address), "name" to heard)
                open(r.device, false)
            } }
            // Android hledání odmítne, třeba když se spouští moc často. Bez opakování by se čekalo marně.
            override fun onScanFailed(errorCode: Int) { main.post {
                if (seeker !== this) return@post
                ev("err", "op" to "seek", "error" to "kód $errorCode")
                ev("say", "text" to "Telefon hledání odmítl (kód $errorCode). Za půl minuty se zopakuje.")
                again(scanner, address, name, RETRY)
            } }
        }
        seeker = s
        ev("seek")
        // Se zhasnutou obrazovkou Android bez filtru nehledá. Otevřená aplikace hledá bez něj, stejně jako seznam láhví:
        // stalo se, že seznam láhev našel a hledání s filtrem podle názvu ne.
        runCatching {
            scanner.startScan(if (MainActivity.shown()) null else filters(name), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), s)
        }.onFailure { ev("err", "op" to "seek", "error" to "${it.message}") }
        again(scanner, address, name, RENEW)
    }
    private fun again(scanner: BluetoothLeScanner, address: String, name: String, delay: Long) {
        reseek?.let(main::removeCallbacks)
        reseek = Runnable { seek(scanner, address, name) }.also { main.postDelayed(it, delay) }
    }

    private val scanEnd = Runnable { stopScan() }

    fun startScan() {
        if (scanning) return
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
            ?: return ev("scan", "on" to false, "error" to "Bluetooth je vypnutý.")
        scanning = true
        adverts.clear()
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

    val connected get() = gatt != null
    /** Spojení je navázané a láhev odpovídá. */
    val online get() = ready

    /** wait = čekat bez časového limitu, až se láhev ozve. direct = bez předchozího hledání, telefon tedy nezná typ adresy. Nordic používá náhodnou stálou, ta začíná bity 11. */
    fun connect(address: String, direct: Boolean = false, wait: Boolean = false) {
        stopScan()
        close()
        val device = runCatching {
            if (direct && Build.VERSION.SDK_INT >= 33 && address.first() in "CDEF") adapter?.getRemoteLeDevice(address, BluetoothDevice.ADDRESS_TYPE_RANDOM)
            else adapter?.getRemoteDevice(address)
        }.getOrNull()
            ?: return ev("state", "s" to "off", "error" to "Láhev se nepodařilo otevřít.")
        ev("state", "s" to "connecting")
        adverts[address]?.values?.forEach(emit)
        adverts.clear()
        open(device, wait)
    }

    private fun open(device: BluetoothDevice, wait: Boolean) {
        gatt?.let { it.disconnect(); it.close() }
        gatt = device.connectGatt(ctx, wait, callback, BluetoothDevice.TRANSPORT_LE)
    }

    fun close() {
        stopSeek()
        main.removeCallbacks(poll)
        main.removeCallbacks(timeout)
        queue.clear()
        failures.clear()
        current = null
        ready = false
        started = false
        gatt?.let { it.disconnect(); it.close() }
        gatt = null
    }

    fun disconnect() { close(); ev("state", "s" to "off") }

    // Bluetooth zvládá jednu operaci naráz, další čekají ve frontě.
    private fun add(name: String, run: () -> Boolean) { queue.add(Op(name, run)); pump() }
    private val timeout = Runnable { ev("err", "op" to current?.name, "error" to "bez odpovědi"); done() }
    private fun pump() {
        while (current == null) {
            val op = queue.removeFirstOrNull() ?: return
            current = op
            if (op.run()) main.postDelayed(timeout, 5_000)
            else { current = null; if (op.name != READY) ev("err", "op" to op.name, "error" to "odmítnuto telefonem") }
        }
    }
    private fun done() { main.removeCallbacks(timeout); current = null; pump() }

    /** Pošle zprávu, pokud je na seznamu [ALLOWED]. Žádné jiné nastavení ani povel neprojde. */
    fun ask(hex: String) {
        val g = gatt ?: return
        val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (!ready || !isAllowed(bytes)) return ev("err", "op" to "ask", "error" to "dotaz neodeslán")
        val c = g.getService(SERVICE)?.getCharacteristic(REQUEST) ?: return ev("err", "op" to "ask", "error" to "láhev nemá datovou službu")
        ev("ask", "hex" to hex)
        add("ask") {
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            c.value = bytes
            g.writeCharacteristic(c)
        }
    }

    /** Opakované čtení vlastních charakteristik láhve. */
    private val poll = object : Runnable {
        override fun run() {
            val g = gatt ?: return
            if (ready && queue.isEmpty() && current == null) {
                g.services.filter { !isStandard(it.uuid) && !isFirmware(it.uuid) }
                    .flatMap { it.characteristics }.filter { it.canRead() && (failures[it] ?: 0) < 3 }
                    .forEach { c -> add("read ${c.uuid}") { g.readCharacteristic(c) } }
            }
            main.postDelayed(this, 2_000)
        }
    }

    private fun BluetoothGattCharacteristic.canRead() = properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
    private fun BluetoothGattCharacteristic.canNotify() = properties and
        (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0

    private fun setup(g: BluetoothGatt) {
        // Služby se mohou ohlásit dvakrát, když láhev současně používá aplikace LARQ.
        if (started) return
        started = true
        // Bez datové služby to není láhev. Odpojit dřív, než čtení vyvolá párování.
        if (g.getService(SERVICE) == null) {
            close()
            return ev("state", "s" to "off", "other" to true, "error" to "Vybrané zařízení není láhev LARQ.")
        }
        val list = JSONArray()
        for (s in g.services) {
            val chars = JSONArray()
            for (c in s.characteristics) chars.put(JSONObject().put("uuid", c.uuid.toString()).put("props", c.properties)
                .put("desc", JSONArray(c.descriptors.map { it.uuid.toString() })))
            list.put(JSONObject().put("uuid", s.uuid.toString()).put("firmware", isFirmware(s.uuid)).put("chars", chars))
        }
        ev("services", "list" to list)
        for (s in g.services) {
            if (isFirmware(s.uuid)) continue
            for (c in s.characteristics) {
                if (c.canRead()) add("read ${c.uuid}") { g.readCharacteristic(c) }
                c.getDescriptor(LABEL)?.let { d -> add("desc ${c.uuid}") { g.readDescriptor(d) } }
                val d = c.getDescriptor(CCCD)
                if (c.canNotify() && d != null) add("notify ${c.uuid}") {
                    g.setCharacteristicNotification(c, true)
                    d.value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    g.writeDescriptor(d)
                }
            }
        }
        add(READY) { ready = true; ev("state", "s" to "on", "bond" to g.device.bondState); false }
        main.postDelayed(poll, 2_000)
    }

    private fun value(c: BluetoothGattCharacteristic, bytes: ByteArray?, push: Boolean) {
        val hex = bytes?.hex() ?: return
        ev("value", "uuid" to c.uuid.toString(), "srv" to c.service?.uuid?.toString(), "hex" to hex, "push" to push, "ts" to System.currentTimeMillis())
    }

    private val callback = object : BluetoothGattCallback() {
        private fun on(g: BluetoothGatt, block: () -> Unit) = main.post { if (g === gatt) block() }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            on(g) {
                if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    stopSeek()
                    if (!g.requestMtu(247)) g.discoverServices()
                } else if (seeker == null) { // jinak selhala jen stará adresa, hledání běží dál
                    close()
                    ev("state", "s" to "off", "error" to if (status == 0) "" else "Spojení se přerušilo (kód $status).")
                }
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { on(g) { ev("mtu", "mtu" to mtu, "status" to status); if (g.services.isEmpty()) g.discoverServices() } }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            on(g) {
                if (status == BluetoothGatt.GATT_SUCCESS) setup(g)
                else { close(); ev("state", "s" to "off", "error" to "Služby láhve se nepodařilo načíst (kód $status).") }
            }
        }
        // Android 13 a novější volá varianty s hodnotou v parametru, starší verze ty bez ní.
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = read(g, c, c.value?.copyOf(), status)
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) = read(g, c, value, status)
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) = changed(g, c, c.value?.copyOf())
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = changed(g, c, value)
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            on(g) { if (status != BluetoothGatt.GATT_SUCCESS) ev("err", "op" to "ask", "status" to status); done() }
        }
        override fun onDescriptorRead(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = label(g, d, d.value?.copyOf(), status)
        override fun onDescriptorRead(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int, value: ByteArray) = label(g, d, value, status)
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            on(g) { ev("notify", "uuid" to d.characteristic.uuid.toString(), "status" to status); done() }
        }

        private fun read(g: BluetoothGatt, c: BluetoothGattCharacteristic, bytes: ByteArray?, status: Int) {
            on(g) {
                if (status == BluetoothGatt.GATT_SUCCESS) { failures.remove(c); value(c, bytes, false) }
                else { failures[c] = (failures[c] ?: 0) + 1; ev("err", "op" to "read ${c.uuid}", "status" to status) }
                done()
            }
        }
        private fun changed(g: BluetoothGatt, c: BluetoothGattCharacteristic, bytes: ByteArray?) { on(g) { value(c, bytes, true) } }
        private fun label(g: BluetoothGatt, d: BluetoothGattDescriptor, bytes: ByteArray?, status: Int) {
            on(g) { ev("desc", "uuid" to d.characteristic.uuid.toString(), "status" to status, "text" to bytes?.toString(Charsets.UTF_8)); done() }
        }
    }

    companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        /** Textový popis charakteristiky, pokud ho výrobce vyplnil. */
        private val LABEL: UUID = UUID.fromString("00002901-0000-1000-8000-00805f9b34fb")
        private val SERVICE: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        private val REQUEST: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        private val ALLOWED = listOf("GetCapTofLog", "GetCapTofState", "GetCapTimeSettings",
            "GetCapHydroReminderSettings", "SetCapHydroReminderSettings", "GetCapDoNotDisturbSettings", "SetCapDoNotDisturbSettings",
            "GetCapUiState", "SetCapTimeSettings", "SetCapPowerSavingMode", "SetCapUvActivate")
            .map { "type.googleapis.com/Request$it" }

        /** CapBleRequest: 0d + 4 bajty čísla, 12 + délka, 0a + délka názvu, název. Název musí být přesně jeden z povolených. */
        fun isAllowed(b: ByteArray): Boolean {
            if (b.size < 9 || b[0].toInt() != 0x0d || b[5].toInt() != 0x12 || b[6].toInt() != b.size - 7 || b[7].toInt() != 0x0a) return false
            val end = 9 + b[8]
            return end in 9..b.size && String(b, 9, end - 9, Charsets.US_ASCII) in ALLOWED
        }
        /** Údaj výrobce v reklamním paketu láhve. */
        private const val MAKER = 0x59
        private val CAP = "CAP".toByteArray()
        /** Láhev podle názvu nebo údaje výrobce, stačí jedno. */
        fun filters(name: String): List<ScanFilter> = listOfNotNull(if (name.startsWith("LARQ_", true)) ScanFilter.Builder().setDeviceName(name).build() else null,
            ScanFilter.Builder().setManufacturerData(MAKER, CAP).build())
        private const val READY = "ready"
        /** Opakování odmítnutého hledání. Android povoluje pět spuštění za 30 sekund. */
        private const val RETRY = 35_000L
        /** Obnova dlouhého hledání, Android ho po čase utlumí. */
        private const val RENEW = 240_000L
        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
        private const val SIG = "-0000-1000-8000-00805f9b34fb"

        /** Obecné služby Bluetooth (název, výrobce, baterie): stačí přečíst jednou. */
        fun isStandard(u: UUID) = u.toString().let { it.startsWith("000018") && it.endsWith(SIG) }

        /** Známé služby pro nahrání firmwaru (Nordic DFU, MCUmgr, Silicon Labs, TI, Espressif). */
        fun isFirmware(u: UUID) = u.toString().let { s ->
            listOf("0000fe59", "00001530-1212", "8e400001", "8d53dc1d", "1d14d6ee", "f000ffc0", "00008018").any { s.startsWith(it) }
        }
    }
}
