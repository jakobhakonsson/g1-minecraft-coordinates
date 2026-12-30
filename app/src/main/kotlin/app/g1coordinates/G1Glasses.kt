package app.g1coordinates

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.PowerManager
import app.g1coordinates.core.G1Protocol
import app.g1coordinates.core.G1Protocol.Side
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Bluetooth link to both arms of the G1. Finds them, reconnects when they drop out, and shows
 * whatever was last passed to [show]. Text that is replaced before it could be sent is skipped.
 *
 * One thread connects, one step after another, each with a time limit. A second thread sends,
 * because every packet waits for the glasses to confirm it.
 */
@SuppressLint("MissingPermission")
class G1Glasses(
    private val context: Context,
    private val settings: Settings,
    private val onHead: (up: Boolean) -> Unit = {},
    private val onStatus: (text: String, link: Link) -> Unit,
) {
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter = manager.adapter
    private val lock = Object()
    private val left = Arm(Side.LEFT)
    private val right = Arm(Side.RIGHT)
    private val arms = listOf(left, right)

    private var wanted: String? = null
    private var shown: String? = null
    @Volatile private var closing = false
    private var sequence = 0
    private var lastStatus: Pair<String, Link>? = null
    /** Attempts to find and connect both arms since they last worked. */
    @Volatile private var failedRounds = 0
    private var hurry = false
    private var currentPair: String? = null
    private var connectedBefore = false

    private val linker = Thread(::linkLoop, "glasses-link").apply { start() }
    private val sender = Thread(::sendLoop, "glasses-send").apply { start() }

    fun show(text: String) = synchronized(lock) {
        wanted = text
        lock.notifyAll()
    }

    /** Starts over, after it had failed. */
    fun retry() {
        failedRounds = 0
        status("Glasses: trying again")
        synchronized(lock) {
            hurry = true
            lock.notifyAll()
        }
    }

    /** Waits before the next attempt, unless someone asks for it. */
    private fun pause(ms: Long) = synchronized(lock) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!hurry && !closing) {
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) break
            lock.wait(left)
        }
        hurry = false
    }

    /** Leaves the text screen and disconnects. May take a few seconds; don't call on the main thread. */
    fun close() {
        synchronized(lock) {
            closing = true
            lock.notifyAll()
        }
        sender.join(4_000)
        linker.interrupt()
        linker.join(4_000)
        arms.forEach { it.disconnect() }
    }

    private fun bothReady() = left.ready && right.ready

    // Connecting

    private fun linkLoop() {
        try {
            while (!closing) {
                if (bothReady()) {
                    failedRounds = 0
                    synchronized(lock) { while (!closing && bothReady()) lock.wait(1_000) }
                    if (!closing) Thread.sleep(1_000)
                    continue
                }
                if (adapter?.isEnabled != true) {
                    status(BLUETOOTH_OFF, Link.FAILED)
                    pause(2_000)
                    continue
                }
                if (failedRounds == 0) status("Glasses: searching")
                val devices = locate(failedRounds)
                if (devices == null) {
                    failedRounds++
                    status("Glasses: not found nearby")
                } else {
                    // The left side first and alone: Android handles overlapping attempts badly.
                    for (arm in arms) if (!arm.ready && !closing) {
                        val ok = arm.connect(devices.byArm.getValue(arm.side), if (devices.nearby) LINK_MS else GUESS_MS)
                        if (!ok && !devices.nearby) break
                    }
                    if (bothReady()) {
                        settings.lastPair = devices.pair
                        connectedBefore = true
                    } else {
                        failedRounds++
                    }
                    armStatus()
                }
                if (!bothReady()) pause((2_000L * failedRounds).coerceIn(1_000, 10_000))
            }
        } catch (_: InterruptedException) {
            // Closing.
        }
    }

    /**
     * Looks for both arms of one pair. An advertisement proves that they are nearby, so that comes
     * first. Glasses that already have a link to the phone don't advertise, and are looked up.
     */
    private fun locate(round: Int): Found? {
        // Never mix the arms of two pairs.
        val chosen = currentPair.takeIf { left.ready || right.ready } ?: settings.pair
        val linked = pairs(manager.getConnectedDevices(BluetoothProfile.GATT).map { it to it.name })
        val seen = ConcurrentHashMap<String, Pair<BluetoothDevice, String?>>()
        fun complete(pairs: Map<String, Map<Side, BluetoothDevice>>) =
            pairs.any { (pair, sides) -> sides.size == 2 && (chosen == null || pair == chosen) }
        val paired = pairs(adapter.bondedDevices.map { it to it.name })
        // Android hides scan results while the screen is off, unless the scan is for known addresses.
        val awake = context.getSystemService(PowerManager::class.java).isInteractive
        val only = if (awake) emptyList() else paired.values.flatMap { it.values }
        if (!complete(linked)) scan(only) { device, name ->
            seen[device.address] = device to name
            complete(pairs(seen.values))
        }
        val nearby = pairs(seen.values)
        Report.add("linked ${describe(linked)}, nearby ${describe(nearby)}, paired ${describe(paired)}")

        val all = (linked.keys + nearby.keys + paired.keys).associateWith { pair ->
            paired[pair].orEmpty() + linked[pair].orEmpty() + nearby[pair].orEmpty()
        }.filterValues { it.size == 2 }.filterKeys { chosen == null || it == chosen }
        val present = all.keys.filter { it in linked || it in nearby }
        val pair = when {
            present.isNotEmpty() -> present.find { it == settings.lastPair } ?: present.first()
            // Lost during this walk. They may be close without being seen, as in a pocket.
            connectedBefore && settings.lastPair in all.keys -> settings.lastPair!!
            // No sign of any. The phone also remembers glasses that are long gone, so take turns, and
            // look again in between.
            all.isEmpty() || round % 2 == 0 -> return null
            else -> all.keys.toList()[round / 2 % all.size]
        }
        Report.add("trying pair $pair${if (present.isEmpty()) ", not seen nearby" else ""}")
        currentPair = pair
        return Found(pair, all.getValue(pair), present.isNotEmpty())
    }

    private class Found(val pair: String, val byArm: Map<Side, BluetoothDevice>, val nearby: Boolean)

    private fun pairs(devices: Collection<Pair<BluetoothDevice, String?>>): Map<String, Map<Side, BluetoothDevice>> =
        devices.mapNotNull { (device, name) -> G1Protocol.parseName(name)?.let { it to device } }
            .groupBy { it.first.pair }
            .mapValues { (_, found) -> found.associate { it.first.side to it.second } }

    private fun describe(pairs: Map<String, Map<Side, BluetoothDevice>>) =
        pairs.entries.joinToString(prefix = "[", postfix = "]") { "${it.key}:${it.value.keys.joinToString("+")}" }

    /** Scans until [found] is content or time runs out. */
    private fun scan(only: List<BluetoothDevice>, found: (BluetoothDevice, String?) -> Boolean) {
        val scanner = adapter.bluetoothLeScanner ?: return
        val finished = LinkedBlockingQueue<Boolean>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name
                if (G1Protocol.parseName(name) != null && found(result.device, name)) finished.offer(true)
            }

            override fun onScanFailed(errorCode: Int) {
                Report.add("scan failed: $errorCode")
                finished.offer(false)
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val filters = only.map { ScanFilter.Builder().setDeviceAddress(it.address).build() }
        scanner.startScan(filters.ifEmpty { null }, settings, callback)
        try {
            finished.poll(SCAN_MS, TimeUnit.MILLISECONDS)
        } finally {
            if (adapter.isEnabled) scanner.stopScan(callback)
        }
    }

    private fun armStatus() = status(
        if (bothReady()) "Glasses: connected" else "Glasses: left ${left.step}, right ${right.step}",
    )

    private fun linkNow() = when {
        bothReady() -> Link.CONNECTED
        // The first attempt often fails for no lasting reason.
        failedRounds >= 2 -> Link.FAILED
        else -> Link.CONNECTING
    }

    private fun status(text: String, link: Link = linkNow()) {
        if (text to link == lastStatus) return
        lastStatus = text to link
        onStatus(text, link)
    }

    // Sending

    private fun sendLoop() {
        var nextHeartbeat = 0L
        while (true) {
            val text = synchronized(lock) {
                while (!closing && (wanted == shown || !bothReady())) {
                    val now = System.nanoTime() / 1_000_000
                    if (bothReady() && now >= nextHeartbeat) break
                    lock.wait(if (bothReady()) (nextHeartbeat - now).coerceAtLeast(1) else 1_000)
                }
                if (closing) null else wanted.takeIf { it != shown }
            }
            if (closing) {
                if (bothReady()) sendToBoth(listOf(G1Protocol.EXIT))
                return
            }
            if (text != null) {
                val started = System.nanoTime()
                val ok = sendToBoth(G1Protocol.text(text, sequence++))
                val took = (System.nanoTime() - started) / 1_000_000
                if (ok) synchronized(lock) { shown = text }
                if (!ok) Report.add("text not confirmed after $took ms")
                else if (took > SLOW_MS) Report.add("glasses took $took ms to confirm text")
                Thread.sleep(if (ok) UPDATE_GAP_MS else 1_000)
            }
            val now = System.nanoTime() / 1_000_000
            if (now >= nextHeartbeat && bothReady()) {
                nextHeartbeat = now + HEARTBEAT_MS
                if (!sendToBoth(listOf(G1Protocol.heartbeat(sequence++)))) Report.add("heartbeat not confirmed")
            }
        }
    }

    /** Even Realities asks for the left side first, then the right after the left has confirmed. */
    private fun sendToBoth(packets: List<ByteArray>): Boolean {
        val leftOk = left.send(packets)
        val rightOk = right.send(packets)
        return leftOk && rightOk
    }

    private enum class Event { LINKED, DROPPED, SERVICES, NOTIFYING, PACKET_SIZE }

    private inner class Arm(val side: Side) : BluetoothGattCallback() {
        @Volatile var ready = false
            private set
        @Volatile var step = "waiting"
            private set
        @Volatile private var gatt: BluetoothGatt? = null
        @Volatile private var write: BluetoothGattCharacteristic? = null
        private val events = LinkedBlockingQueue<Pair<Event, Int>>()
        private val replies = LinkedBlockingQueue<ByteArray>()
        private var unanswered = 0

        /**
         * Runs every step in the order that Even's own app code uses. Blocks until it is done or
         * a step fails or takes too long.
         */
        fun connect(device: BluetoothDevice, linkMs: Long): Boolean {
            disconnect()
            events.clear()
            Report.add("$side starts, bond ${device.bondState}, type ${device.type}")
            val problem = try {
                run(device, linkMs)
            } catch (e: SecurityException) {
                "not allowed: ${e.message}"
            }
            if (problem == null) {
                go("ready")
                return true
            }
            Report.add("$side failed at '$step': $problem")
            disconnect()
            step = "not reachable"
            return false
        }

        /** Returns what went wrong, or null. */
        private fun run(device: BluetoothDevice, linkMs: Long): String? {
            if (device.bondState != BluetoothDevice.BOND_BONDED) {
                go("pairing")
                device.createBond()
                // Not fatal: carry on and let the glasses decide.
                if (!waitForBond(device)) Report.add("$side pairing not finished, bond ${device.bondState}")
            }

            go("linking")
            val g = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE) ?: return "no connection object"
            gatt = g
            await(Event.LINKED, linkMs)?.let { return it }

            go("reading")
            if (!g.discoverServices()) return "service discovery refused"
            await(Event.SERVICES, STEP_MS)?.let { return it }
            val service = g.getService(UUID.fromString(G1Protocol.SERVICE))
                ?: return "text service missing among ${g.services.size}"
            val notify = service.getCharacteristic(UUID.fromString(G1Protocol.NOTIFY)) ?: return "no reply channel"
            write = service.getCharacteristic(UUID.fromString(G1Protocol.WRITE)) ?: return "no text channel"

            go("subscribing")
            Thread.sleep(SETTLE_MS)
            subscribe(g, notify)?.let { first ->
                Report.add("$side subscribing: $first, bond ${device.bondState}")
                // Usually the phone and glasses still being busy with pairing.
                if (gatt == null || first == DROPPED) return first
                waitForBond(device)
                subscribe(g, notify)?.let { return it }
            }

            go("setting up")
            if (!g.requestMtu(G1Protocol.MTU)) Report.add("$side packet size request refused")
            // Some phones never answer this one, and may already use large packets.
            else await(Event.PACKET_SIZE, PACKET_SIZE_MS)?.let {
                if (it == DROPPED) return it
                Report.add("$side packet size: $it")
            }
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            unanswered = 0
            if (!writeOut(G1Protocol.INIT)) return "first message not accepted"
            ready = true
            synchronized(lock) {
                shown = null
                lock.notifyAll()
            }
            return null
        }

        private fun subscribe(g: BluetoothGatt, notify: BluetoothGattCharacteristic): String? {
            if (!g.setCharacteristicNotification(notify, true)) return "notifications refused by phone"
            val config = notify.getDescriptor(UUID.fromString(G1Protocol.NOTIFY_CONFIG)) ?: return "no reply switch"
            var result = BluetoothStatusCodes.ERROR_UNKNOWN
            for (attempt in 1..10) {
                result = g.writeDescriptor(config, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                if (result == BluetoothStatusCodes.SUCCESS) return await(Event.NOTIFYING, STEP_MS)
                Thread.sleep(200)
            }
            return "subscribing refused by phone ($result)"
        }

        private fun waitForBond(device: BluetoothDevice): Boolean {
            val deadline = System.nanoTime() + BOND_MS * 1_000_000
            var started = false
            while (System.nanoTime() < deadline) {
                when (device.bondState) {
                    BluetoothDevice.BOND_BONDED -> return true
                    BluetoothDevice.BOND_BONDING -> started = true
                    else -> if (started) return false // Declined or failed.
                }
                Thread.sleep(250)
            }
            return false
        }

        /** Returns null once [event] has arrived with success. */
        private fun await(event: Event, timeoutMs: Long): String? {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (true) {
                val (got, status) = events.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) ?: return "no answer"
                if (got == Event.DROPPED) {
                    Report.add("$side dropped, status $status")
                    return DROPPED
                }
                if (got == event) return if (status == BluetoothGatt.GATT_SUCCESS) null else "status $status"
            }
        }

        private fun go(next: String) {
            step = next
            Report.add("$side $next")
            armStatus()
        }

        fun disconnect() {
            ready = false
            step = "waiting"
            val old = gatt
            gatt = null
            write = null
            old?.disconnect()
            old?.close()
        }

        private fun lost(reason: String) {
            if (!ready) return
            Report.add("$side lost: $reason")
            ready = false
            step = "lost"
            armStatus()
            synchronized(lock) { lock.notifyAll() }
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                events.offer(Event.LINKED to status)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                events.offer(Event.DROPPED to status)
                if (g === gatt) lost("status $status")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { events.offer(Event.SERVICES to status) }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            events.offer(Event.NOTIFYING to status)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            Report.add("$side packet size $mtu")
            events.offer(Event.PACKET_SIZE to status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (value.isEmpty()) return
            if (value[0] != G1Protocol.EVENT) {
                replies.offer(value)
                return
            }
            Report.add("$side event ${value.drop(1).take(3).joinToString(" ") { "%02x".format(it) }}")
            // Both arms may report the same movement. MentraOS listens to the right one.
            if (side == Side.RIGHT) G1Protocol.headUp(value)?.let(onHead)
        }

        /** Called on the sending thread. */
        fun send(packets: List<ByteArray>): Boolean = packets.all(::sendOne)

        private fun sendOne(packet: ByteArray): Boolean {
            replies.clear()
            if (!ready || !writeOut(packet)) return false
            val deadline = System.nanoTime() + REPLY_MS * 1_000_000
            while (true) {
                val reply = replies.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) ?: break
                if (reply[0] == packet[0]) {
                    unanswered = 0
                    if (!G1Protocol.isSuccess(reply)) Report.add("$side refused ${packet[0]}: ${reply.take(4)}")
                    return G1Protocol.isSuccess(reply)
                }
            }
            Report.add("$side did not answer ${packet[0]}")
            if (++unanswered >= MAX_UNANSWERED) lost("no answers")
            return false
        }

        private fun writeOut(packet: ByteArray): Boolean {
            repeat(10) {
                val g = gatt ?: return false
                val target = write ?: return false
                val result = g.writeCharacteristic(target, packet, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                if (result == BluetoothStatusCodes.SUCCESS) return true
                Thread.sleep(20) // The previous write is still going out.
            }
            return false
        }
    }

    companion object {
        const val BLUETOOTH_OFF = "Glasses: turn on Bluetooth"
        private const val DROPPED = "the link dropped"
        private const val SCAN_MS = 10_000L
        private const val BOND_MS = 30_000L
        private const val LINK_MS = 32_000L // Android itself gives up after 30 seconds.
        private const val GUESS_MS = 8_000L
        private const val STEP_MS = 10_000L
        private const val PACKET_SIZE_MS = 3_000L
        private const val SETTLE_MS = 500L
        private const val HEARTBEAT_MS = 8_000L
        private const val UPDATE_GAP_MS = 200L
        private const val SLOW_MS = 700L
        private const val REPLY_MS = 1_000L
        private const val MAX_UNANSWERED = 5
    }
}
