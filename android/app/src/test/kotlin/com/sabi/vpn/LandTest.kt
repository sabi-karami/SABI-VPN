package com.sabi.vpn

import com.sabi.vpn.ui.LandShape
import com.sabi.vpn.ui.countryName
import com.sabi.vpn.ui.townKey
import com.sabi.vpn.ui.tv.homeFrame
import com.sabi.vpn.ui.tv.pinSaid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The pictures of the countries the television shows, as they are shipped. */
class LandTest {
    private val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
    private val lands by lazy {
        File(assets, "land/places.txt").readLines().filter { it.isNotBlank() }.associate { LandShape.read(it)!! }
    }

    @Test fun townsAreFoundHoweverTheyAreWritten() {
        assertEquals("saopaulo", townKey("São Paulo"))
        assertEquals("frankfurtammain", townKey("Frankfurt am Main"))
        val (code, s) = LandShape.read("de 1000 1200|berlin 700 300|frankfurt 250 600")!!
        assertEquals("de", code)
        assertEquals(0.7f to 0.3f, s.town("Berlin"))
        assertEquals(0.25f to 0.6f, s.town("Frankfurt #12"))
        assertEquals(0.25f to 0.6f, s.town("Frankfurt - Süd"))
        assertEquals(0.7f to 0.3f, s.town("Fake Berlin"))
        assertNull(s.town("Atlantis"))
        assertNull(s.town(""))
        assertNull(LandShape.read("not a line"))
    }

    /** Every country with a flag is one a provider may have. */
    @Test fun everyCountryHasItsLand() {
        val flags = File(assets, "flags").list()!!.filter { it.endsWith(".webp") }.map { it.take(2) }
        assertEquals(emptyList<String>(), (flags + "ir").filter { c ->
            c !in lands || !File(assets, "land/$c.day.webp").isFile || !File(assets, "land/$c.night.webp").isFile })
    }

    /** The towns there were servers in when this was made: a pin in the wrong place, or none, starts here. */
    @Test fun theProvidersTownsAreOnThem() {
        val towns = javaClass.getResource("/towns.txt")!!.readText().lines().filter { it.isNotBlank() }
        // Alaska and Hawaii are not on the picture of the United States: nothing is marked for them.
        val off = listOf("us Anchorage", "us Honolulu")
        val lost = towns.filter { val (code, name) = it.split(' ', limit = 2); lands[code]?.town(name) == null }
        assertEquals(off, lost)
    }

    /** Left of the words nothing is marked, and nothing off the screen. */
    @Test fun aTownIsNeverUnderTheWords() {
        for ((code, s) in lands) for (x in listOf(0f, 0.3f, 1f)) for (y in listOf(0.05f, 0.5f, 0.95f)) {
            val p = homeFrame(s, x to y).at(x to y)
            assertTrue("$code at $x, $y stands at ${p.x}, ${p.y}", p.x >= (if (p.y > 205f) 547f else 359f) && p.x <= 985f)
        }
    }

    /** At the town in two words, and only what is so: a certificate that does not verify is neither. */
    @Test fun thePinSaysWhyInTwoWords() {
        assertEquals("no answer", pinSaid("all-refused: 1 timed out"))
        assertEquals("no answer", pinSaid("all-refused: 1 hung up"))
        assertEquals("refused", pinSaid("turned-away: 1 of 1 NordVPN exits refused, until 1798300000"))
        assertEquals("refused", pinSaid("credentials-refused: every server"))
        assertEquals("", pinSaid("all-refused: 1 bad certificate"))
        assertEquals("", pinSaid("all-refused: 1 no internet"))
        assertEquals("", pinSaid("cancelled"))
    }

    @Test fun aCountryKnowsItsName() = lands.keys.forEach { assertNotNull(countryName(it)); assertTrue(it, countryName(it).length > 2) }
}
