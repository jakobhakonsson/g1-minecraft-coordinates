package app.g1coordinates

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import app.g1coordinates.core.Point
import kotlin.math.atan2

/** Where the top of the phone points, in degrees clockwise from true north. */
class Compass(context: Context, private val onTurn: (degrees: Float, trusted: Boolean) -> Unit) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val rotation: Sensor? = manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val magnet: Sensor? = manager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val matrix = FloatArray(9)
    private var east = 0f
    private var north = 0f
    private var trusted = true

    /** The needle of a compass points to magnetic north, which is some degrees beside true north. */
    var declination = 0f
        private set

    val exists get() = rotation != null

    fun start() {
        east = 0f
        north = 0f
        rotation?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        magnet?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    fun stop() = manager.unregisterListener(this)

    fun at(point: Point) {
        declination = GeomagneticField(
            point.latitude.toFloat(), point.longitude.toFloat(), 0f, System.currentTimeMillis(),
        ).declination
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        if (sensor.type == Sensor.TYPE_MAGNETIC_FIELD) trusted = accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        val (toEast, toNorth) = forward(matrix)
        // Smooth the arrow and not the angle, which jumps from 359 to 0.
        east += SMOOTH * (toEast - east)
        north += SMOOTH * (toNorth - north)
        val degrees = Math.toDegrees(atan2(east, north).toDouble()).toFloat() + declination
        onTurn((degrees + 360) % 360, trusted)
    }

    companion object {
        private const val SMOOTH = 0.25f

        /**
         * The columns of the matrix are the phone's own axes, as seen from the Earth (east, north, up).
         * Flat in the hand, the top edge points forward. Held upright, the back does. In between, both
         * do, so their sum works at any tilt.
         */
        fun forward(m: FloatArray) = Pair(m[1] - m[2], m[4] - m[5])
    }
}
