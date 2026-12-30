package app.g1coordinates.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.round

/** Links shared from a phone often leave out the coordinates. These are the clues they do hold. */
object PlaceClues {
    private const val DIGITS = "23456789CFGHJMPQRVWX"
    private val shortCode = Regex("""^([$DIGITS]{4})\+([$DIGITS]{2})([$DIGITS])?(?=[\s,]|$)""")

    /**
     * Roughly where a place is, from Google's id for it. The first half is the number of a cell in S2,
     * a grid that Google lays over the Earth. Of 48 places tried, half were within 150 m and the worst
     * was 7 km off, so this can only confirm something else.
     */
    fun near(id: String): Point? {
        val cell = Regex("""0x([0-9a-fA-F]{1,16}):0x[0-9a-fA-F]+""").matchEntire(id)?.groupValues?.get(1)?.toULongOrNull(16) ?: return null
        val face = (cell shr 61).toInt()
        if (face > 5 || cell == 0uL) return null
        // The rest of the number follows one long winding line (a Hilbert curve) that visits all cells.
        val level = 30 - cell.countTrailingZeroBits() / 2
        var turn = face and 1
        var i = 0L
        var j = 0L
        for (k in 0 until level) {
            val step = ((cell shr (59 - 2 * k)) and 3uL).toInt()
            val square = SQUARES[turn][step]
            i = i * 2 + (square shr 1)
            j = j * 2 + (square and 1)
            turn = turn xor TURNS[step]
        }
        val size = (1L shl level).toDouble()
        val u = flatten((i + 0.5) / size)
        val v = flatten((j + 0.5) / size)
        val (x, y, z) = when (face) {
            0 -> Triple(1.0, u, v)
            1 -> Triple(-u, 1.0, v)
            2 -> Triple(-u, -v, 1.0)
            3 -> Triple(-1.0, -v, -u)
            4 -> Triple(v, -1.0, -u)
            else -> Triple(v, u, -1.0)
        }
        return Point(atan2(z, hypot(x, y)) * 180 / PI, atan2(y, x) * 180 / PI)
    }

    private val SQUARES = arrayOf(intArrayOf(0, 1, 3, 2), intArrayOf(0, 2, 3, 1), intArrayOf(3, 2, 0, 1), intArrayOf(3, 1, 0, 2))
    private val TURNS = intArrayOf(1, 0, 0, 3)
    private fun flatten(s: Double) = if (s >= 0.5) (4 * s * s - 1) / 3 else (1 - 4 * (1 - s) * (1 - s)) / 3

    /**
     * Places without a street address get a plus code, such as "P3R8+725". It says where in a square of
     * one degree a place is, to within a few metres. Which square follows from [near].
     */
    fun plusCode(address: String, near: Point): Point? {
        val (start, end, last) = shortCode.find(address)?.destructured ?: return null
        val code = (start + end).map(DIGITS::indexOf)
        var north = code[0] * 0.05 + code[2] * 0.0025 + code[4] * 0.000125
        var east = code[1] * 0.05 + code[3] * 0.0025 + code[5] * 0.000125
        if (last.isEmpty()) {
            north += 0.000125 / 2
            east += 0.000125 / 2
        } else {
            val cell = DIGITS.indexOf(last)
            north += (cell / 4 + 0.5) * 0.000025
            east += (cell % 4 + 0.5) * 0.00003125
        }
        return Point(round(near.latitude - north) + north, round(near.longitude - east) + east).takeIf { it.valid }
    }

    fun withoutPlusCode(text: String) = text.replace(shortCode, "").trimStart(' ', ',')
}
