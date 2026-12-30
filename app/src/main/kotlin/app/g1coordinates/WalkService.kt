package app.g1coordinates

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

/** Keeps the location and the glasses going while the screen is off. */
class WalkService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings by lazy { Settings(this) }
    private val places by lazy { Places.get(this) }
    private lateinit var wakeLock: PowerManager.WakeLock
    private var glasses: G1Glasses? = null
    private var destroyed = false
    private var lookingUp = false
    private var wasConnected = false
    /** Right after connecting the text shows for a moment, to see that it works. */
    private var greetUntil = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Coordinates on the glasses", NotificationManager.IMPORTANCE_LOW),
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "g1coordinates:walk").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(
            1, notification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        val known = glasses
        if (known != null) {
            if (Ui.state.value.glasses == Link.FAILED) known.retry()
            return START_NOT_STICKY
        }
        wakeLock.acquire(MAX_WALK_MS)
        Locator.start(this, this)
        Ui.update { it.copy(running = true, glasses = Link.CONNECTING) }
        glasses = G1Glasses(this, settings, { up -> main.post { onHead(up) } }) { status, link ->
            Report.add(status)
            main.post { if (!destroyed) onLink(link, status) }
        }
        scope.launch { combine(Locator.state, places.state) { _, _ -> }.collect { show() } }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        Locator.stop(this)
        val old = glasses
        thread(name = "stop-glasses") { old?.close() }
        if (wakeLock.isHeld) wakeLock.release()
        Ui.update { it.copy(running = false, glasses = if (it.glasses == Link.FAILED && !wasConnected) Link.FAILED else Link.NONE) }
    }

    private fun onHead(up: Boolean) {
        if (destroyed) return
        lookingUp = up
        show()
    }

    private fun onLink(link: Link, status: String) {
        val before = Ui.state.value.glasses
        Ui.update {
            it.copy(glasses = link, glassesHelp = if (status == G1Glasses.BLUETOOTH_OFF) "Turn on Bluetooth and try again." else CONNECT_HELP)
        }
        if (link == Link.CONNECTED && before != Link.CONNECTED) {
            wasConnected = true
            lookingUp = false
            greetUntil = SystemClock.elapsedRealtime() + GREET_MS
            main.removeCallbacks(giveUp)
            show()
        }
        if (link != Link.CONNECTED && before == Link.CONNECTED) main.postDelayed(giveUp, LOST_MS)
        // Glasses that drop out during a walk come back, but someone who can't connect needs to know.
        if (link == Link.FAILED && !wasConnected) stopSelf()
    }

    /** The glasses went back in their case, most likely. */
    private val giveUp = Runnable {
        Report.add("glasses gone for too long")
        stopSelf()
    }

    private fun show() {
        val visible = settings.alwaysShow || lookingUp || SystemClock.elapsedRealtime() < greetUntil
        glasses?.show(if (visible) hudText(Locator.state.value, places.map) else "")
        main.removeCallbacks(again)
        main.postDelayed(again, 1_000)
    }

    /** For the end of the greeting and a change of the setting. */
    private val again = Runnable { show() }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle("Coordinates on your glasses")
            .setContentText("Uses GPS until you stop")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        private const val CHANNEL = "walk"
        private const val CONNECT_HELP =
            "Could not reach your glasses. Take them out of the case, stop G1 Translate and force stop the Even app, then switch Bluetooth off and on."
        private const val GREET_MS = 6_000L
        private const val LOST_MS = 30 * 60 * 1000L
        private const val MAX_WALK_MS = 12 * 60 * 60 * 1000L

        fun intent(context: Context, action: String) = Intent(context, WalkService::class.java).setAction(action)
    }
}
