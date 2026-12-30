package app.g1coordinates.core

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** Finds a place in text that another app shared, or that someone pasted. */
object MapLinks {
    /** What the text says. [address] can be looked up when there is no [point], and is [near] a point. */
    data class Found(
        val name: String? = null, val point: Point? = null, val link: String? = null, val address: String? = null, val near: Point? = null,
    )

    private const val NUMBER = """[-+]?\d{1,3}(?:\.\d+)?"""
    private val url = Regex("""https?://\S+""")
    private val pair = Regex("""^\s*\(?\s*($NUMBER)\s*°?\s*([NSns])?\s*[,;\s]\s*($NUMBER)\s*°?\s*([EWew])?\s*\)?\s*$""")
    private val pin = Regex("""!3d($NUMBER)!4d($NUMBER)""")
    /** Stops on a route have east before north. */
    private val stop = Regex("""!1d($NUMBER)!2d($NUMBER)""")
    private val view = Regex("""/@($NUMBER),($NUMBER)""")
    private val plain = Regex("""^(?:loc:)?($NUMBER),\s*($NUMBER)(?:\((.*)\))?$""")
    private val dms = Regex(
        """(\d{1,3})°\s*(\d{1,2})['′]\s*(\d{1,2}(?:\.\d+)?)["″]\s*([NS])[\s,]+(\d{1,3})°\s*(\d{1,2})['′]\s*(\d{1,2}(?:\.\d+)?)["″]\s*([EW])""",
    )

    fun read(text: String): Found {
        val link = url.find(text)?.value?.trimEnd('.', ',', ')')
        val words = (if (link == null) text else text.replace(link, " ")).lines().map { it.trim() }.filter { it.isNotEmpty() }
        coordinates(text.trim())?.let { return Found(point = it) }
        if (link == null) return geo(text.trim()) ?: Found()
        val inText = words.firstNotNullOfOrNull(::coordinates)
        val named = words.filter { coordinates(it) == null }
        val name = named.firstOrNull()?.take(MAX_NAME)
        val fromLink = readLink(link)
        return Found(
            name = name ?: fromLink.name,
            point = inText ?: fromLink.point,
            link = link,
            address = fromLink.address ?: named.joinToString(", ").ifEmpty { null },
            near = fromLink.near,
        )
    }

    /** "52.3702, 4.8952", or degrees, minutes and seconds as Google Maps writes them. */
    fun coordinates(text: String): Point? {
        dms.find(text)?.destructured?.let { (a, b, c, ns, d, e, f, ew) ->
            fun value(d: String, m: String, s: String) = d.toDouble() + m.toDouble() / 60 + s.toDouble() / 3600
            return Point(value(a, b, c) * if (ns == "S") -1 else 1, value(d, e, f) * if (ew == "W") -1 else 1).takeIf { it.valid }
        }
        val (a, ns, b, ew) = pair.find(text)?.destructured ?: return null
        // "12 34" is more likely a house number than a place in the desert.
        if ('.' !in a || '.' !in b) return null
        return Point(a.toDouble() * if (ns.equals("S", true)) -1 else 1, b.toDouble() * if (ew.equals("W", true)) -1 else 1).takeIf { it.valid }
    }

    /** Reads a full Google Maps address, without going online. */
    fun readLink(link: String): Found {
        val uri = uri(link)
        val path = decode(uri?.rawPath ?: link)
        val query = query(uri)
        val place = Regex("""/maps/place/([^/]+)""").find(path)?.groupValues?.get(1)?.trim()
        val wanted = listOf("q", "query", "destination", "daddr", "ll").firstNotNullOfOrNull { key -> query[key]?.ifBlank { null } }
        val inQuery = wanted?.let { plain.find(it.trim()) }
        // The pin comes first: "/@" is only the middle of the map, which can be somewhere else.
        val point = pin.findAll(link.let(::decode)).lastOrNull()?.let(::point)
            ?: (if ("/maps/dir/" in path) stop.findAll(path).lastOrNull() else null)
                ?.let { Point(it.groupValues[2].toDouble(), it.groupValues[1].toDouble()) }?.takeIf { it.valid }
            ?: inQuery?.let(::point)
            ?: place?.let(::coordinates)
        val route = Regex("""/maps/dir/(.+?)/(?:@|data=|am=)""").find(path)?.groupValues?.get(1)?.substringAfterLast('/')
        val address = place ?: wanted?.takeIf { inQuery == null }
        val id = Regex("""!1s(0x[0-9a-fA-F]+:0x[0-9a-fA-F]+)""").findAll(path).lastOrNull()?.groupValues?.get(1) ?: query["ftid"]
        val near = id?.let(PlaceClues::near)
        val isPlace = place != null || wanted != null
        return Found(
            name = (address ?: route)?.takeIf { coordinates(it) == null }?.let(PlaceClues::withoutPlusCode)?.substringBefore(",")?.take(MAX_NAME)?.ifEmpty { null },
            // A link to a bare piece of map has nothing better than its middle.
            point = point
                ?: if (near != null && address != null) PlaceClues.plusCode(address, near) else null
                ?: if (isPlace) null else view.find(path)?.let(::point),
            link = link,
            address = address,
            near = near,
        )
    }

    /** Only links of map services are opened. */
    fun isMapLink(link: String): Boolean {
        val uri = uri(link) ?: return false
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme == "https" &&
            (host == "maps.app.goo.gl" || host == "goo.gl" || Regex("""(?:www\.|maps\.|consent\.)?google\.(?:com|[a-z]{2}|com?\.[a-z]{2})""").matches(host))
    }

    /** Google first asks visitors in Europe about cookies. The page they were on their way to is in the address. */
    fun beyondConsent(link: String): String {
        val uri = uri(link) ?: return link
        if (uri.host?.startsWith("consent.") != true) return link
        return query(uri)["continue"] ?: link
    }

    private fun geo(text: String): Found? {
        if (!text.startsWith("geo:", ignoreCase = true)) return null
        val body = text.drop(4)
        val q = Regex("""[?&]q=([^&]+)""").find(body)?.groupValues?.get(1)?.let(::decode)
        val match = q?.let { plain.find(it) }
        val main = plain.find(body.substringBefore('?').substringBefore(';'))?.let(::point)?.takeIf { it != Point(0.0, 0.0) }
        return Found(name = match?.groupValues?.get(3)?.ifEmpty { null }, point = match?.let(::point) ?: main, address = q.takeIf { match == null })
    }

    private fun point(match: MatchResult) =
        Point(match.groupValues[1].toDouble(), match.groupValues[2].toDouble()).takeIf { it.valid }

    private fun query(uri: URI?) = uri?.rawQuery.orEmpty().split('&').filter { '=' in it }
        .associate { it.substringBefore('=') to decode(it.substringAfter('=')) }

    /** Google leaves some characters in its links that Java does not accept. */
    private fun uri(link: String) = runCatching {
        URI(link.replace(Regex("""[^\x21-\x7E]|["<>\\^`{|}]""")) { URLEncoder.encode(it.value, "UTF-8") })
    }.getOrNull()

    private fun decode(text: String) = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)

    const val MAX_NAME = 40
}
