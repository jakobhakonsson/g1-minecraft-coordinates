package app.g1coordinates

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.g1coordinates.core.G1Protocol
import app.g1coordinates.databinding.ActivitySettingsBinding
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {
    private lateinit var view: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings(this)
        view = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(view.root)
        ViewCompat.setOnApplyWindowInsetsListener(view.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        view.back.setOnClickListener { finish() }

        view.update.setOnClickListener { onUpdateButton() }
        view.report.setOnClickListener { shareReport() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(Updates.state, Ui.state) { updates, ui -> updates to ui }.collect { (updates, ui) -> renderUpdate(updates, ui) }
            }
        }

        view.alwaysShow.isChecked = settings.alwaysShow
        view.alwaysShow.setOnCheckedChangeListener { _, on -> settings.alwaysShow = on }
        view.battery.setOnClickListener { startActivity(batteryQuestion(this)) }
        addGlassesChoice(settings, view.pairs)
    }

    override fun onResume() {
        super.onResume()
        view.battery.visibility = if (mayAlwaysRun(this)) View.GONE else View.VISIBLE
    }

    private fun onUpdateButton() {
        val app = applicationContext
        val available = (Updates.state.value as? Updates.State.Available)?.update
        Ui.update { it.copy(problem = null) }
        Updates.background.launch { if (available == null) Updates.check(app, quiet = false) else Updates.install(app, available) }
    }

    private fun renderUpdate(state: Updates.State, ui: UiState) {
        val mustStop = state is Updates.State.Available && ui.running
        view.update.isEnabled = !state.busy && !mustStop
        view.update.text = when (state) {
            is Updates.State.Idle -> state.message ?: "Check for updates"
            is Updates.State.Available ->
                if (mustStop) "Stop the glasses to update to ${state.update.versionName}" else "Update to ${state.update.versionName}"
            Updates.State.Checking -> "Checking for updates"
            is Updates.State.Downloading -> "Downloading update: ${state.percent}%"
            Updates.State.Installing -> "Installing update"
        }
        view.version.text = ui.problem ?: "You have version ${BuildConfig.VERSION_NAME}."
    }

    private fun shareReport() {
        val report = "G1 Coordinates ${BuildConfig.VERSION_NAME}, " +
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, " +
            "battery limits ${if (mayAlwaysRun(this)) "off" else "on"}\n\n${Report.text()}"
        startActivity(
            Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), null),
        )
    }

    /** Only shown when the phone knows more than one pair of G1 glasses. */
    private fun addGlassesChoice(settings: Settings, list: LinearLayout) {
        if (checkSelfPermission(BLUETOOTH_CONNECT) != PERMISSION_GRANTED) return
        val known = getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty()
            .mapNotNull { G1Protocol.parseName(it.name)?.pair }.distinct().sorted()
        if (known.size < 2 && settings.pair == null) return
        list.addView(TextView(this).apply {
            text = getString(R.string.which_glasses)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
        })
        val group = RadioGroup(this)
        for (pair in listOf(null) + (known + listOfNotNull(settings.pair)).distinct()) {
            group.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = if (pair == null) getString(R.string.any_glasses) else getString(R.string.glasses_number, pair)
                minHeight = (48 * resources.displayMetrics.density).toInt()
                isChecked = settings.pair == pair
                setOnCheckedChangeListener { _, on -> if (on) settings.pair = pair }
            })
        }
        list.addView(group)
    }

    companion object {
        fun mayAlwaysRun(context: Context) =
            context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

        /** The app needs this to keep going with the screen off, and is not in the Play Store, which limits it. */
        @SuppressLint("BatteryLife")
        fun batteryQuestion(context: Context) =
            Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null))
    }
}
