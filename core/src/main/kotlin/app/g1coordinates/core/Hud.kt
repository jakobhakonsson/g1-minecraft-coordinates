package app.g1coordinates.core

/** The two lines on the glasses. */
object Hud {
    /** GPS is off by several metres, so the numbers rarely match exactly. */
    const val ARRIVED = 10.0

    private val space = G1Text.width(" ")

    data class Destination(val name: String, val at: Offset)

    fun lines(here: Offset, heading: String?, destination: Destination?): String {
        val rows = listOfNotNull(
            Triple("x ${here.x}", "y ${here.y}", heading.orEmpty()),
            destination?.let {
                Triple("x ${it.at.x}", "y ${it.at.y}", if ((it.at - here).length <= ARRIVED) "${it.name}: here" else it.name)
            },
        )
        // Letters differ in width on the glasses, so columns are made with a measured number of spaces.
        // They have a minimum width to keep the second one from moving with every digit.
        val first = maxOf(G1Text.width("x -888"), rows.maxOf { G1Text.width(it.first) }) + GAP
        val second = maxOf(G1Text.width("y -888"), rows.maxOf { G1Text.width(it.second) }) + GAP
        return rows.joinToString("\n") { (x, y, label) ->
            val numbers = pad(pad(x, first) + y, first + second)
            (numbers + fit(label, G1Text.WIDTH - first - second)).trimEnd()
        }
    }

    private const val GAP = 24

    private fun pad(text: String, width: Int) = text + " ".repeat(((width - G1Text.width(text) + space / 2) / space).coerceAtLeast(1))

    private fun fit(label: String, width: Int): String {
        val clean = G1Text.sanitize(label)
        if (G1Text.width(clean) <= width) return clean
        val end = if (clean.endsWith(": here")) "..: here" else ".."
        val name = clean.removeSuffix(": here")
        return (name.length downTo 0).map { name.take(it).trimEnd() + end }.first { G1Text.width(it) <= width || it == end }
    }
}
