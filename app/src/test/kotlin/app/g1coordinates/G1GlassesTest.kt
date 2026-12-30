package app.g1coordinates

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanResult
import android.content.Context
import app.g1coordinates.core.G1Protocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** How the simulated glasses misbehave. */
internal object Fake {
    val log = CopyOnWriteArrayList<String>()
    @Volatile var answersPacketSize = true
    @Volatile var subscribeStatuses = ArrayDeque<Int>()
    @Volatile var linkStatuses = ArrayDeque<Int>()
    val gatts = CopyOnWriteArrayList<Pair<BluetoothDevice, FakeGatt>>()
    val phone = Executors.newSingleThreadScheduledExecutor()
    fun later(block: () -> Unit) { phone.schedule(block, 5, TimeUnit.MILLISECONDS) }
}

@Implements(BluetoothDevice::class)
class FakeDevice : org.robolectric.shadows.ShadowBluetoothDevice() {
    @org.robolectric.annotation.RealObject lateinit var self: BluetoothDevice

    @Implementation
    override fun connectGatt(context: Context?, auto: Boolean, callback: BluetoothGattCallback, transport: Int): BluetoothGatt {
        val gatt = Shadow.newInstanceOf(BluetoothGatt::class.java)
        val fake = Shadow.extract<FakeGatt>(gatt)
        fake.callback = callback
        fake.side = if ("_L_" in self.name) "L" else "R"
        Fake.gatts += self to fake
        val status = synchronized(Fake) { Fake.linkStatuses.removeFirstOrNull() ?: 0 }
        Fake.log += "${fake.side} link"
        Fake.later {
            callback.onConnectionStateChange(gatt, status, if (status == 0) BluetoothProfile.STATE_CONNECTED else BluetoothProfile.STATE_DISCONNECTED)
        }
        return gatt
    }
}

@Implements(BluetoothGatt::class)
class FakeGatt {
    @org.robolectric.annotation.RealObject lateinit var self: BluetoothGatt
    lateinit var callback: BluetoothGattCallback
    var side = ""
    private val service = BluetoothGattService(UUID.fromString(G1Protocol.SERVICE), 0).apply {
        addCharacteristic(BluetoothGattCharacteristic(UUID.fromString(G1Protocol.WRITE), 4, 16))
        addCharacteristic(BluetoothGattCharacteristic(UUID.fromString(G1Protocol.NOTIFY), 16, 1).apply {
            addDescriptor(BluetoothGattDescriptor(UUID.fromString(G1Protocol.NOTIFY_CONFIG), 16))
        })
    }

    @Implementation fun discoverServices(): Boolean { Fake.log += "$side services"; Fake.later { callback.onServicesDiscovered(self, 0) }; return true }
    @Implementation fun getServices() = listOf(service)
    @Implementation fun getService(id: UUID) = service.takeIf { it.uuid == id }
    @Implementation fun setCharacteristicNotification(c: BluetoothGattCharacteristic, on: Boolean) = true
    @Implementation fun requestConnectionPriority(p: Int) = true
    @Implementation fun disconnect() {}
    @Implementation fun close() { Fake.log += "$side close" }

    @Implementation fun requestMtu(size: Int): Boolean {
        Fake.log += "$side size"
        if (Fake.answersPacketSize) Fake.later { callback.onMtuChanged(self, size, 0) }
        return true
    }

    @Implementation fun writeDescriptor(d: BluetoothGattDescriptor, value: ByteArray): Int {
        Fake.log += "$side subscribe"
        val status = synchronized(Fake) { Fake.subscribeStatuses.removeFirstOrNull() ?: 0 }
        Fake.later { callback.onDescriptorWrite(self, d, status) }
        return 0
    }

    @Implementation fun writeCharacteristic(c: BluetoothGattCharacteristic, value: ByteArray, type: Int): Int {
        if (value[0] == G1Protocol.TEXT) Fake.log += "$side text ${value.drop(9).toByteArray().decodeToString().trim()}"
        Fake.later { callback.onCharacteristicChanged(self, c, byteArrayOf(value[0], 0xC9.toByte())) }
        return 0
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [FakeDevice::class, FakeGatt::class])
class G1GlassesTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val statuses = CopyOnWriteArrayList<String>()
    private val links = CopyOnWriteArrayList<Link>()
    private val heads = CopyOnWriteArrayList<Boolean>()
    private lateinit var glasses: G1Glasses

    @Before fun setUp() {
        shadowOf(app).grantPermissions(BLUETOOTH_SCAN, BLUETOOTH_CONNECT)
        Fake.log.clear(); Fake.gatts.clear(); Fake.answersPacketSize = true
        Fake.subscribeStatuses = ArrayDeque(); Fake.linkStatuses = ArrayDeque()
        shadowOf(adapter).setEnabled(true)
    }

    /** As when the official app holds them. They don't advertise then. */
    private fun link(devices: List<BluetoothDevice>) {
        val manager = app.getSystemService(BluetoothManager::class.java)
        devices.forEach { shadowOf(manager).addDevice(BluetoothProfile.GATT, BluetoothProfile.STATE_CONNECTED, it) }
    }

    private fun onePair() {
        val devices = pair("45", 1)
        shadowOf(adapter).setBondedDevices(devices.toSet())
        link(devices)
    }

    private val adapter get() = app.getSystemService(BluetoothManager::class.java).adapter

    private fun pair(number: String, address: Int) = listOf("L", "R").mapIndexed { i, side ->
        adapter.getRemoteDevice("00:11:22:33:44:0${address + i}").also {
            shadowOf(it).setName("Even G1_${number}_${side}_92333")
            shadowOf(it).setBondState(BluetoothDevice.BOND_BONDED)
        }
    }

