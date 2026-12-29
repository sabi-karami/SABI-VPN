package com.sabi.vpn

import com.sabi.vpn.data.City
import com.sabi.vpn.data.Country
import com.sabi.vpn.data.Exit
import com.sabi.vpn.data.Mode
import com.sabi.vpn.data.mayConnectOnOpen
import com.sabi.vpn.data.nextPick
import com.sabi.vpn.data.starPick
import com.sabi.vpn.ui.isChosen
import com.sabi.vpn.ui.refusalSaid
import com.sabi.vpn.ui.tv.byAnswer
import com.sabi.vpn.ui.tv.cityMeant
import com.sabi.vpn.ui.tv.townsOf
import com.sabi.vpn.ui.tv.PROTON_PER_CITY
import com.sabi.vpn.ui.tv.perCityStep
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvTest {
    @After fun phoneAgain() { Device.tv = false }

    private fun exit(file: String, ok: Boolean?, ms: Int?, city: String = "") =
        Exit(file, city, city, "", "surfshark", file, "", ok, ms, "")

    /** Chosen by hand, off these times: what answered on top, what did not at the bottom. */
    @Test fun whatAnsweredFirstIsFirst() = assertEquals(listOf("b", "a", "d", "c", "e"), byAnswer(listOf(
        exit("e", false, null), exit("a", true, 90), exit("c", null, null, "Rotterdam"),
        exit("b", true, 31), exit("d", null, null, "Amsterdam"))).map { it.file })

    /** A server whose address changed is the same server; one that is gone gives way to its neighbours. */
    @Test fun aStarGoesWhereItWasLastUsed() {
        fun exit(file: String, host: String, ok: Boolean?, ms: Int?) =
            Exit(file, "nl/ams", "Amsterdam", "", "surfshark", host, "", ok, ms, "")
        val all = listOf(exit("a", "h1", null, null), exit("b", "h2", true, 90), exit("c", "h3", true, 40),
            exit("d", "h4", false, 5))
        assertEquals("a", starPick(all, listOf("surfshark", "h1", "nl/ams"))?.file)
        // Its address moved out of the list: another of the same provider's.
        assertEquals("c", starPick(all, listOf("surfshark", "gone", "nl/ams"))?.file)
        // None chosen by hand there, or none of that provider's left: the country itself.
        assertNull(starPick(all, null))
        assertNull(starPick(all, listOf("nordvpn", "h9", "nl/ams")))
    }

    private fun country(vararg cities: Pair<String, String>) = Country("de", "Germany", listOf("Deutschland"), cities.map { (code, name) ->
        City(code, "de", name, "", 1, 0, 0, null, null, null, null, emptyMap()) },
        cities.size, emptyMap(), 0, 0, null, emptyMap(), emptyMap(), emptyMap())

    /** The city with the quickest server first, and each city's servers in the same order. */
    @Test fun citiesComeByTheirQuickestServer() {
        val towns = townsOf(country("de/frankfurt" to "Frankfurt"), byAnswer(listOf(exit("a", true, 90, "Frankfurt"),
            exit("b", true, 20, "Bad Homburg"), exit("c", true, 30, "Frankfurt"), exit("d", false, null, "Berlin"))))
        assertEquals(listOf("de/badhomburg", "de/frankfurt", "de/berlin"), towns.map { it.code })
        assertEquals(listOf("c", "a"), towns[1].servers.map { it.file })
    }

    /** Frankfurt searched for and OK pressed is Frankfurt, not all of Germany. */
    @Test fun aSearchedCityIsWhatIsConnectedTo() {
        val c = country("de/frankfurt" to "Frankfurt", "de/berlin" to "Berlin")
        assertEquals("de/frankfurt", cityMeant(c, "frank")?.code)
        assertNull(cityMeant(c, "ger"))
        assertNull(cityMeant(c, "deu"))
        assertNull(cityMeant(c, ""))
    }

    @Test fun aTvConnectsToWhatWasChosen() {
        assertTrue(listOf("de", "de/frankfurt", "file:de-fra.x.ovpn").all(::isChosen))
        assertFalse(isChosen("auto") || isChosen(""))
    }

    @Test fun theChoiceGoesWithTheServer() {
        fun at(file: String, provider: String, host: String, city: String, ms: Int?) =
            Exit(file, city, city, "", provider, host, "", if (ms == null) null else true, ms, "")
        val now = listOf(at("a", "firefox", "h1", "ber", 90), at("b", "firefox", "h2", "ber", 20),
            at("c", "firefox", "h3", "fra", 5), at("d", "nordvpn", "h1", "ber", 1))
        assertEquals("a", nextPick(now, "firefox", "h1", "ber")?.file)
        assertEquals("b", nextPick(now, "firefox", "gone", "ber")?.file)
        assertEquals("c", nextPick(now, "firefox", "gone", "muc")?.file)
        assertEquals("b", nextPick(now, "firefox", "", "ber")?.file)
        assertEquals(null, nextPick(now, "proton", "h1", "ber"))
    }

    @Test fun serversPerCityStepAndStopAtTheEnds() {
        assertEquals(20, perCityStep(10, 1))
        assertEquals(5, perCityStep(5, -1))
        assertEquals(0, perCityStep(50, 1))
        assertEquals(0, perCityStep(0, 1))
        assertEquals(50, perCityStep(0, -1))
        assertEquals(50, perCityStep(37, 0))
        assertEquals(5, perCityStep(3, 1, PROTON_PER_CITY))
        assertEquals(1, perCityStep(1, -1, PROTON_PER_CITY))
        assertEquals(50, perCityStep(50, 1, PROTON_PER_CITY))
    }

    /** Only a line that is not up yet is tried again; an account is never knocked on early, or twice. */
    @Test fun atTheStartOnlyTheLineIsWaitedFor() {
        assertEquals(10_000L, BootReceiver.again("all-refused: 3 no internet", 1, 100))
        assertEquals(null, BootReceiver.again("all-refused: 3 no internet", 6, 100))
        assertEquals(null, BootReceiver.again("all-refused: 2 timed out, 1 no internet", 1, 100))
        assertEquals(65_000L, BootReceiver.again("turned-away: 1 of 1 NordVPN exits until 160", 1, 100))
        assertEquals(null, BootReceiver.again("turned-away: 1 of 1 NordVPN exits until 160", 2, 100))
        assertEquals(null, BootReceiver.again("credentials-refused", 1, 100))
    }

    /** Opening the app connects from rest, and never knocks on an account that was just turned away. */
    @Test fun openingConnectsOnlyFromRest() {
        assertTrue(mayConnectOnOpen(Mode.OFF, "", 100))
        assertFalse(mayConnectOnOpen(Mode.ON, "", 100))
        assertFalse(mayConnectOnOpen(Mode.BUSY, "", 100))
        assertTrue(mayConnectOnOpen(Mode.FAIL, "all-refused: 3 no internet", 100))
        assertFalse(mayConnectOnOpen(Mode.FAIL, "credentials-refused", 100))
        assertFalse(mayConnectOnOpen(Mode.FAIL, "turned-away: 1 of 1 NordVPN exits until 160", 100))
        assertTrue(mayConnectOnOpen(Mode.FAIL, "turned-away: 1 of 1 NordVPN exits until 160", 160))
    }

    @Test fun aTvIsNotCalledAPhone() {
        assertTrue(refusalSaid("all-refused: 3 no internet").startsWith("This phone"))
        Device.tv = true
        assertTrue(refusalSaid("all-refused: 3 no internet").startsWith("This TV"))
        assertFalse(refusalSaid("all-refused: 3 no internet").contains("mobile data"))
        assertTrue(refusalSaid("all-refused: 1 blocked on this phone").contains("this TV"))
    }

    @Test
    fun aCardsNameIsBrokenWhereItIsShortest() {
        assertEquals(listOf("Germany"), CardArt.lines("Germany"))
        assertEquals(listOf("United", "States"), CardArt.lines("United States"))
        assertEquals(listOf("Bosnia &", "Herzegovina"), CardArt.lines("Bosnia & Herzegovina"))
    }
}
