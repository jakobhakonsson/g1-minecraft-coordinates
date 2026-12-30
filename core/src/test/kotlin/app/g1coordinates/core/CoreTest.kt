package app.g1coordinates.core

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreTest {
    private val home = Point(52.3702, 4.8952)
    private val grid = Grid(home)

    // Coordinates

    @Test fun `x is east and y is north, in metres`() {
        assertEquals(Offset(0.0, 0.0), grid.offset(home))
        // One second of arc north, and one east, at this latitude: 30.9 m and 18.9 m.
        val north = grid.offset(Point(home.latitude + 1 / 3600.0, home.longitude))
        assertEquals(0 to 31, north.x to north.y)
        val east = grid.offset(Point(home.latitude, home.longitude + 1 / 3600.0))
        assertEquals(19 to 0, east.x to east.y)
        assertTrue(grid.offset(Point(home.latitude - 0.01, home.longitude - 0.01)).let { it.x < 0 && it.y < 0 })
    }

    @Test fun `known distances come out right`() {
        // Degree lengths published for WGS84: 110,574 m and 111,320 m at the equator, 111,132 and 78,847 at 45 degrees.
        val equator = Grid(Point(0.0, 0.0)).offset(Point(0.01, 0.01))
        assertEquals(1105.74, equator.north, 0.1)
        assertEquals(1113.20, equator.east, 0.1)
        val middle = Grid(Point(45.0, 0.0)).offset(Point(45.01, 0.01))
        assertEquals(1111.32, middle.north, 0.1)
        assertEquals(788.47, middle.east, 0.1)
    }

    @Test fun `a point survives the way there and back, also at the date line`() {
        val offset = Offset(340.0, -95.0)
        val back = grid.offset(grid.point(offset))
        assertEquals(offset.east, back.east, 1e-6)
        assertEquals(offset.north, back.north, 1e-6)
        assertEquals(222.64, Grid(Point(0.0, 179.999)).offset(Point(0.0, -179.999)).east, 0.1)
    }

    @Test fun `bearings and names`() {
        assertEquals(45.0, Offset(5.0, 5.0).bearing, 1e-9)
        assertEquals(270.0, Offset(-5.0, 0.0).bearing, 1e-9)
        assertEquals(listOf("N", "N", "NE", "S", "NW", "N"), listOf(0.0, 359.0, 30.0, 180.0, 315.0, 22.0).map(Directions::name))
        assertEquals(-20.0, Directions.turn(10.0, 350.0), 1e-9)
    }

    // Tracking

    private fun fix(offset: Offset, second: Int, speed: Double? = 0.0, course: Double? = null, accuracy: Double = 5.0) =
        Fix(grid.point(offset), accuracy, speed, course, 10.0.takeIf { course != null }, second * 1000L)

    private fun Tracker.at() = grid.offset(position!!)

    @Test fun `the numbers hold steady while standing still`() {
        val random = java.util.Random(1)
        val tracker = Tracker()
        val seen = mutableListOf<Pair<Int, Int>>()
        repeat(300) {
            tracker.add(fix(Offset(random.nextGaussian() * 3, random.nextGaussian() * 3), it, 0.05))
            if (it >= 20) seen += tracker.at().let { p -> p.x to p.y }
        }
        assertTrue(seen.distinct().size <= 3, "changed: ${seen.distinct()}")
        assertNull(tracker.heading)
    }

    @Test fun `walking is followed closely, with a heading`() {
        val random = java.util.Random(2)
        val tracker = Tracker()
        repeat(100) {
            val truth = Offset(it * 1.4, 0.0)
            tracker.add(fix(Offset(truth.east + random.nextGaussian() * 2, random.nextGaussian() * 2), it, 1.4, 90 + random.nextGaussian() * 8))
            if (it > 10) {
                assertTrue((tracker.at() - truth).length < 8, "second $it: ${tracker.at()} for $truth")
                assertEquals("E", tracker.heading)
            }
        }
    }

    @Test fun `a turn shows within a few seconds and the heading goes away after stopping`() {
        val tracker = Tracker()
        var second = 0
        repeat(20) { tracker.add(fix(Offset(0.0, it * 1.4), second++, 1.4, 0.0)) }
        assertEquals("N", tracker.heading)
        repeat(5) { tracker.add(fix(Offset(it * 1.4, 28.0), second++, 1.4, 90.0)) }
        assertEquals("E", tracker.heading)
        repeat(5) { tracker.add(fix(Offset(7.0, 28.0), second++, 0.0)) }
        assertNull(tracker.heading)
        assertFalse(tracker.moving)
    }

    @Test fun `walking on after a stop leaves the held position`() {
        val tracker = Tracker()
        repeat(20) { tracker.add(fix(Offset(0.0, 0.0), it)) }
        repeat(15) { tracker.add(fix(Offset(0.0, it * 1.4), 20 + it, 1.4, 0.0)) }
        assertTrue(tracker.at().north > 14, "${tracker.at()}")
    }

    @Test fun `slow drift without a speed still arrives`() {
        val tracker = Tracker()
        repeat(120) { tracker.add(fix(Offset(it * 0.5, 0.0), it, null)) }
        assertTrue(abs(tracker.at().east - 60) < 10, "${tracker.at()}")
    }

    @Test fun `bad measurements are left out and reported as weak`() {
        val tracker = Tracker()
        assertTrue(tracker.weak(0))
        tracker.add(fix(Offset(0.0, 0.0), 0))
        assertFalse(tracker.weak(5_000))
        tracker.add(fix(Offset(400.0, 0.0), 5, accuracy = 120.0))
        assertEquals(0, tracker.at().x)
        assertTrue(tracker.weak(11_000))
        assertEquals(120.0, tracker.accuracy)
    }

    @Test fun `averaging gives a better point than one measurement`() {
        val random = Random(3)
        val average = Average()
        repeat(12) { average.add(fix(Offset(random.nextDouble(-6.0, 6.0), random.nextDouble(-6.0, 6.0)), it)) }
        average.add(fix(Offset(500.0, 0.0), 12, accuracy = 200.0))
        assertTrue(average.done)
        assertTrue(grid.offset(average.point!!).length < 3)
        assertEquals(5.0, average.accuracy)
    }

    // Glasses

    @Test fun `the two lines have aligned columns`() {
        val text = Hud.lines(Offset(120.0, -80.0), "NE", Hud.Destination("Café", Offset(340.0, 95.0))).lines()
        assertEquals(listOf("x 120 y -80 NE", "x 340 y 95 Café"), text.map { it.replace(Regex(" +"), " ") })
        assertEquals(listOf("x 120 y -80", "x 340 y 95"), text.map { it.replace(Regex(" +"), " ").substringBeforeLast(' ') })
        for (mark in listOf("y" to "y", "NE" to "Café")) {
            val a = G1Text.width(text[0].substringBefore(mark.first))
            val b = G1Text.width(text[1].substringBefore(mark.second))
            assertTrue(abs(a - b) <= 6, "$a and $b in $text")
        }
        assertEquals("x 3 y 4", Hud.lines(Offset(3.0, 4.0), null, null).replace(Regex(" +"), " "))
    }

    @Test fun `arriving says here, and long names are cut to the width of the glasses`() {
        val near = Hud.lines(Offset(335.0, 90.0), null, Hud.Destination("Café", Offset(340.0, 95.0)))
        assertTrue(near.endsWith("Café: here"))
        val long = Hud.Destination("The very long name of a museum of modern art", Offset(-12345.0, -12345.0))
        for (here in listOf(Offset(-12000.0, 0.0), Offset(-12345.0, -12345.0)))
            Hud.lines(here, "NW", long).lines().forEach { assertTrue(G1Text.width(it) <= G1Text.WIDTH, it) }
        assertTrue(Hud.lines(long.at, null, long).endsWith("..: here"))
    }

    @Test fun `head movements are recognised`() {
        fun event(vararg bytes: Int) = G1Protocol.headUp(ByteArray(bytes.size) { bytes[it].toByte() })
        assertEquals(true, event(0xF5, 2))
        assertEquals(false, event(0xF5, 3, 0))
        assertNull(event(0xF5, 1))
        assertNull(event(0x4E, 2))
        assertNull(event(0xF5))
    }

    // Shared places

    @Test fun `coordinates as people write them`() {
        assertEquals(Point(52.3702, 4.8952), MapLinks.read("52.3702, 4.8952").point)
        assertEquals(Point(-33.8568, 151.2153), MapLinks.read(" (-33.8568,151.2153) ").point)
        assertEquals(Point(-33.8568, -70.5), MapLinks.read("33.8568 S, 70.5 W").point)
        val dms = MapLinks.read("52°22'12.7\"N 4°53'42.7\"E").point!!
        assertEquals(52.370194, dms.latitude, 1e-5)
        assertEquals(4.895194, dms.longitude, 1e-5)
        for (text in listOf("", "Café", "12 34", "95.5, 4.1", "Main Street 12, 1011 Amsterdam")) assertNull(MapLinks.read(text).point, text)
    }

    @Test fun `a shared place keeps its name and short link`() {
        val found = MapLinks.read("Café de Jaren\nNieuwe Doelenstraat 20, Amsterdam\nhttps://maps.app.goo.gl/AbC123xyz?g_st=ac")
        assertEquals("Café de Jaren", found.name)
        assertEquals("https://maps.app.goo.gl/AbC123xyz?g_st=ac", found.link)
        assertEquals("Café de Jaren, Nieuwe Doelenstraat 20, Amsterdam", found.address)
        assertNull(found.point)
        assertTrue(MapLinks.isMapLink(found.link!!))
    }

    @Test fun `the pin wins over the middle of the map`() {
        val link = "https://www.google.com/maps/place/Caf%C3%A9+de+Jaren/@52.36,4.88,17z/data=!3m1!4b1!4m6!3m5!1s0x47c609:0x1!8m2!3d52.3677!4d4.8953!16s"
        val found = MapLinks.readLink(link)
        assertEquals(Point(52.3677, 4.8953), found.point)
        assertEquals("Café de Jaren", found.name)
        assertEquals(Point(52.36, 4.88), MapLinks.readLink("https://www.google.com/maps/@52.36,4.88,17z").point)
    }

    @Test fun `a place without coordinates gives its address, not the middle of the map`() {
        val found = MapLinks.readLink("https://www.google.com/maps/place/Caf%C3%A9+de+Jaren,+Nieuwe+Doelenstraat+20/@52.36,4.88,17z/data=!4m2!3m1!1s0x47:0x1")
        assertNull(found.point)
        assertEquals("Café de Jaren, Nieuwe Doelenstraat 20", found.address)
        assertEquals("Café de Jaren", found.name)
    }

    @Test fun `other link forms`() {
        assertEquals(Point(52.36, 4.88), MapLinks.readLink("https://maps.google.com/?q=52.36,4.88").point)
        assertEquals(Point(52.36, 4.88), MapLinks.readLink("https://www.google.com/maps/search/?api=1&query=52.36%2C4.88").point)
        assertEquals("Dam Square", MapLinks.readLink("https://www.google.com/maps?q=Dam+Square").address)
        assertEquals(MapLinks.Found("Home", Point(52.36, 4.88)), MapLinks.read("geo:0,0?q=52.36,4.88(Home)"))
        val pin = MapLinks.readLink("https://www.google.com/maps/place/52%C2%B022'12.7%22N+4%C2%B053'42.7%22E/data=!4m2")
        assertNotNull(pin.point)
        assertNull(pin.name)
    }

    @Test fun `the cookie question is stepped over and strange links are refused`() {
        val asked = "https://consent.google.com/m?continue=https://www.google.com/maps/place/Dam/data%3D!3d52.373!4d4.8926&gl=NL"
        val link = MapLinks.beyondConsent(asked)
        assertEquals(Point(52.373, 4.8926), MapLinks.readLink(link).point)
        assertTrue(MapLinks.isMapLink("https://www.google.nl/maps/place/Dam"))
        for (bad in listOf("https://evil.example/maps", "http://maps.app.goo.gl/x", "https://google.com.evil.example/", "file:///etc/hosts"))
            assertFalse(MapLinks.isMapLink(bad), bad)
    }

    @Test fun `text is split into packets that fit`() {
        val packets = G1Protocol.text("é".repeat(200), 1)
        assertTrue(packets.size > 1 && packets.all { it.size <= 189 })
        assertEquals("é".repeat(200) + "\n", packets.flatMap { it.drop(9) }.toByteArray().decodeToString())
    }

    // Real links, as Google answered on 2026-12-30.

    @Test fun `the id of a place says roughly where it is`() {
        for ((id, truth) in listOf(
            "0x4652531c98c88a69:0xe671ef5e7dd8fd4e" to Point(55.6874652, 12.5767806), // Copenhagen
            "0x3442aa2161bff4eb:0x9c6faff365e98178" to Point(25.0140156, 121.542539), // Taipei
            "0x808e4174e0eafc51:0x13397e072d0f2a67" to Point(37.0003748, -122.0631966), // Santa Cruz
        )) assertTrue(Grid(truth).offset(PlaceClues.near(id)!!).length < 100, "$id: ${PlaceClues.near(id)}")
        for (bad in listOf("", "0x0:0x1", "0xffffffffffffffff:0x1", "12:34")) assertNull(PlaceClues.near(bad), bad)
    }

    @Test fun `a link from an iPhone and one from Android give name, address and rough place`() {
        val iphone = MapLinks.readLink("https://maps.google.com?q=Casa+Viva+Tarragona,+Carrer+de+la+Uni%C3%B3,+34,+36,+43001+Tarragona&ftid=0x12a3fcd5457390ed:0x811dd55ed844569f&hl=en-RU&g_st=ic")
        assertEquals("Casa Viva Tarragona", iphone.name)
        assertNull(iphone.point)
        assertTrue(Grid(Point(41.1189, 1.2445)).offset(iphone.near!!).length < 8000, "${iphone.near}")
        val android = MapLinks.readLink("https://www.google.com/maps/place/Flowercraft,+550+Bayshore+Blvd,+San+Francisco,+CA+94124/data=!4m2!3m1!1s0x808f7e567410f1a1:0x2b5087ab64f95ad4!18m1!1e1?utm_source=mstt_1&entry=gps")
        assertEquals("Flowercraft, 550 Bayshore Blvd, San Francisco, CA 94124", android.address)
        assertTrue(Grid(Point(37.7415, -122.4070)).offset(android.near!!).length < 8000, "${android.near}")
    }

    @Test fun `a plus code gives the exact place`() {
        // The example in Google's own documentation: 8FVC9G8F+6X is 47.365562, 8.524813.
        val zurich = PlaceClues.plusCode("9G8F+6X Zurich", Point(47.4, 8.6))!!
        assertTrue(Grid(zurich).offset(Point(47.365562, 8.524813)).length < 10, "$zurich")
        // Also with the nearest square across a whole degree.
        assertTrue(Grid(zurich).offset(PlaceClues.plusCode("9G8F+6X", Point(46.9, 8.1))!!).length < 1)
        val link = MapLinks.readLink("https://www.google.com/maps/place/P3R8%2B725+Maystro+delivery,+Carte+chemin,+B%C3%A9ja%C3%AFa/data=!4m2!3m1!1s0x12f2cd00227a0193:0xfd9e9e587b480fd2?utm_source=mstt_1")
        assertEquals("Maystro delivery", link.name)
        assertTrue(Grid(Point(36.74, 5.06)).offset(link.point!!).length < 8000, "${link.point}")
        assertNull(PlaceClues.plusCode("Café 12, Amsterdam", Point(52.0, 4.0)))
    }

    @Test fun `a route gives where it ends`() {
        val one = MapLinks.readLink("https://www.google.com/maps/dir/38.6780319,27.298603/Lucky+Duck/data=!4m12!4m11!1m1!4e1!1m5!1m4!1s0x14b99d2ac383e403:0x7fc987ebbf458f9a!8m2!3d38.6162379!4d27.398239!2m1!11b1!3e0")
        assertEquals("Lucky Duck" to Point(38.6162379, 27.398239), one.name to one.point)
        val two = MapLinks.readLink("https://www.google.com/maps/dir/A/B/@37.8,-122.2,18z/data=!4m14!1m5!1m1!1s0x80857c2fafbe5a3b:0x1!2m2!1d-122.256305!2d37.867!1m5!1m1!1s0x80857c25fe7be631:0x2!2m2!1d-122.2596!2d37.8692")
        assertEquals("B" to Point(37.8692, -122.2596), two.name to two.point)
    }

    @Test fun `characters that Google leaves in its links are no problem`() {
        val found = MapLinks.readLink("https://www.google.com/maps/place/SPACE+UP+|+Coworking/data=!3d41.1!4d1.2")
        assertEquals("SPACE UP | Coworking" to Point(41.1, 1.2), found.name to found.point)
        assertTrue(MapLinks.isMapLink("https://www.google.com/maps/place/SPACE+UP+|+Café"))
    }
}
