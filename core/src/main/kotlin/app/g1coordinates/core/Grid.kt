package app.g1coordinates.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A place on Earth, in degrees. */
data class Point(val latitude: Double, val longitude: Double) {
    val valid get() = latitude in -90.0..90.0 && longitude in -180.0..180.0
}

/** Metres from 0,0: [east] is x and [north] is y. */
data class Offset(val east: Double, val north: Double) {
    val x get() = east.roundToInt()
    val y get() = north.roundToInt()
    val length get() = hypot(east, north)

    /** Degrees clockwise from north. */
    val bearing get() = (Math.toDegrees(atan2(east, north)) + 360) % 360

    operator fun minus(other: Offset) = Offset(east - other.east, north - other.north)
}

/**
 * Turns latitude and longitude into metres from [origin].
 *
 * Near one point the Earth is as good as flat, so a degree is a fixed number of metres. How many
 * depends on where you are: the circles that run east to west get smaller towards the poles. The two
 * factors come from WGS84, the slightly flattened ball that GPS uses.
 */
class Grid(val origin: Point) {
    private val metresNorth: Double
    private val metresEast: Double

    init {
        val latitude = Math.toRadians(origin.latitude)
        val bend = 1 - FLATNESS * sin(latitude) * sin(latitude)
        metresNorth = RADIUS * (1 - FLATNESS) / (bend * sqrt(bend)) * PI / 180
        metresEast = RADIUS / sqrt(bend) * cos(latitude) * PI / 180
    }

    fun offset(point: Point): Offset {
        // The short way round where +180 and -180 degrees meet.
        val degreesEast = (point.longitude - origin.longitude + 540).mod(360.0) - 180
        return Offset(degreesEast * metresEast, (point.latitude - origin.latitude) * metresNorth)
    }

    fun point(offset: Offset) =
        Point(origin.latitude + offset.north / metresNorth, origin.longitude + offset.east / metresEast)

    private companion object {
        const val RADIUS = 6_378_137.0
        const val FLATNESS = 0.00669437999014
    }
}

object Directions {
    private val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    /** One of eight directions for an angle in degrees. */
    fun name(degrees: Double) = names[((degrees.mod(360.0)) / 45).roundToInt() % 8]

    /** From [from] to [to] by the short way, -180 to 180. */
    fun turn(from: Double, to: Double) = (to - from + 540).mod(360.0) - 180
}
