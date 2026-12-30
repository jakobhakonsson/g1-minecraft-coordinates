package app.g1coordinates.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** One measurement by the phone. What the phone did not measure is null. */
data class Fix(
    val point: Point,
    /** About two in three measurements are closer than this many metres. */
    val accuracy: Double,
    /** Metres per second. */
    val speed: Double?,
    /** Degrees clockwise from north, in the direction of movement. */
    val course: Double?,
    val courseAccuracy: Double?,
    /** From a clock that only goes forward. */
    val timeMs: Long,
)

/**
 * Turns measurements, which jump around by some metres, into a position that is calm enough to read.
 *
 * It keeps a best guess and how unsure it is. Each new measurement pulls the guess towards it: a lot
 * when the measurement is precise or the guess is old, a little otherwise. This is a Kalman filter in
 * its simplest form. While someone stands still, the position only changes when the guess has clearly
 * moved away from it.
 */
class Tracker {
    /** The calm position, or null before the first usable measurement. */
    var position: Point? = null
        private set
    var accuracy = Double.MAX_VALUE
        private set
    var moving = false
        private set

    /** One of eight directions while moving, otherwise null. */
    var heading: String? = null
        private set

    private var grid: Grid? = null
    private var guess = Offset(0.0, 0.0)
    private var doubt = 0.0
    private var last: Fix? = null
    private var lastGood = Long.MIN_VALUE
    private var slowSince: Long? = null
    private var courseEast = 0.0
    private var courseNorth = 0.0
    private var courses = 0
    private var lastCourse = 0L
    private var settledAt: Offset? = null

    /** No recent measurement that is good enough. */
    fun weak(nowMs: Long) = position == null || nowMs - lastGood > STALE_MS

    fun add(fix: Fix) {
        val before = last
        if (before != null && fix.timeMs <= before.timeMs) return
        last = fix
        accuracy = fix.accuracy
        if (fix.accuracy > USABLE) return
        val gap = fix.timeMs - lastGood
        val fresh = position == null || gap > RESTART_MS
        lastGood = fix.timeMs

        val grid = grid.takeUnless { fresh } ?: Grid(fix.point).also {
            grid = it
            guess = Offset(0.0, 0.0)
            doubt = fix.accuracy * fix.accuracy
            settledAt = null
            forgetCourse()
        }
        val measured = grid.offset(fix.point)
        updateMoving(fix)
        if (!fresh) {
            // The longer ago and the faster someone goes, the less the old guess is worth.
            val drift = max(fix.speed ?: UNKNOWN_SPEED, if (moving) 1.0 else 0.1) * gap / 1000.0
            doubt += drift * drift
            val noise = max(fix.accuracy, 1.0).let { it * it }
            val pull = doubt / (doubt + noise)
            guess = Offset(guess.east + pull * (measured.east - guess.east), guess.north + pull * (measured.north - guess.north))
            doubt *= 1 - pull
        }
        updateHeading(fix)

        val settled = settledAt
        val shown = when {
            moving -> guess.also { settledAt = null }
            settled == null || (guess - settled).length > max(MIN_SHIFT, fix.accuracy / 2) -> guess.also { settledAt = it }
            else -> settled
        }
        position = grid.point(shown)
    }

    private fun updateMoving(fix: Fix) {
        val speed = fix.speed ?: return
        if (speed >= WALKING) {
            moving = true
            slowSince = null
        } else if (speed < STANDING && moving) {
            val since = slowSince ?: fix.timeMs.also { slowSince = it }
            if (fix.timeMs - since >= STOP_MS) {
                moving = false
                slowSince = null
            }
        } else {
            slowSince = null
        }
    }

    private fun updateHeading(fix: Fix) {
        if (!moving) return forgetCourse()
        val course = fix.course
        if (course != null && (fix.speed ?: 0.0) >= STANDING && (fix.courseAccuracy ?: 0.0) <= MAX_COURSE_ERROR) {
            // Angles can't be averaged as numbers (359 and 1 would give 180), but arrows can.
            val angle = Math.toRadians(course)
            courseEast = courseEast * KEEP + sin(angle)
            courseNorth = courseNorth * KEEP + cos(angle)
            courses++
            lastCourse = fix.timeMs
        }
        if (courses < MIN_COURSES || fix.timeMs - lastCourse > STALE_MS) {
            heading = null
            return
        }
        val angle = Math.toDegrees(atan2(courseEast, courseNorth))
        val current = heading
        // On the border between two directions, stay with the current one.
        if (current == null || abs(Directions.turn(angleOf(current), angle)) > 22.5 + BORDER) heading = Directions.name(angle)
    }

    private fun angleOf(name: String) = (0 until 8).first { Directions.name(it * 45.0) == name } * 45.0

    private fun forgetCourse() {
        courseEast = 0.0
        courseNorth = 0.0
        courses = 0
        heading = null
    }

    companion object {
        /** Worse measurements than this many metres are not worth showing. */
        const val USABLE = 35.0
        const val STALE_MS = 10_000L
        private const val RESTART_MS = 60_000L
        private const val UNKNOWN_SPEED = 1.0
        private const val WALKING = 0.7
        private const val STANDING = 0.4
        private const val STOP_MS = 3_000L
        private const val MIN_SHIFT = 5.0
        private const val KEEP = 0.6
        private const val MIN_COURSES = 2
        private const val MAX_COURSE_ERROR = 60.0
        private const val BORDER = 6.0
    }
}

/** Averages measurements taken while standing still. Precise ones count for more. */
class Average {
    private var grid: Grid? = null
    private var east = 0.0
    private var north = 0.0
    private var weights = 0.0
    private val accuracies = mutableListOf<Double>()
    private var firstMs = 0L
    private var lastMs = 0L

    fun add(fix: Fix) {
        if (fix.accuracy > Tracker.USABLE) return
        if (accuracies.isNotEmpty() && fix.timeMs <= lastMs) return
        val grid = grid ?: Grid(fix.point).also { grid = it; firstMs = fix.timeMs }
        val offset = grid.offset(fix.point)
        val weight = 1 / max(fix.accuracy, 1.0).let { it * it }
        east += offset.east * weight
        north += offset.north * weight
        weights += weight
        accuracies += fix.accuracy
        lastMs = fix.timeMs
    }

    val point: Point? get() = grid?.point(Offset(east / weights, north / weights))
    val seconds get() = ((lastMs - firstMs) / 1000).toInt()
    val done get() = accuracies.size >= 5 && seconds >= SECONDS

    /**
     * The middle one of all. Averaging removes jumps, but not an error that all measurements share,
     * such as reflections from a building, so this does not promise more than they do.
     */
    val accuracy: Double? get() = accuracies.sorted().getOrNull(accuracies.size / 2)

    companion object { const val SECONDS = 10 }
}
