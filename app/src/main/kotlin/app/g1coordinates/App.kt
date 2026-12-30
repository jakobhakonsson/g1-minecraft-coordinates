package app.g1coordinates

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.temporal.ChronoUnit

enum class Link { NONE, CONNECTING, CONNECTED, FAILED }

data class UiState(
    /** The service is on: the glasses are connected, or it is trying to. */
    val running: Boolean = false,
    val glasses: Link = Link.NONE,
    /** What to do about [Link.FAILED]. */
    val glassesHelp: String = "",
    val problem: String? = null,
)

/** What the service shares with the screens. */
object Ui {
    val state = MutableStateFlow(UiState())
    fun update(change: (UiState) -> UiState) = state.update(change)
}

/** Recent technical events for a problem report. Never log where someone is or was. */
object Report {
    private val lines = ArrayDeque<String>()

    /** Goes up with every line, so the screen knows when to read [text] again. */
    val count = MutableStateFlow(0)

    @Synchronized
    fun add(line: String, error: Throwable? = null) {
        Log.i("G1Coordinates", line, error)
        lines.addLast("${LocalTime.now().truncatedTo(ChronoUnit.MILLIS)} $line${error?.let { " ($it)" } ?: ""}")
        if (lines.size > 600) lines.removeFirst()
        count.value++
    }

    @Synchronized
    fun text(last: Int = Int.MAX_VALUE) = lines.takeLast(last).joinToString("\n")
}
