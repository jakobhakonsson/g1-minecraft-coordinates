package app.g1coordinates.core

import java.text.Normalizer

/**
 * Text layout for the G1's built-in font. Glyph widths and the "(width + 1) * 2 pixels" rule were
 * measured by the MentraOS project (Apache-2.0).
 */
object G1Text {
    const val LINES = 5
    const val WIDTH = 488

    private val widths: Map<Char, Int> = buildMap {
        fun put(width: Int, chars: String) = chars.forEach { put(it, width) }
        put(1, "!',.:;il|")
        put(2, " \"()I[]`jÍí")
        put(3, "*/1J\\_rt{}ÎÏîï")
        put(4, "+-<=>EFL^bcdefghknopqsz" + "ÈÉÊËçèéêëôößñó")
        put(5, "$023456789?BCDGHKNOPQRSTUZauvxy" + "ÇÔÙÛÜàùûüÿäÖâáÑúÓÚ")
        put(6, "#%AVXYÀÂŸÄÁ")
        put(7, "&@MWmw~")
        // The rest of the Latin letters in firmware 1.5.6.
        put(1, "ı")
        put(2, "ĳÌì")
        put(3, "łřťț")
        put(4, "ĲšžòõþćčĘęĚěğńňśşźżșő")
        put(5, "ẞŠŽÐÒÕÞãåðøýąĆČĎĞŁŃŇŘŚŞŤŮůŹŻăȘȚŐŰű")
        put(6, "ÃÅØÝĄďĂ")
        put(8, "Ææ")
        // Cyrillic in firmware 1.5.6.
        put(1, "і")
        put(2, "Іїј")
        put(3, "Ї")
        put(4, "ГЃЈгѓґкќпџ")
        put(5, "ҐЕЁКЌПРЅабвеёзийлнорстхчцьѕєэћяђ")
        put(6, "БВЗИЙЛНОСТУЎХЧЦЏЬЄЭЯджмуўфшщыъю")
        put(7, "АДЫЋ")
        put(8, "ЖМФШЪЮЂњ")
        put(9, "Щљ")
        put(10, "Њ")
        put(12, "Љ")
    }
    private const val UNKNOWN_WIDTH = 6

    private val replacements = mapOf(
        '\u2018' to "'", '\u2019' to "'", '\u201C' to "\"", '\u201D' to "\"", '\u201E' to "\"",
        '\u2013' to "-", '\u2014' to "-", '\u2026' to "...", '\u00A0' to " ", '\u20AC' to "EUR ",
        // Letters without a glyph that don't come apart into a plain letter and an accent.
        '\u0111' to "d", '\u0110' to "\u00D0", '\u0127' to "h", '\u0126' to "H", '\u0153' to "oe", '\u0152' to "OE",
    )

    fun width(text: String): Int = text.sumOf { ((widths[it] ?: UNKNOWN_WIDTH) + 1) * 2 }

    /** Replaces characters that the glasses may not have in their font. */
    fun sanitize(text: String): String = buildString {
        for (c in Normalizer.normalize(text, Normalizer.Form.NFC)) {
            val replacement = replacements[c]
            when {
                replacement != null -> append(replacement)
                c in widths -> append(c)
                c.isWhitespace() -> append(' ')
                else -> append(Normalizer.normalize(c.toString(), Normalizer.Form.NFD).filter { it in widths })
            }
        }
    }.replace(Regex(" +"), " ").trim()

    fun wrap(text: String, maxWidth: Int = WIDTH): List<String> {
        val out = mutableListOf<String>()
        var line = ""
        for (word in sanitize(text).split(' ').filter { it.isNotEmpty() }) {
            val joined = if (line.isEmpty()) word else "$line $word"
            if (width(joined) <= maxWidth) {
                line = joined
                continue
            }
            if (line.isNotEmpty()) out += line
            line = word
            while (width(line) > maxWidth) {
                val fits = (line.length downTo 1).first { it == 1 || width(line.take(it)) <= maxWidth }
                out += line.take(fits)
                line = line.drop(fits)
            }
        }
        if (line.isNotEmpty()) out += line
        return out
    }
}
