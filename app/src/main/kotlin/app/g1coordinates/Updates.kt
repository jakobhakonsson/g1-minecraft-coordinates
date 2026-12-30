package app.g1coordinates

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Fetches new versions of the app. Android itself refuses an update that is not signed with the
 * same key as the installed version. It asks for confirmation the first time; once the app has
 * installed one of its own updates, later ones usually go through without asking.
 */
object Updates {
    data class Update(val versionCode: Long, val versionName: String, val file: String, val sha256: String, val bytes: Long)

    sealed class State(val busy: Boolean) {
        data class Idle(val message: String? = null) : State(false)
        data class Available(val update: Update) : State(false)
        data object Checking : State(true)
        data class Downloading(val percent: Int) : State(true)
        data object Installing : State(true)
    }

    val state = MutableStateFlow<State>(State.Idle())

    /** Outlives the screens. */
    val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Blocking. With [quiet], being offline is not worth a message. */
    fun check(context: Context, quiet: Boolean, baseUrl: String = BuildConfig.UPDATE_URL) {
        if (state.value.busy) return
        if (baseUrl.isEmpty()) {
            if (!quiet) state.value = State.Idle("Updates are not set up in this version")
            return
        }
        if (!quiet) state.value = State.Checking
        state.value = try {
            val json = JSONObject(open("$baseUrl/update.json").inputStream.use { it.readBytes().decodeToString() })
            val update = Update(
                json.getLong("versionCode"), json.getString("versionName"),
                json.getString("file"), json.getString("sha256"), json.getLong("bytes"),
            )
            val installed = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
            when {
                update.versionCode > installed -> State.Available(update)
                quiet -> State.Idle()
                else -> State.Idle("You have the newest version")
            }
        } catch (e: Exception) {
            Report.add("update check failed", e)
            State.Idle(if (quiet) null else "Could not check. Tap to try again")
        }
    }

    /** Blocking. The app closes when Android replaces it. */
    fun install(context: Context, update: Update, baseUrl: String = BuildConfig.UPDATE_URL) {
        if (state.value.busy) return
        state.value = State.Downloading(0)
        try {
            val apk = download(context, update, baseUrl)
            state.value = State.Installing
            commit(context, apk)
        } catch (e: Exception) {
            Report.add("update failed", e)
            state.value = State.Available(update)
            Ui.update { it.copy(problem = "The update did not finish: ${e.message}") }
        }
    }

    internal fun download(context: Context, update: Update, baseUrl: String): File {
        val apk = File(context.cacheDir, "update.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        open("$baseUrl/${update.file}").inputStream.use { input ->
            apk.outputStream().use { output ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    done += n
                    state.value = State.Downloading((done * 100 / update.bytes).toInt().coerceAtMost(100))
                }
            }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != update.sha256) {
            apk.delete()
            throw IOException("the download was damaged. Please try again.")
        }
        return apk
    }

    private fun commit(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        installer.openSession(installer.createSession(params)).use { session ->
            session.openWrite("app", 0, apk.length()).use { output ->
                apk.inputStream().use { it.copyTo(output) }
                session.fsync(output)
            }
            val result = PendingIntent.getBroadcast(
                context, 2, Intent(context, InstallReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(result.intentSender)
        }
        apk.delete()
    }

    private fun open(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 30_000
        connection.useCaches = false
        if (connection.responseCode != 200) throw IOException("the server answered with error ${connection.responseCode}.")
        return connection
    }
}

/** Hears from Android how an update is going. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Updates.state.value = Updates.State.Idle()
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Report.add("install status $status: $message")
                Updates.state.value = Updates.State.Idle()
                if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                    Ui.update { it.copy(problem = "Android did not install the update: $message") }
                }
            }
        }
    }
}

/** An update closes the app, so leave a way back in. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("updates", "Updates", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 3, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            2,
            Notification.Builder(context, "updates")
                .setSmallIcon(R.drawable.ic_status)
                .setContentTitle("Updated to version ${BuildConfig.VERSION_NAME}")
                .setContentText("Tap to open")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }
}
