package app.g1coordinates

import android.content.Context
import app.g1coordinates.core.Grid
import app.g1coordinates.core.Hud
import app.g1coordinates.core.Offset
import app.g1coordinates.core.Point
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Place(val id: String, val name: String, val point: Point)

/**
 * 0,0 and the saved places. They are kept as latitude and longitude, because x and y mean something
 * else as soon as 0,0 moves.
 */
data class Chart(val origin: Point? = null, val places: List<Place> = emptyList(), val selected: String? = null) {
    val grid = origin?.let(::Grid)

    /** What the second line and the dot are about. */
    val destination: Place? get() = when (selected) {
        null -> null
        START -> origin?.let { Place(START, START_NAME, it) }
        else -> places.find { it.id == selected }
    }

    fun offset(point: Point): Offset? = grid?.offset(point)

    fun hudDestination() = destination?.let { place -> offset(place.point)?.let { Hud.Destination(place.name, it) } }

    companion object {
        const val START = "start"
        const val START_NAME = "Start"
    }
}

/** Keeps the [Chart] on the phone. Use on the main thread. */
class Places private constructor(context: Context) {
    private val store = context.getSharedPreferences("places", Context.MODE_PRIVATE)
    val state = MutableStateFlow(load())
    val map get() = state.value

    fun setOrigin(point: Point) = save(map.copy(origin = point))

    fun add(name: String, point: Point): Place =
        Place(UUID.randomUUID().toString(), name, point).also { save(map.copy(places = map.places + it)) }

    fun rename(id: String, name: String) =
        save(map.copy(places = map.places.map { if (it.id == id) it.copy(name = name) else it }))

    fun remove(id: String) =
        save(map.copy(places = map.places.filter { it.id != id }, selected = map.selected.takeIf { it != id }))

    /** A second tap on the same one clears it. */
    fun toggle(id: String) = save(map.copy(selected = if (map.selected == id) null else id))

    private fun save(map: Chart) {
        val places = JSONArray(map.places.map { json(it.point).put("id", it.id).put("name", it.name) })
        val all = JSONObject().put("places", places).put("origin", map.origin?.let(::json)).put("selected", map.selected)
        store.edit().putString("map", all.toString()).apply()
        state.value = map
    }

    private fun load(): Chart {
        val all = JSONObject(store.getString("map", null) ?: return Chart())
        val places = all.getJSONArray("places")
        return Chart(
            all.optJSONObject("origin")?.let(::point),
            List(places.length()) { places.getJSONObject(it) }.map { Place(it.getString("id"), it.getString("name"), point(it)) },
            all.optString("selected").ifEmpty { null },
        )
    }

    private fun json(point: Point) = JSONObject().put("lat", point.latitude).put("lon", point.longitude)
    private fun point(json: JSONObject) = Point(json.getDouble("lat"), json.getDouble("lon"))

    companion object {
        private var one: Places? = null
        fun get(context: Context) = one ?: Places(context.applicationContext).also { one = it }
        internal fun forget() { one = null }
    }
}
