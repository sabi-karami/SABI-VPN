package com.sabi.vpn

import com.sabi.vpn.data.parseCountries
import com.sabi.vpn.data.parseDead
import com.sabi.vpn.data.parseExits
import com.sabi.vpn.data.parseHosts
import com.sabi.vpn.data.parsePinPlan
import com.sabi.vpn.data.parsePlace
import com.sabi.vpn.data.stoppedSaid
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shapes the Go core answers in, parsed. Each sample is the JSON its
 * struct in mobile/core marshals to - field names from the json tags - so a
 * renamed tag there fails here rather than as an empty screen on a phone.
 */
class ModelsTest {

    /** A stopped test says what it got to, and nothing about an order when there is none. */
    @Test
    fun aStoppedTestSaysWhatItGot() {
        assertEquals("Stopped after 1300. 412 answered, fastest first.", stoppedSaid(1300, 412))
        assertEquals("Stopped.", stoppedSaid(0, 0))
    }

    @Test
    fun countries() {
        val json = """[
          {"code":"de","name":"Germany","alias":["deutschland"],"cities":2,
           "cityList":[
             {"code":"de/fra","country":"de","name":"Frankfurt","nick":"","count":3,"tested":2,"ok":1,
              "ping":120,"load":40,"gbps":10,"p2p":true,"by":{"surfshark":3}},
             {"code":"de/ber","country":"de","name":"Berlin","nick":"Brandenburg","count":1,"tested":0,"ok":0,
              "ping":null,"load":null,"gbps":null,"p2p":null,"by":{"windscribe":1}}],
           "count":4,"by":{"surfshark":3,"windscribe":1},"tested":2,"ok":1,"ping":120,
           "byOk":{"surfshark":1},"byTested":{"surfshark":2},"byPing":{"surfshark":120},"best":1.5},
          {"code":"ru","name":"Russia","alias":[],"cities":1,"cityList":[],"count":2,
           "by":{"surfshark":2},"tested":2,"ok":0,"ping":null,"byOk":{},"byTested":{},"byPing":{},"best":null}
        ]"""
        val got = parseCountries(json)
        assertEquals(2, got.size)
        val de = got[0]
        assertEquals("de", de.code)
        assertEquals(listOf("deutschland"), de.alias)
        assertEquals(120, de.ping)
        assertEquals(mapOf("surfshark" to 3, "windscribe" to 1), de.by)
        assertEquals(2, de.cities.size)
        assertEquals(40, de.cities[0].load)
        assertEquals(true, de.cities[0].p2p)
        assertNull(de.cities[1].ping)
        assertEquals(40, de.lowestLoad)
        assertFalse(de.blocked)
        assertTrue(got[1].blocked)
        assertNull(got[1].ping)
    }

    @Test
    fun badCountriesAreNothingRatherThanACrash() {
        assertTrue(parseCountries("not json").isEmpty())
        assertTrue(parseCountries("{}").isEmpty())
    }

    @Test
    fun exits() {
        val json = """{"ok":true,"exits":[
          {"file":"0.53s-de-fra.prod.surfshark.com.ovpn","city":"fra","cityName":"Frankfurt","nick":"",
           "load":null,"gbps":null,"p2p":null,"provider":"surfshark","host":"de-fra.prod.surfshark.com",
           "ip":"1.2.3.4","ok":true,"ms":530,"why":"","at":1700000000},
          {"file":"x.ovpn","city":"","cityName":"","nick":"","provider":"windscribe","host":"",
           "ip":"","ok":false,"ms":null,"why":"timeout","at":null},
          {"file":"y.ovpn","city":"","cityName":"","nick":"","provider":"surfshark","host":"h",
           "ip":"","ok":null,"ms":null,"why":"","at":null}]}"""
        val got = parseExits(json)
        assertEquals(3, got.size)
        assertEquals(true, got[0].ok)
        assertEquals(530, got[0].ms)
        assertEquals(false, got[1].ok)
        assertEquals("timeout", got[1].why)
        assertNull(got[2].ok)
    }

    @Test
    fun hosts() {
        val json = """{"live":true,"rows":[
          {"host":"example.com","addr":"93.184.216.34:443","app":"Chrome","pid":0,"up":100,"down":2000,
           "hits":3,"live":1,"first":1,"last":2},
          {"host":"","addr":"1.1.1.1:53","app":null,"pid":0,"up":1,"down":2,"hits":1,"live":0,"first":1,"last":1}],
          "total":2,"since":1,"at":2}"""
        val got = parseHosts(json)
        assertEquals(2, got.size)
        assertEquals("Chrome", got[0].app)
        assertEquals(2000L, got[0].down)
        assertNull(got[1].app)
        assertTrue(parseHosts("""{"live":false,"rows":[]}""").isEmpty())
    }

