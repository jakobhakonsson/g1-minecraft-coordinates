package app.g1coordinates

import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.g1coordinates.core.Fix
import app.g1coordinates.core.Hud
import app.g1coordinates.core.Point
import app.g1coordinates.core.Tracker
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

data class Where(
    val point: Point? = null,
    /** Metres, of the newest measurement. Null when there has not been one. */
    val accuracy: Double? = null,
    val heading: String? = null,
    /** No [point] that can be trusted now. */
    val weak: Boolean = true,
    /** Location is turned off on the phone. */
    val off: Boolean = false,
    /** The newest measurement is too old to say anything. */
    val silent: Boolean = true,
)

/** Where the phone is. On while a screen or the service needs it. Main thread only. */
object Locator {
    val state = MutableStateFlow(Where())

    /** Every measurement as it comes in, for averaging. */
    val fixes = MutableSharedFlow<Fix>(extraBufferCapacity = 8)

    private val users = mutableSetOf<Any>()
    private var tracker = Tracker()
    private var manager: LocationManager? = null
    private var lastFix: Long? = null
    private val main = Handler(Looper.getMainLooper())

    fun allowed(context: Context) = context.checkSelfPermission(ACCESS_FINE_LOCATION) == PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(context: Context, user: Any) {
        if (!allowed(context)) return
        users += user
        if (manager != null) return
        val manager = context.applicationContext.getSystemService(LocationManager::class.java).also { manager = it }
        // "Fused" adds the phone's motion sensors and Wi-Fi to GPS, which helps between buildings.
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER).firstOrNull(manager::hasProvider)
        Report.add("location starts with $provider")
        if (provider == null) return
        val request = LocationRequest.Builder(1_000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
        manager.requestLocationUpdates(provider, request, context.applicationContext.mainExecutor, listener)
        main.post(tick)
    }

    fun stop(user: Any) {
        if (!users.remove(user) || users.isNotEmpty()) return
        manager?.removeUpdates(listener)
        manager = null
        main.removeCallbacks(tick)
        Report.add("location stops")
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = add(location)
        override fun onProviderEnabled(provider: String) = publish()
        override fun onProviderDisabled(provider: String) = publish()
    }

    private fun add(location: Location) {
        val fix = Fix(
            Point(location.latitude, location.longitude),
            if (location.hasAccuracy()) location.accuracy.toDouble() else Double.MAX_VALUE,
            if (location.hasSpeed()) location.speed.toDouble() else null,
            if (location.hasBearing()) location.bearing.toDouble() else null,
            if (location.hasBearingAccuracy()) location.bearingAccuracyDegrees.toDouble() else null,
            location.elapsedRealtimeMillis,
        )
        lastFix = fix.timeMs
        tracker.add(fix)
        fixes.tryEmit(fix)
        publish()
    }

    /** Also without news, because no news means that GPS is lost. */
    private val tick = object : Runnable {
        override fun run() {
            publish()
            main.postDelayed(this, 1_000)
        }
    }

    private fun publish() {
        val now = SystemClock.elapsedRealtime()
        val silent = lastFix.let { it == null || now - it > Tracker.STALE_MS }
        state.value = Where(
            tracker.position, tracker.accuracy.takeIf { it < Double.MAX_VALUE }, tracker.heading.takeIf { !silent },
            tracker.weak(now), manager?.isLocationEnabled == false, silent,
        )
    }

    internal fun reset() {
        users.clear()
        manager = null
        main.removeCallbacks(tick)
        tracker = Tracker()
        lastFix = null
        state.value = Where()
    }
}

/** The text on the glasses. */
fun hudText(where: Where, map: Chart): String {
    val here = where.point?.let(map::offset)
    return when {
        where.off -> "Location is off on your phone"
        where.silent -> "Looking for GPS"
        where.weak || where.point == null -> "GPS is weak, about ${where.accuracy?.roundToInt()} m off"
        here == null -> "Set 0,0 on your phone"
        else -> Hud.lines(here, where.heading, map.hudDestination())
    }
}
