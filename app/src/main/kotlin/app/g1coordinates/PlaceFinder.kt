package app.g1coordinates

import android.content.Context
import android.location.Geocoder
import app.g1coordinates.core.MapLinks
import app.g1coordinates.core.Point
import java.net.HttpURLConnection
import java.net.URL

/** Finds where a shared link leads. Needs internet, unlike everything else in the app. */
class PlaceFinder(
    private val lookUp: (address: String) -> Point?,
    private val next: (link: String) -> String? = ::redirect,
) {
    constructor(context: Context) : this({ address -> geocode(context, address) })

    /** [guessed] means that only the address was known, and Android looked up where it is. */
    data class Result(val name: String?, val point: Point?, val guessed: Boolean = false)

    /** Blocking. Throws IOException when offline. */
    fun find(shared: MapLinks.Found): Result {
        shared.point?.let { return Result(shared.name, it) }
        var name = shared.name
        var address = shared.address
        var link = shared.link?.takeIf(MapLinks::isMapLink)
        var hops = 0
        while (link != null && hops++ < MAX_HOPS) {
            val to = next(link)?.let(MapLinks::beyondConsent)?.takeIf(MapLinks::isMapLink) ?: break
            val found = MapLinks.readLink(to)
            name = name ?: found.name
            found.point?.let { return Result(name, it) }
            // Google's own text for the place is more complete than what was shared.
            address = found.address ?: address
            link = to
        }
        Report.add("shared place: no coordinates after $hops steps, address ${if (address == null) "missing" else "known"}")
        return Result(name, address?.let(lookUp), guessed = true)
    }

    private companion object {
        const val MAX_HOPS = 6

        /** Where a page sends its visitors, or null when it is the last one. */
        fun redirect(link: String): String? {
            val connection = URL(link).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                // As a phone, Google would answer with a link that opens its app.
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (X11; Linux x86_64)")
                val code = connection.responseCode
                Report.add("shared place: ${URL(link).host} answers $code")
                if (code !in 300..399) return null
                return connection.getHeaderField("Location")?.let { URL(URL(link), it).toString() }
            } finally {
                connection.disconnect()
            }
        }

        @Suppress("DEPRECATION") // The newer version only differs in not blocking.
        fun geocode(context: Context, address: String): Point? {
            if (!Geocoder.isPresent()) return null
            return Geocoder(context).getFromLocationName(address, 1)?.firstOrNull()?.let { Point(it.latitude, it.longitude) }
        }
    }
}
