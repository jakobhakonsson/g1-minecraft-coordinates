package app.g1coordinates

import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import app.g1coordinates.core.G1Protocol
import app.g1coordinates.core.Grid
import app.g1coordinates.core.Offset
import app.g1coordinates.core.Point
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.UUID

/** From a measurement by the phone to the text on simulated glasses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [FakeDevice::class, FakeGatt::class])
class WalkServiceTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val grid = Grid(Point(52.3702, 4.8952))
    private var service = Robolectric.buildService(WalkService::class.java, WalkService.intent(app, WalkService.ACTION_START))

    @After fun reset() { service.destroy(); Locator.reset(); Places.forget(); Ui.state.value = UiState() }

    /** Lets app time pass while the threads of the connection do their work. */
    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            if (System.nanoTime() > end) throw AssertionError("$what\n${Fake.log}\n${Report.text()}")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(20)
        }
    }

    private fun texts() = Fake.log.filter { it.startsWith("R text") }.map { it.removePrefix("R text").replace(Regex("\\s+"), " ").trim() }
    private fun shows(text: String) = waitFor("'$text' was not shown") { texts().lastOrNull() == text }

    private fun measure(at: Offset, speed: Float, course: Float) {
        val point = grid.point(at)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        shadowOf(app.getSystemService(LocationManager::class.java)).simulateLocation(Location(LocationManager.FUSED_PROVIDER).apply {
            latitude = point.latitude; longitude = point.longitude; accuracy = 4f; this.speed = speed; bearing = course
            bearingAccuracyDegrees = 5f; elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun event(code: Int) {
        val gatt = Fake.gatts.last { it.second.side == "R" }.second
        gatt.callback.onCharacteristicChanged(
            gatt.self, BluetoothGattCharacteristic(UUID.fromString(G1Protocol.NOTIFY), 16, 1), byteArrayOf(0xF5.toByte(), code.toByte()),
        )
    }

    @Test fun `looking up shows both lines and looking down clears them`() {
        shadowOf(app).grantPermissions(BLUETOOTH_SCAN, BLUETOOTH_CONNECT, ACCESS_FINE_LOCATION)
        shadowOf(app.getSystemService(LocationManager::class.java)).setProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        Fake.log.clear(); Fake.gatts.clear()
        val manager = app.getSystemService(BluetoothManager::class.java)
        shadowOf(manager.adapter).setEnabled(true)
        val devices = listOf("L", "R").mapIndexed { i, side ->
            manager.adapter.getRemoteDevice("00:11:22:33:44:0${i + 1}").also {
                shadowOf(it).setName("Even G1_45_${side}_92333")
                shadowOf(it).setBondState(BluetoothDevice.BOND_BONDED)
                shadowOf(manager).addDevice(BluetoothProfile.GATT, BluetoothProfile.STATE_CONNECTED, it)
            }
        }
        shadowOf(manager.adapter).setBondedDevices(devices.toSet())
        val places = Places.get(app)
        places.setOrigin(grid.origin)
        places.toggle(places.add("Café", grid.point(Offset(340.0, 95.0))).id)

        service.create().startCommand(0, 1)
        shows("Looking for GPS") // The greeting after connecting.
        repeat(3) { measure(Offset(120.0, -80.0), 1.4f, 45f) }
        waitFor("the greeting stayed") { texts().last() == "" }

        event(2)
        shows("x 120 y -80 NE x 340 y 95 Café")
        measure(Offset(140.0, -60.0), 1.4f, 45f)
        waitFor("did not follow") { texts().last().let { it.startsWith("x 1") && "x 120" !in it } }
        event(3)
        shows("")
        Settings(app).alwaysShow = true
        waitFor("always show did nothing") { "Café" in texts().last() }
    }
}