    @Test
    fun hostsThatWentAroundTheExitAreMarked() {
        val json = """{"live":true,"rows":[
          {"host":"digikala.com","addr":"2.144.1.1:443","app":null,"pid":0,"up":5,"down":90000,
           "hits":1,"live":0,"first":1,"last":2,"direct":true},
          {"host":"example.com","addr":"93.184.216.34:443","app":null,"pid":0,"up":1,"down":10,
           "hits":1,"live":0,"first":1,"last":2}],"total":2,"since":1,"at":2}"""
        val got = parseHosts(json)
        assertEquals(true, got[0].direct)
        assertEquals(false, got[1].direct)
        // What the meter and the speed line add up: the exit's, not the line's.
        assertEquals(10L, got.filter { !it.direct }.sumOf { it.down })
    }

    @Test
    fun places() {
        val p = parsePlace("""{"ip":"62.197.152.150","country":"FR"}""")!!
        assertEquals("62.197.152.150", p.ip)
        assertEquals("fr", p.country)
        assertNull(parsePlace("{}"))
        assertNull(parsePlace("""{"ip":"","country":""}"""))
    }

    @Test
    fun deadExits() {
        val json = """{"ok":true,"folders":[{"path":"/x/pinned","tag":"pinned","label":"pinned","count":2}],
          "exits":[{"file":"a.ovpn","folder":"/x/pinned","tag":"pinned","country":"ru","city":"",
            "provider":"surfshark","ip":"5.6.7.8","why":"refused","at":1}],
          "dead":2,"shelved":[{"tag":"t","label":"earlier","count":1}],"aside":1}"""
        val got = parseDead(json)
        assertEquals(2, got.dead)
        assertEquals(1, got.aside)
        assertEquals("/x/pinned", got.folders[0].path)
        assertEquals("refused", got.exits[0].why)
        assertEquals(listOf("earlier"), got.shelved)
    }

    @Test
    fun pinPlan() {
        val json = """{"folder":"/x/configs","out":"/x/pinned","total":140,"existing":10,"route":"direct",
          "port":0,"maxIps":4,"most":32,"minutes":3,"checked":true,
          "blockers":[{"kind":"empty","say":"Nothing to pin."}],"state":"ready","test":true,"outIsStandard":true}"""
        val got = parsePinPlan(JSONObject(json))
        assertEquals(140, got.total)
        assertEquals(4, got.maxIps)
        assertEquals("Nothing to pin.", got.blockers.single().say)
    }

    /** Four providers' marks fit a row; from five on it is three and how many more. */
    @Test fun marksFitTwoByTwo() {
        val by = mapOf("proton" to 1, "firefox" to 2, "nordvpn" to 3, "windscribe" to 4, "surfshark" to 5)
        assertEquals(listOf("surfshark", "windscribe", "nordvpn") to 2, com.sabi.vpn.ui.marksOf(by))
        assertEquals(listOf("surfshark", "windscribe", "nordvpn", "proton") to 0,
            com.sabi.vpn.ui.marksOf(by - "firefox"))
        // One with no servers here is not there, and one not known yet goes last.
        assertEquals(listOf("nordvpn", "newvpn") to 0,
            com.sabi.vpn.ui.marksOf(mapOf("newvpn" to 1, "nordvpn" to 1, "proton" to 0)))
    }

    /** A mark's colour is how its provider did here, and grey until it has been asked: the desktop's providerTag. */
    @Test fun aMarkSaysHowItWent() {
        val of = com.sabi.vpn.ui.Tally.Companion::of
        assertEquals(com.sabi.vpn.ui.Tally.UNTESTED, of(8, 0, 0))
        assertEquals(com.sabi.vpn.ui.Tally.OK, of(8, 3, 3))
        assertEquals(com.sabi.vpn.ui.Tally.SOME, of(8, 3, 1))
        // None yet, with some not asked: not a verdict on the provider.
        assertEquals(com.sabi.vpn.ui.Tally.SOME, of(8, 3, 0))
        assertEquals(com.sabi.vpn.ui.Tally.BLOCKED, of(3, 3, 0))
    }
}