    /** The phone remembers pairs 58 and 55; 58 is long gone. */
    private fun twoPairs(linked: Boolean): List<BluetoothDevice> {
        val old = pair("58", 3)
        val current = pair("55", 5)
        shadowOf(adapter).setBondedDevices((old + current).toSet())
        if (linked) link(current)
        return current
    }

    @Test fun `an old pair in the phone's list is passed over for the linked one`() {
        val current = twoPairs(linked = true)
        open(); glasses.show("Hello"); shows("Hello")
        assertEquals(current, Fake.gatts.map { it.first })
        assertEquals("55", Settings(app).lastPair)
    }

    @Test fun `an old pair in the phone's list is passed over for the advertising one`() {
        val current = twoPairs(linked = false)
        open(); glasses.show("Hello")
        val scanner = shadowOf(adapter.bluetoothLeScanner)
        waitFor("no scan") { scanner.scanCallbacks.isNotEmpty() }
        val callback = scanner.scanCallbacks.first()
        current.forEach { callback.onScanResult(1, ScanResult(it, 0, 0, 0, 0, 0, -50, 0, null, 0)) }
        shows("Hello")
        assertEquals(current, Fake.gatts.map { it.first })
    }

    @After fun tearDown() = glasses.close()

    private fun open() { glasses = G1Glasses(app, Settings(app), { heads += it }) { text, link -> statuses += text; links += link } }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            if (System.nanoTime() > end) throw AssertionError("$what\n${statuses.joinToString("\n")}\n${Fake.log}\n${Report.text()}")
            Thread.sleep(20)
        }
    }

    private fun shows(text: String) = waitFor("'$text' was not shown") { listOf("L", "R").all { "$it text $text" in Fake.log } }

    @Test fun `connects left then right in order and shows text`() {
        onePair(); open(); glasses.show("Hello"); shows("Hello")
        assertEquals(
            listOf("L link", "L services", "L subscribe", "L size", "R link", "R services", "R subscribe", "R size"),
            Fake.log.filterNot { "text" in it },
        )
        assertEquals("Glasses: connected", statuses.last())
        assertEquals(listOf(Link.CONNECTING, Link.CONNECTED), links.distinct())
    }

    @Test fun `a phone that never confirms the packet size does not get stuck`() {
        Fake.answersPacketSize = false
        onePair(); open(); glasses.show("Hello"); shows("Hello")
    }

    @Test fun `subscribing is tried again when pairing gets in the way`() {
        Fake.subscribeStatuses = ArrayDeque(listOf(5))
        onePair(); open(); glasses.show("Hello"); shows("Hello")
    }

    @Test fun `a failed link is tried again and the steps are shown`() {
        Fake.linkStatuses = ArrayDeque(listOf(133))
        onePair(); open(); glasses.show("Hello"); shows("Hello")
        assertTrue(statuses.any { "left not reachable, right ready" in it })
        assertTrue("LEFT dropped, status 133" in Report.text())
    }

    @Test fun `two failed attempts count as failed, and trying again starts over`() {
        Fake.linkStatuses = ArrayDeque(List(4) { 133 })
        onePair(); open(); glasses.show("Hello")
        waitFor("never failed") { links.lastOrNull() == Link.FAILED }
        glasses.retry()
        waitFor("did not start over") { Link.CONNECTING in links.drop(links.indexOf(Link.FAILED)) }
        shows("Hello")
        assertEquals(Link.CONNECTED, links.last())
    }

    @Test fun `the text comes back after the glasses drop out`() {
        onePair(); open(); glasses.show("Hello"); shows("Hello")
        Fake.log.clear()
        val (_, gatt) = Fake.gatts.first()
        gatt.callback.onConnectionStateChange(gatt.self, 8, BluetoothProfile.STATE_DISCONNECTED)
        shows("Hello")
        assertTrue("L link" in Fake.log && "R link" !in Fake.log)
    }

    @Test fun `looking up and down is reported by the right side, and does not count as a reply`() {
        onePair(); open(); glasses.show("Hello"); shows("Hello")
        val (left, right) = Fake.gatts.map { it.second }
        fun event(gatt: FakeGatt, vararg bytes: Int) = gatt.callback.onCharacteristicChanged(
            gatt.self, BluetoothGattCharacteristic(UUID.fromString(G1Protocol.NOTIFY), 16, 1), ByteArray(bytes.size) { bytes[it].toByte() },
        )
        event(right, 0xF5, 2); event(left, 0xF5, 2); event(right, 0xF5, 1); event(right, 0xF5, 3)
        assertEquals(listOf(true, false), heads)
        glasses.show("Next"); shows("Next")
    }

    @Test fun `glasses are found again with the screen off, when a scan shows nothing`() {
        val current = twoPairs(linked = false)
        open(); glasses.show("Hello")
        val scanner = shadowOf(adapter.bluetoothLeScanner)
        waitFor("no scan") { scanner.scanCallbacks.isNotEmpty() }
        val callback = scanner.scanCallbacks.first()
        current.forEach { callback.onScanResult(1, ScanResult(it, 0, 0, 0, 0, 0, -50, 0, null, 0)) }
        shows("Hello")
        shadowOf(app.getSystemService(android.os.PowerManager::class.java)).turnScreenOn(false)
        Fake.log.clear()
        Fake.gatts.toList().forEach { (_, gatt) -> gatt.callback.onConnectionStateChange(gatt.self, 8, BluetoothProfile.STATE_DISCONNECTED) }
        shows("Hello")
        assertEquals(current.toSet(), Fake.gatts.map { it.first }.toSet())
    }
}
