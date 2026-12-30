package app.g1coordinates

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import app.g1coordinates.core.Average
import app.g1coordinates.core.MapLinks
import app.g1coordinates.core.Point
import app.g1coordinates.databinding.ActivityAddPlaceBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

/** A new place: from Google Maps, typed in, or where the phone is now. The location field decides. */
class AddPlaceActivity : AppCompatActivity() {
    private lateinit var view: ActivityAddPlaceBinding
    private val places by lazy { Places.get(this) }
    private var shared: MapLinks.Found? = null
    private var point: Point? = null
    private var work: Job? = null
    private var filling = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        view = ActivityAddPlaceBinding.inflate(layoutInflater)
        setContentView(view.root)
        ViewCompat.setOnApplyWindowInsetsListener(view.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime(),
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        view.back.setOnClickListener { finish() }
        view.here.setOnClickListener { measure() }
        view.save.setOnClickListener { save() }
        view.check.setOnClickListener {
            point?.let { open(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${write(it)}"))) }
        }
        view.openMaps.setOnClickListener {
            open(packageManager.getLaunchIntentForPackage(GOOGLE_MAPS) ?: Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")))
        }
        view.location.doAfterTextChanged { if (!filling) onLocation(it.toString()) }
        view.name.doAfterTextChanged { renderSave() }

        val text = intent.getStringExtra(Intent.EXTRA_TEXT).takeIf { intent.action == Intent.ACTION_SEND }
        if (text != null) {
            shared = MapLinks.read(text)
            if (savedInstanceState == null) {
                val found = shared!!
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                view.name.setText(found.name ?: subject?.take(MapLinks.MAX_NAME))
                view.location.setText(found.point?.let(::write) ?: found.link)
                if (found.point == null && found.link == null) say("There is no place in what was shared. In Google Maps, open a place and tap Share.")
            }
        }
        renderSave()
    }

    override fun onStart() {
        super.onStart()
        Locator.start(this, this)
    }

    override fun onStop() {
        super.onStop()
        Locator.stop(this)
    }

    private fun onLocation(text: String) {
        work?.cancel()
        found(null)
        say("")
        val read = shared?.takeIf { it.link != null && it.link == text.trim() } ?: MapLinks.read(text)
        when {
            read.point != null -> { suggest(read.name); found(read.point); say(describe(read.point!!)) }
            read.link == null -> if (text.isNotBlank()) say("Paste coordinates such as 52.3702, 4.8952, or a link from Google Maps.")
            !MapLinks.isMapLink(read.link!!) -> say("This link is not from Google Maps.")
            else -> work = lifecycleScope.launch {
                delay(400) // Someone may still be typing.
                say("Looking up the place")
                try {
                    val result = withContext(Dispatchers.IO) { PlaceFinder(applicationContext).find(read) }
                    suggest(result.name)
                    val at = result.point
                    if (at == null) return@launch say(NOT_FOUND)
                    found(at)
                    say(if (result.guessed) "${describe(at)} Google Maps shared only the address, so your phone looked up where it is. Check it on a map before you rely on it." else describe(at))
                    if (result.guessed) view.check.visibility = View.VISIBLE
                } catch (e: IOException) {
                    Report.add("shared place failed: ${e.javaClass.simpleName}")
                    say("Could not look up the place. This needs internet. Edit the link to try again, or paste the coordinates.")
                }
            }
        }
    }

    private fun measure() {
        if (!Locator.allowed(this)) return say("Allow location on the first screen to use this.")
        work?.cancel()
        found(null)
        fill("")
        say("Stand still. Looking for GPS.")
        val average = Average()
        work = lifecycleScope.launch {
            Locator.fixes.collect { fix ->
                average.add(fix)
                val at = average.point ?: return@collect say("GPS is weak here. Try a more open spot.")
                fill(write(at))
                found(at)
                say(
                    if (average.done) "Accurate to about ${average.accuracy!!.roundToInt()} m."
                    else "Stand still: ${average.seconds} of ${Average.SECONDS} seconds, accurate to about ${average.accuracy!!.roundToInt()} m.",
                )
            }
        }
    }

    private fun save() {
        val at = point ?: return
        val name = view.name.text.toString().trim().ifEmpty { return }
        work?.cancel()
        places.add(name, at)
        Toast.makeText(this, "Saved $name", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun suggest(name: String?) {
        if (view.name.text.isNullOrBlank() && name != null) view.name.setText(name)
    }

    private fun fill(text: String) {
        filling = true
        view.location.setText(text)
        filling = false
    }

    private fun found(at: Point?) {
        point = at
        view.check.visibility = View.GONE
        renderSave()
    }

    private fun renderSave() {
        val named = !view.name.text.isNullOrBlank()
        view.save.isEnabled = point != null && named
        view.save.text = if (point != null && !named) "Give it a name to save" else "Save place"
    }

    private fun say(text: String) { view.status.text = text }

    private fun describe(at: Point) =
        places.map.offset(at)?.let { "Found, at x ${it.x}  y ${it.y}." } ?: "Found."

    private fun write(at: Point) = "%.6f, %.6f".format(Locale.ROOT, at.latitude, at.longitude)

    private fun open(intent: Intent) = try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        say("There is no map app on this phone.")
    }

    private companion object {
        const val GOOGLE_MAPS = "com.google.android.apps.maps"
        const val NOT_FOUND =
            "Google Maps did not say where this is. There, hold your finger on the spot until a pin appears, copy the coordinates, and paste them here."
    }
}
