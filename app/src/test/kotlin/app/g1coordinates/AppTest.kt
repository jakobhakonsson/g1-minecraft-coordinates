package app.g1coordinates

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import app.g1coordinates.core.Grid
import app.g1coordinates.core.MapLinks
import app.g1coordinates.core.Offset
import app.g1coordinates.core.Point
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h914dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val home = Point(52.3702, 4.8952)
    private val grid = Grid(home)

    @Before fun setUp() {
        shadowOf(app).grantPermissions(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION, BLUETOOTH_SCAN, BLUETOOTH_CONNECT, POST_NOTIFICATIONS)
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER)) locations().setProviderEnabled(provider, true)
    }

    @After fun reset() {
        Ui.state.value = UiState()
        Locator.reset()
        Places.forget()
        Updates.state.value = Updates.State.Idle()
    }

    private fun locations() = shadowOf(app.getSystemService(LocationManager::class.java))
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun open() = Robolectric.buildActivity(MainActivity::class.java).setup().get().also { idle() }
    private fun Activity.text(id: Int) = findViewById<TextView>(id).text.toString()
    private fun Activity.compass() = findViewById<CompassView>(R.id.compass)
    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog
    private fun AlertDialog.press(button: Int) { getButton(button).performClick(); idle() }

    /** One measurement each second. */
    private fun measure(at: Offset, seconds: Int = 1, accuracy: Float = 5f, speed: Float = 0f, course: Float? = null) = repeat(seconds) {
        idle(1_000)
        val point = grid.point(at)
        locations().simulateLocation(Location(LocationManager.FUSED_PROVIDER).apply {
            latitude = point.latitude; longitude = point.longitude
            this.accuracy = accuracy; this.speed = speed
            course?.let { bearing = it; bearingAccuracyDegrees = 10f }
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
        idle()
    }

    private fun shot(view: View, name: String) {
        val folder = System.getenv("SHOT") ?: return
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun rows(activity: Activity): List<Pair<String, String>> {
        // The list works out what changed on another thread.
        repeat(10) { Thread.sleep(20); idle() }
        return shownRows(activity)
    }

    private fun shownRows(activity: Activity) = activity.findViewById<RecyclerView>(R.id.list).let { list ->
        (0 until list.childCount).map { i ->
            list.getChildAt(i).let { it.findViewById<TextView>(R.id.name).text.toString() to it.findViewById<TextView>(R.id.numbers).text.toString() }
        }
    }

    @Test fun `0,0 is set after ten seconds of standing still, and then x and y follow`() {
        val activity = open()
        assertEquals("x \u2013", activity.compass().x)
        activity.findViewById<View>(R.id.setOrigin).performClick()
        measure(Offset(0.0, 0.0), 3)
        assertFalse(dialog().getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
        measure(Offset(0.0, 0.0), 9)
        shot(dialog().window!!.decorView, "dialog")
        dialog().press(AlertDialog.BUTTON_POSITIVE)
        assertEquals("x 0" to "y 0", activity.compass().x to activity.compass().y)
        repeat(30) { measure(Offset(-it * 1.4, it * 1.4), 1, speed = 2f, course = 315f) }
        val (x, y) = activity.compass().let { it.x.drop(2).toInt() to it.y.drop(2).toInt() }
        assertTrue("$x $y", x in -42..-36 && y in 36..42)
        assertEquals("NW", Locator.state.value.heading)
        // The dot points back.
        assertEquals(135f, activity.compass().target!!, 3f)

        // Replacing it asks first.
        activity.findViewById<View>(R.id.setOrigin).performClick()
        dialog().press(AlertDialog.BUTTON_NEGATIVE)
        assertEquals(0.0, grid.offset(Places.get(app).map.origin!!).length, 0.1)
    }

    @Test fun `everything is still there after a restart`() {
        val places = Places.get(app)
        places.setOrigin(home)
        val cafe = places.add("Café", grid.point(Offset(340.0, 95.0)))
        places.toggle(cafe.id)
        val before = places.map
        Places.forget()
        assertEquals(before, Places.get(app).map)
        assertEquals("Café", Places.get(app).map.destination!!.name)
        Places.get(app).remove(cafe.id)
        assertNull(Places.get(app).map.selected)
    }

    @Test fun `a tapped place goes to the glasses, and a second tap clears it`() {
        val places = Places.get(app)
        places.setOrigin(home)
        places.add("Far", grid.point(Offset(900.0, 0.0)))
        places.add("Café", grid.point(Offset(340.0, 95.0)))
        val activity = open()
        measure(Offset(120.0, -80.0), 3)
        assertEquals(listOf("Start (0,0)" to "x 0   y 0", "Café" to "x 340   y 95", "Far" to "x 900   y 0"), rows(activity))
        val list = activity.findViewById<RecyclerView>(R.id.list)
        list.getChildAt(2).performClick(); idle()
        assertEquals("Far", rows(activity)[1].first)
        assertEquals("x 120 y -80|x 900 y 0 Far", hud())
        list.getChildAt(1).performClick(); idle(); rows(activity)
        assertEquals("x 120 y -80", hud())
        list.getChildAt(0).performClick(); idle(); rows(activity)
        assertEquals("x 120 y -80|x 0 y 0 Start", hud())
        list.getChildAt(0).performClick(); idle(); rows(activity)

        list.getChildAt(1).performClick(); idle()
        activity.compass().turn = 32f
        activity.compass().setText("x 120", "y -80", "facing NE")
        Ui.update { it.copy(glasses = Link.CONNECTED, running = true) }
        activity.compass().setText("x 120", "y -80", "facing NE")
        idle()
        activity.compass().setText("x 120", "y -80", "facing NE")
        shot(activity.window.decorView, "main")
        assertCentred(activity)
    }

    @Test @Config(qualifiers = "w360dp-h640dp-night-xhdpi") fun `a small dark screen with a failure still fits`() {
        Places.get(app).setOrigin(home)
        val activity = open()
        measure(Offset(-12345.0, 80.0), 2)
        Ui.update { it.copy(glasses = Link.FAILED, glassesHelp = "Could not reach your glasses. Take them out of the case and switch Bluetooth off and on.") }
        idle()
        shot(activity.window.decorView, "small")
        assertCentred(activity)
        val help = activity.findViewById<View>(R.id.details)
        assertTrue(help.isShown && help.getGlobalVisibleRect(android.graphics.Rect()))
        help.performClick(); idle()
        dialog().press(AlertDialog.BUTTON_POSITIVE)
        assertTrue(app.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.contains("location starts"))
    }

    private fun assertCentred(activity: Activity) {
        val compass = activity.compass()
        val at = IntArray(2).also(compass::getLocationInWindow)
        val screen = activity.window.decorView
        assertEquals(screen.width / 2f, at[0] + compass.width / 2f, 2f)
        assertEquals(screen.height / 2f, at[1] + compass.height / 2f, 2f)
    }

    private fun hud() = hudText(Locator.state.value, Places.get(app).map).replace(Regex(" +"), " ").replace("\n", "|")

    @Test fun `the glasses say so when there is no trustworthy position`() {
        val activity = open()
        assertEquals("Looking for GPS", hud())
        measure(Offset(0.0, 0.0), 1, accuracy = 80f)
        assertEquals("GPS is weak, about 80 m off", hud())
        assertTrue(activity.text(R.id.status).contains("80 m"))
        measure(Offset(0.0, 0.0), 2)
        assertEquals("Set 0,0 on your phone", hud())
        Places.get(app).setOrigin(home)
        assertEquals("x 0 y 0", hud())
        idle(12_000)
        assertEquals("Looking for GPS", hud())
    }

    // Adding places

    private fun share(text: String) = Robolectric.buildActivity(
        AddPlaceActivity::class.java, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
    ).setup().get().also { idle() }

    @Test fun `a shared place with coordinates only needs a tap on Save`() {
        Places.get(app).setOrigin(home)
        val activity = share("Café de Jaren\nhttps://www.google.com/maps/place/X/@52.3,4.8,17z/data=!3d52.3677!4d4.8953")
        assertEquals("Café de Jaren", activity.text(R.id.name))
        assertEquals("52.367700, 4.895300", activity.text(R.id.location))
        assertTrue(activity.text(R.id.status), activity.text(R.id.status).startsWith("Found, at x 7  y -278"))
        shot(activity.window.decorView, "add")
        activity.findViewById<Button>(R.id.save).performClick()
        assertEquals("Café de Jaren", Places.get(app).map.places.single().name)
        assertTrue(activity.isFinishing)
    }

    @Test fun `typed coordinates and bad input`() {
        val activity = share("nothing useful")
        assertTrue(activity.text(R.id.status).startsWith("There is no place"))
        val save = activity.findViewById<Button>(R.id.save)
        assertFalse(save.isEnabled)
        activity.findViewById<EditText>(R.id.location).setText("https://example.com/x")
        assertTrue(activity.text(R.id.status).contains("not from Google Maps"))
        activity.findViewById<EditText>(R.id.location).setText("52.37, 4.89")
        activity.findViewById<EditText>(R.id.name).setText("")
        assertFalse(save.isEnabled)
        activity.findViewById<EditText>(R.id.name).setText("Dam")
        assertTrue(save.isEnabled)
    }

    @Test fun `where I am now can be saved`() {
        val activity = Robolectric.buildActivity(AddPlaceActivity::class.java).setup().get()
        activity.findViewById<View>(R.id.here).performClick()
        idle()
        measure(Offset(10.0, 20.0), 12)
        activity.findViewById<EditText>(R.id.name).setText("Bench")
        assertEquals("Accurate to about 5 m.", activity.text(R.id.status))
        activity.findViewById<Button>(R.id.save).performClick()
        assertEquals(0.0, (grid.offset(Places.get(app).map.places.single().point) - Offset(10.0, 20.0)).length, 0.2)
    }

    @Test fun `short links are followed, past the cookie question, to the coordinates`() {
        val steps = mapOf(
            "https://maps.app.goo.gl/x" to "https://consent.google.com/m?continue=https%3A%2F%2Fwww.google.com%2Fmaps%2Fplace%2FDam%2Fdata%3D!3d52.373!4d4.8926&gl=NL",
        )
        val found = PlaceFinder({ _, _ -> error("not needed") }, steps::get).find(MapLinks.read("Dam\nhttps://maps.app.goo.gl/x"))
        assertEquals(PlaceFinder.Result("Dam", Point(52.373, 4.8926)), found)
    }

    @Test fun `with only an address it is looked up and marked as a guess, and strange redirects are not followed`() {
        val asked = mutableListOf<String>()
        val steps = mapOf(
            "https://maps.app.goo.gl/x" to "https://www.google.com/maps/place/Dam,+Amsterdam/data=!4m2!3m1!1s0x47c609c3db87e4bb:0x2",
            "https://maps.app.goo.gl/evil" to "https://evil.example/!3d1.5!4d1.5",
        )
        val finder = PlaceFinder({ text, _ -> asked += text; home }, steps::get)
        assertEquals(PlaceFinder.Result("Dam", home, guessed = true), finder.find(MapLinks.read("https://maps.app.goo.gl/x")))
        assertEquals(listOf("Dam, Amsterdam"), asked)
        assertNull(finder.find(MapLinks.read("https://maps.app.goo.gl/evil")).point)
    }

    @Test fun `an address that leads to another town is not used`() {
        val shared = MapLinks.read("https://www.google.com/maps/place/Caf%C3%A9,+Main+Street+1/data=!4m2!3m1!1s0x4652531c98c88a69:0x1")
        val copenhagen = Point(55.687, 12.577)
        fun find(answers: Map<String, Point>) = PlaceFinder({ text, _ -> answers[text] }) { null }.find(shared).point
        assertNull(find(mapOf("Café, Main Street 1" to home)))
        assertEquals(copenhagen, find(mapOf("Café, Main Street 1" to home, "Main Street 1" to copenhagen)))
    }

    /** Set LINKS to a file with one shared link on each line to try them for real. */
    @Test fun `real links`() {
        val file = System.getenv("LINKS")
        org.junit.Assume.assumeTrue(file != null)
        for (link in File(file!!).readLines()) {
            val asked = mutableListOf<String>()
            val result = runCatching { PlaceFinder({ text, _ -> asked += text; null }).find(MapLinks.read(link)) }
            println("LINK $link ${result.getOrNull() ?: result.exceptionOrNull()} asked=$asked")
        }
    }

    @Test fun `the settings open`() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        idle()
        activity.findViewById<View>(R.id.alwaysShow).performClick()
        assertTrue(Settings(app).alwaysShow)
        shot(activity.window.decorView, "settings")
    }

    // Updates

    /** A small web server with the given files. */
    private fun serve(files: Map<String, ByteArray>, test: (String) -> Unit) {
        val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val worker = thread {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    val path = reader.readLine().split(' ')[1].removePrefix("/")
                    while (reader.readLine().isNotEmpty()) { /* skip headers */ }
                    val body = files[path]
                    val head = "HTTP/1.1 ${if (body == null) "404 No" else "200 OK"}\r\n" +
                        "Content-Length: ${body?.size ?: 0}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().apply { write(head.toByteArray()); body?.let(::write); flush() }
                }
            }
        }
        try {
            test("http://127.0.0.1:${server.localPort}")
        } finally {
            server.close()
            worker.join()
            Updates.state.value = Updates.State.Idle()
        }
    }

    private fun manifest(code: Int, sha: String) =
        """{"versionCode":$code,"versionName":"9.9","file":"new.apk","sha256":"$sha","bytes":3}""".toByteArray()

    @Test fun `a newer version is offered and an equal one is not`() {
        val current = BuildConfig.VERSION_CODE
        serve(mapOf("update.json" to manifest(current + 1, ""))) { url ->
            Updates.check(app, quiet = true, baseUrl = url)
            assertEquals("9.9", (Updates.state.value as Updates.State.Available).update.versionName)
        }
        serve(mapOf("update.json" to manifest(current, ""))) { url ->
            Updates.check(app, quiet = false, baseUrl = url)
            assertEquals(Updates.State.Idle("You have the newest version"), Updates.state.value)
        }
        serve(emptyMap()) { url ->
            Updates.check(app, quiet = true, baseUrl = url)
            assertEquals(Updates.State.Idle(), Updates.state.value)
        }
    }

    @Test fun `only an undamaged update is handed to Android`() {
        val apk = byteArrayOf(1, 2, 3)
        val sha = "039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81"
        val sessions = { app.packageManager.packageInstaller.mySessions.size }
        serve(mapOf("new.apk" to apk)) { url ->
            Updates.install(app, Updates.Update(99, "9.9", "new.apk", "wrong", 3), url)
            assertTrue(Ui.state.value.problem!!.contains("damaged"))
            assertEquals(0, sessions())
        }
        serve(mapOf("new.apk" to apk)) { url ->
            Updates.install(app, Updates.Update(99, "9.9", "new.apk", sha, 3), url)
            assertEquals(Updates.State.Installing, Updates.state.value)
        }
    }
}
