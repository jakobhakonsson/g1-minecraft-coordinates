package app.g1coordinates

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import kotlin.math.min

/** A compass in thin lines, with the coordinates in the middle. The dial turns, so N on it is north. */
class CompassView(context: Context, attributes: AttributeSet?) : View(context, attributes) {
    private val dp = resources.displayMetrics.density
    private val ink = MaterialColors.getColor(this, MaterialR.attr.colorOnSurface)
    private val soft = MaterialColors.getColor(this, MaterialR.attr.colorOutline)
    private val faint = MaterialColors.getColor(this, MaterialR.attr.colorOutlineVariant)
    private val green = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val thin = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val path = Path()

    /** Where the top of the phone points, or null when unknown. North is up then. */
    var turn: Float? = null
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Direction of the dot, in degrees clockwise from north. */
    var target: Float? = null
        set(value) { if (field != value) { field = value; invalidate() } }

    var x: String = ""
        private set
    var y: String = ""
        private set
    private var below = ""

    fun setText(x: String, y: String, below: String) {
        if (x == this.x && y == this.y && below == this.below) return
        this.x = x
        this.y = y
        this.below = below
        contentDescription = listOf(x, y, below).filter { it.isNotEmpty() }.joinToString(", ")
        invalidate()
    }

    /** As wide as the screen allows, with room left above and below. */
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        setMeasuredDimension(width, min(width, (resources.displayMetrics.heightPixels * 0.42f).toInt()))
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f - 14 * dp

        // Fixed: the mark that shows where the phone points.
        line.color = green
        line.strokeWidth = 1.8f * dp
        path.rewind()
        path.moveTo(cx - 6 * dp, cy - radius - 12 * dp)
        path.lineTo(cx, cy - radius - 3 * dp)
        path.lineTo(cx + 6 * dp, cy - radius - 12 * dp)
        path.close()
        canvas.drawPath(path, line)

        canvas.save()
        canvas.rotate(-(turn ?: 0f), cx, cy)
        line.color = soft
        line.strokeWidth = 1.2f * dp
        canvas.drawCircle(cx, cy, radius, line)
        for (degrees in 0 until 360 step 6) {
            canvas.save()
            canvas.rotate(degrees.toFloat(), cx, cy)
            val long = degrees % 30 == 0
            line.color = if (long) ink else faint
            canvas.drawLine(cx, cy - radius + 6 * dp, cx, cy - radius + (if (long) 15 else 11) * dp, line)
            // The x and y axes, with room for the numbers.
            if (degrees % 90 == 0) {
                line.color = faint
                canvas.drawLine(cx, cy - radius * 0.70f + 6 * dp, cx, cy - radius * 0.56f, line)
            }
            canvas.restore()
        }
        text.typeface = thin
        text.textSize = min(20 * dp, radius * 0.16f)
        for ((name, degrees) in listOf("N" to 0f, "E" to 90f, "S" to 180f, "W" to 270f)) {
            canvas.save()
            canvas.rotate(degrees, cx, cy)
            // Letters stay upright while the dial turns.
            val height = cy - radius + 30 * dp
            canvas.rotate((turn ?: 0f) - degrees, cx, height)
            text.color = if (name == "N") green else ink
            canvas.drawText(name, cx, height + 7 * dp, text)
            canvas.restore()
        }
        target?.let {
            canvas.save()
            canvas.rotate(it, cx, cy)
            fill.color = MaterialColors.getColor(this, MaterialR.attr.colorSurface)
            canvas.drawCircle(cx, cy - radius, 10 * dp, fill)
            fill.color = green
            canvas.drawCircle(cx, cy - radius, 6.5f * dp, fill)
            canvas.restore()
        }
        canvas.restore()

        text.color = ink
        val large = min(40 * dp, radius * 0.27f)
        text.textSize = large
        val widest = maxOf(text.measureText(x), text.measureText(y))
        if (widest > radius) text.textSize = large * radius / widest
        canvas.drawText(x, cx, cy - large * 0.15f, text)
        canvas.drawText(y, cx, cy + large * 0.9f, text)
        text.color = green
        text.textSize = min(15 * dp, radius * 0.13f)
        canvas.drawText(below, cx, cy + large * 1.5f, text)
    }
}
