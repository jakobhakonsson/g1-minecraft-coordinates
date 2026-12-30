package app.g1coordinates

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupMenu
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.g1coordinates.core.Average
import app.g1coordinates.core.Directions
import app.g1coordinates.core.Grid
import app.g1coordinates.core.MapLinks
import app.g1coordinates.databinding.ActivityMainBinding
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private lateinit var view: ActivityMainBinding
    private val settings by lazy { Settings(this) }
    private val places by lazy { Places.get(this) }
    private val list = PlaceList(::onRow, ::onMore)
    /** The order of the list. It only changes when the list does, not under someone's finger. */
    private var order = emptyList<String>()
    private var nearestFirst = false
    private var facing: Float? = null
    private var compassTrusted = true
    private var afterPermission: (() -> Unit)? = null
    private lateinit var compass: Compass

    private val askPermission = registerForActivityResult(RequestMultiplePermissions()) {
        val action = afterPermission
        afterPermission = null
        useLocation()
        if (missing(listOf(ACCESS_FINE_LOCATION)).isNotEmpty()) {
            problem("Allow precise location in Android settings. Without it there are no coordinates.")
        } else if (action != null) {
            if (missing(BLUETOOTH).isEmpty()) action() else problem("Allow nearby devices in Android settings to use the glasses.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        view = ActivityMainBinding.inflate(layoutInflater)
        setContentView(view.root)
        val padding = view.root.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(view.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(top = padding + bars.top, bottom = padding + bars.bottom)
            insets
        }
        compass = Compass(this) { degrees, trusted ->
            facing = degrees
            compassTrusted = trusted
            view.compass.turn = degrees
            renderPosition()
        }
        view.list.adapter = list
        view.list.itemAnimator = null
        view.connect.setOnClickListener {
            problem(null)
            withPermissions(BLUETOOTH) {
                startForegroundService(WalkService.intent(this, WalkService.ACTION_START))
                // Once, at the moment it starts to matter. It is in the settings, too.
                if (!settings.askedAboutBattery && !SettingsActivity.mayAlwaysRun(this)) explainBattery()
            }
        }
        view.stop.setOnClickListener { stopService(Intent(this, WalkService::class.java)) }
        view.settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        view.setOrigin.setOnClickListener {
            problem(null)
            withPermissions(emptyList()) { onSetOrigin() }
        }
        view.addPlace.setOnClickListener { startActivity(Intent(this, AddPlaceActivity::class.java)) }
        view.details.setOnClickListener { showLog(view.logScroll.visibility != View.VISIBLE) }
        view.copyLog.setOnClickListener {
            // Android shows its own note that something was copied.
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Connection log", view.logText.text))
        }
        showLog(false)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { places.state.collect { sort(); renderList(); renderPosition() } }
                launch {
                    Locator.state.collect { where ->
                        where.point?.let(compass::at)
                        if (!nearestFirst && where.point != null) { sort(); renderList() }
                        renderPosition()
                    }
                }
                launch { Ui.state.collect { renderGlasses(it); renderPosition() } }
                launch { Updates.state.collect { view.updateDot.visibility = if (it is Updates.State.Available) View.VISIBLE else View.GONE } }
                launch { Report.count.collect { renderLog() } }
            }
        }
        if (savedInstanceState == null) {
            Updates.background.launch { Updates.check(applicationContext, quiet = true) }
            if (!Locator.allowed(this)) askPermission.launch(LOCATION)
        }
    }

    override fun onStart() {
        super.onStart()
        useLocation()
        sort()
        renderList()
    }

    override fun onResume() {
        super.onResume()
        compass.start()
    }

    override fun onPause() {
        super.onPause()
        compass.stop()
    }

    override fun onStop() {
        super.onStop()
        Locator.stop(this)
    }

    private fun useLocation() {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) Locator.start(this, this)
    }

    private fun problem(text: String?) = Ui.update { it.copy(problem = text) }

    // 0,0

    private fun onSetOrigin() {
        if (places.map.origin == null) return measureOrigin()
        MaterialAlertDialogBuilder(this)
            .setTitle("Replace 0,0?")
            .setMessage("You will lose the current one, and all places get new numbers. To keep it, save it as a place first.")
            .setPositiveButton("Replace") { _, _ -> measureOrigin() }
            .setNegativeButton("Keep it", null)
            .show()
    }

    private fun measureOrigin() {
        val average = Average()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Stand still for a moment")
            .setMessage("Looking for GPS. This works best with a clear view of the sky.")
            .setPositiveButton("Set 0,0") { _, _ -> average.point?.let(places::setOrigin) }
            .setNegativeButton("Cancel", null)
            .show()
        val use = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        use.isEnabled = false
        val job = lifecycleScope.launch {
            launch {
                Locator.fixes.collect { fix ->
                    average.add(fix)
                    val accuracy = average.accuracy
                    use.isEnabled = average.done
                    dialog.setMessage(
                        when {
                            accuracy == null -> "GPS is weak here, about ${fix.accuracy.coerceAtMost(9999.0).roundToInt()} m off. Try a more open spot."
                            average.done -> "Accurate to about ${accuracy.roundToInt()} m. You can use this, or wait to see if it gets better."
                            else -> "Measuring: ${average.seconds} of ${Average.SECONDS} seconds, accurate to about ${accuracy.roundToInt()} m."
                        },
                    )
                }
            }
        }
        dialog.setOnDismissListener { job.cancel() }
    }

    // Places

    private fun sort() {
        val map = places.map
        val here = Locator.state.value.point?.let(::Grid)
        nearestFirst = here != null
        order = map.places.sortedBy { here?.offset(it.point)?.length ?: 0.0 }
            .sortedBy { it.id != map.selected }.map { it.id }
    }

    private fun renderList() {
        val map = places.map
        val byId = map.places.associateBy { it.id }
        val all = listOfNotNull(map.origin?.let { Place(Chart.START, "Start (0,0)", it) }) + order.mapNotNull(byId::get)
        list.submitList(all.map { place ->
            Row(place.id, place.name, map.offset(place.point)?.let { "x ${it.x}   y ${it.y}" }.orEmpty(), place.id == map.selected)
        })
        view.empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun onRow(row: Row) {
        if (places.map.origin == null) problem("Set 0,0 first. Places are measured from there.") else problem(null)
        places.toggle(row.id)
    }

    private fun onMore(row: Row, anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add("Rename").setOnMenuItemClickListener { rename(row); true }
            menu.add("Make this 0,0").setOnMenuItemClickListener { moveOrigin(row); true }
            menu.add("Remove").setOnMenuItemClickListener { remove(row); true }
            show()
        }
    }

    private fun rename(row: Row) {
        val field = EditText(this).apply {
            setText(row.name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(InputFilter.LengthFilter(MapLinks.MAX_NAME))
            setSelection(text.length)
        }
        val side = (24 * resources.displayMetrics.density).toInt()
        MaterialAlertDialogBuilder(this)
            .setTitle("Rename")
            .setView(FrameLayout(this).apply { setPadding(side, 0, side, 0); addView(field) })
            .setPositiveButton("Save") { _, _ -> field.text.toString().trim().ifEmpty { null }?.let { places.rename(row.id, it) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun moveOrigin(row: Row) {
        val place = places.map.places.find { it.id == row.id } ?: return
        if (places.map.origin == null) return places.setOrigin(place.point)
        MaterialAlertDialogBuilder(this)
            .setTitle("Make ${row.name} the new 0,0?")
            .setMessage("You will lose the current 0,0, and all places get new numbers.")
            .setPositiveButton("Replace") { _, _ -> places.setOrigin(place.point) }
            .setNegativeButton("Keep it", null)
            .show()
    }

    private fun remove(row: Row) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Remove ${row.name}?")
            .setPositiveButton("Remove") { _, _ -> places.remove(row.id) }
            .setNegativeButton("Keep", null)
            .show()
    }

    // Drawing

    private fun renderPosition() {
        val where = Locator.state.value
        val map = places.map
        val here = where.point.takeIf { !where.weak }
        val offset = here?.let(map::offset)
        val face = facing?.let { "facing ${Directions.name(it.toDouble())}" }.orEmpty()
        view.compass.setText("x ${offset?.x ?: "\u2013"}", "y ${offset?.y ?: "\u2013"}", face)
        val target = (map.destination?.point ?: map.origin)?.let(map::offset)
        // Within a few metres, GPS can't tell the direction.
        view.compass.target = if (offset == null || target == null) null else (target - offset).takeIf { it.length > NEAR }?.bearing?.toFloat()

        val problem = Ui.state.value.problem
        val accuracy = where.accuracy?.roundToInt()
        view.status.text = problem ?: when {
            !Locator.allowed(this) -> "Allow location to see your coordinates."
            where.off -> "Turn on location on your phone."
            where.silent -> "Looking for GPS. It works best with a clear view of the sky."
            where.weak -> "GPS is weak here, about $accuracy m off. Waiting for something better."
            map.origin == null -> "Tap Set 0,0 here to start. GPS is accurate to about $accuracy m."
            !compassTrusted -> "The compass is unsure. Move your phone in a figure 8, away from metal."
            else -> "Dot: ${map.destination?.name ?: Chart.START_NAME}. GPS accurate to about $accuracy m."
        }
        view.status.setTextColor(
            MaterialColors.getColor(view.status, if (problem != null) androidx.appcompat.R.attr.colorError else MaterialR.attr.colorOnSurfaceVariant),
        )
    }

    private fun renderGlasses(ui: UiState) {
        view.connect.text = getString(
            when (ui.glasses) {
                Link.CONNECTED -> R.string.glasses_connected
                Link.CONNECTING -> R.string.connecting_glasses
                else -> R.string.connect_glasses
            },
        )
        view.connect.setIconResource(if (ui.glasses == Link.CONNECTED) R.drawable.ic_check else R.drawable.ic_glasses)
        view.connect.isClickable = ui.glasses == Link.NONE || ui.glasses == Link.FAILED
        view.stop.visibility = if (ui.running) View.VISIBLE else View.GONE
        val failed = ui.glasses == Link.FAILED
        view.failure.visibility = if (failed) View.VISIBLE else View.GONE
        view.glassesHelp.text = ui.glassesHelp
        if (!failed && view.logScroll.visibility == View.VISIBLE) showLog(false)
    }

    private fun showLog(show: Boolean) {
        view.logScroll.visibility = if (show) View.VISIBLE else View.GONE
        view.copyLog.visibility = view.logScroll.visibility
        view.details.text = if (show) "Hide log" else "Show log"
        renderLog()
    }

    private fun renderLog() {
        if (view.logScroll.visibility != View.VISIBLE) return
        view.logText.text = Report.text(last = 150)
        view.logScroll.post { view.logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun explainBattery() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Keep going with the screen off?")
            .setMessage(
                "To save battery, Android can pause this app while your phone is in your pocket. " +
                    "The coordinates on your glasses would then stop changing.\n\n" +
                    "Android will ask you to confirm. The app only runs in the background until you tap Stop.",
            )
            .setPositiveButton("Continue") { _, _ -> startActivity(SettingsActivity.batteryQuestion(this)) }
            .setNegativeButton("Not now", null)
            .show()
        settings.askedAboutBattery = true
    }

    // Permissions

    private fun missing(permissions: List<String>) = permissions.filter { checkSelfPermission(it) != PERMISSION_GRANTED }

    private fun withPermissions(also: List<String>, action: () -> Unit) {
        val missing = missing(listOf(ACCESS_FINE_LOCATION) + also)
        if (missing.isEmpty()) return action()
        afterPermission = if (also.isEmpty()) null else action
        // Android wants the two kinds of location to be asked together.
        val ask = missing + (if (ACCESS_FINE_LOCATION in missing) listOf(ACCESS_COARSE_LOCATION) else emptyList()) +
            (if (also.isEmpty()) emptyList() else listOf(POST_NOTIFICATIONS))
        askPermission.launch(ask.toTypedArray())
    }

    private companion object {
        val LOCATION = arrayOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        val BLUETOOTH = listOf(BLUETOOTH_SCAN, BLUETOOTH_CONNECT)
        const val NEAR = 5.0
    }
}
