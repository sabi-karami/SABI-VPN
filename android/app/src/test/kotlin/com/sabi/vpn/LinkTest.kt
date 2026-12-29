package com.sabi.vpn

import com.sabi.vpn.link.LinkAddress
import com.sabi.vpn.link.LinkPage
import com.sabi.vpn.link.LinkPayload
import com.sabi.vpn.link.LinkSend
import com.sabi.vpn.link.LinkServer
import com.sabi.vpn.link.LinkShare
import com.sabi.vpn.link.LinkWifi
import com.sabi.vpn.link.QrRead
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Socket
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LinkTest {
    private val key = LinkPayload.newKey()
    private val about = JSONObject().put("v", 1).put("from", "a phone")

    // -- the wrapping --------------------------------------------------------------

    @Test fun whatIsSealedOpensAgain() {
        val sealed = LinkPayload.seal(key, LinkPayload.TO_TV, "secret".toByteArray())
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("secret"))
        assertEquals("secret", String(LinkPayload.open(key, LinkPayload.TO_TV, sealed)!!))
    }

    @Test fun aWrongKeyDirectionOrByteOpensNothing() {
        val sealed = LinkPayload.seal(key, LinkPayload.TO_TV, "secret".toByteArray())
        assertNull(LinkPayload.open(LinkPayload.newKey(), LinkPayload.TO_TV, sealed))
        assertNull(LinkPayload.open(key, LinkPayload.TO_PHONE, sealed))
        assertNull(LinkPayload.open(key, LinkPayload.TO_TV, sealed.copyOf().also { it[20] = (it[20] + 1).toByte() }))
        assertNull(LinkPayload.open(key, LinkPayload.TO_TV, ByteArray(5)))
    }

    // -- the package ---------------------------------------------------------------

    @Test fun serversTravelAndAnythingElseStays() {
        val packed = LinkPayload.pack(about, sequenceOf(
            "pinned/de-fra.prod.surfshark.ovpn" to byteArrayOf(1), "state/windscribe-meta.json" to byteArrayOf(2),
            "state/windscribe-fleet.json" to byteArrayOf(3), "state/accounts.json" to byteArrayOf(4),
            "auth" to byteArrayOf(5)))
        val got = LinkedHashMap<String, Int>()
        assertEquals("a phone", LinkPayload.unpack(packed) { n, b -> got[n] = b[0].toInt() }.getString("from"))
        assertEquals(mapOf("pinned/de-fra.prod.surfshark.ovpn" to 1, "state/windscribe-meta.json" to 2,
            "state/windscribe-fleet.json" to 3), got)
    }

    @Test fun aNameThatLeavesTheFolderIsRefused() {
        for (bad in listOf("pinned/../../x.ovpn", "../a.ovpn", "/etc/a.ovpn", "pinned/a/b.ovpn", "pinned\\a.ovpn",
            "pinned/..ovpn", "state/accounts.json", "pinned/a.sh", "pinned/a..ovpn")) {
            assertFalse(bad, LinkPayload.fileAllowed(bad))
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("link.json")); z.write(about.toString().toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry(bad)); z.write(1); z.closeEntry()
            }
            assertThrows(bad, IOException::class.java) { LinkPayload.unpack(out.toByteArray()) { _, _ -> } }
        }
    }

    @Test fun aNewerOrEmptyPackageIsRefused() {
        assertThrows(IOException::class.java) {
            LinkPayload.unpack(LinkPayload.pack(JSONObject().put("v", 2), emptySequence())) { _, _ -> } }
        assertThrows(IOException::class.java) { LinkPayload.unpack(ByteArray(0)) { _, _ -> } }
    }

    // -- the address ---------------------------------------------------------------

    @Test fun theCodeIsReadBack() {
        val code = LinkAddress("192.168.1.20", 41234, key).web()
        assertEquals("http://192.168.1.20:41234/#" + LinkAddress.encode(key), code)
        val a = LinkAddress.parse("sabivpntv://192.168.1.20:41234/?n=" + LinkAddress.nameOut("Ali's TV & more") +
            "#" + LinkAddress.encode(key))!!
        assertArrayEquals(key, a.key)
        assertEquals("Ali's TV & more", a.name)
    }

    /** A phone on another network: the TV's own Wi-Fi comes in the code, and only SABI-VPN's camera uses it. */
    @Test fun theTvsOwnWifiIsInTheCode() {
        val wifi = LinkWifi("DIRECT-ab-SABI-VPN", "k3y w.th#od:d")
        val a = LinkAddress("192.168.49.1", 41234, key, wifi = wifi)
        assertEquals(a, LinkAddress.scanned(a.web()))
        assertNull(LinkAddress.scanned(LinkAddress("192.168.1.2", 80, key).web())!!.wifi)
        assertNull(LinkAddress.scanned("https://example.com/"))
        assertNull(LinkAddress.scanned("http://8.8.8.8:80/#" + LinkAddress.encode(key)))
    }

    /** What the TV draws is what the phone's camera frame gives back, turned on its side as a phone's sensor is. */
    @Test fun theCodeIsReadOffAFrame() {
        val text = LinkAddress("192.168.49.1", 41234, key, wifi = LinkWifi("DIRECT-ab-SABI-VPN", "abcdefghjkmn")).web()
        assertEquals(text, QrRead.read(frameOf(text), 1280, 720))
        assertNull(QrRead.read(ByteArray(1280 * 720 * 3 / 2), 1280, 720))
    }

    /** Codes the plain reader misses from every angle: about one television's in a hundred was one of these. */
    @Test fun noCodeIsBeyondTheReader() {
        for (k in listOf("vQINurDbvq7x0U3Vw_No4Jo56Kvl8AIN6w7g6Jk_618", "EEoYrCtGdVw2mMotDXBcR4kT0zBPfS1IcTw4P1nDRMM",
            "a2dyXobsYsv-ix-spP0lL2XJ9Y2N533hfp7O_Y-h93c", "R8IYZDGDAClJDoFh0_NUeT7z6SXLcwNFo9m7JPxBF3Q")) {
            val text = "http://192.168.49.1:41234/#$k"
            assertEquals(text, QrRead.read(frameOf(text), 1280, 720))
        }
        val some = java.util.Random(7)
        repeat(60) {
            val text = LinkAddress("192.168.1.20", 41234, ByteArray(32).also(some::nextBytes)).web()
            assertEquals(text, QrRead.read(frameOf(text), 1280, 720))
        }
    }

    private fun frameOf(text: String): ByteArray {
        val m = com.google.zxing.qrcode.encoder.Encoder.encode(text,
            com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.L).matrix
        val w = 1280; val h = 720; val cell = 8
        val frame = ByteArray(w * h * 3 / 2) { 40 }
        for (y in 0 until (m.width + 8) * cell) for (x in 0 until (m.width + 8) * cell) {
            val mx = x / cell - 4; val my = y / cell - 4
            val dark = mx in 0 until m.width && my in 0 until m.width && m.get(my, m.width - 1 - mx).toInt() == 1
            frame[(y + 60) * w + x + 300] = if (dark) 30 else (210).toByte()
        }
        return frame
    }

    @Test fun everyKeyLengthSurvivesTheAlphabet() {
        for (n in 0..40) {
            val b = ByteArray(n) { (it * 73 + n).toByte() }
            assertArrayEquals(b, LinkAddress.decode(LinkAddress.encode(b)))
        }
    }

    @Test fun onlyAHomeAddressIsSentTo() {
        for (ok in listOf("10.0.0.4", "172.16.0.1", "172.31.9.9", "192.168.0.2")) assertTrue(ok, LinkAddress.homeAddress(ok))
        for (no in listOf("8.8.8.8", "172.32.0.1", "192.169.0.1", "127.0.0.1", "example.com", "10.0.0.256",
            "10.0.0.1.evil.com", "", "169.254.1.1")) assertFalse(no, LinkAddress.homeAddress(no))
        assertNull(LinkAddress.parse("sabivpntv://8.8.8.8:80/#" + LinkAddress.encode(key)))
        assertNull(LinkAddress.parse("sabivpntv://192.168.1.2:80/#short"))
        assertNull(LinkAddress.parse("http://192.168.1.2:80/#" + LinkAddress.encode(key)))
    }

    // -- the settings --------------------------------------------------------------

    @Test fun leakProtectionGoesOnlyWhenItWasSet() {
        val saved = mapOf("splitIran" to true, "splitIranOwn" to "a.ir", "splitApps" to "com.x", "theme" to "black")
        assertEquals(setOf("splitIran", "splitIranOwn"), LinkShare.sitesOf(saved).keys().asSequence().toSet())
        assertEquals(false, LinkShare.sitesIn(LinkShare.sitesOf(saved + ("webrtcGuard" to false)))["webrtcGuard"])
    }

    @Test fun aSettingOfTheWrongKindOrNameIsDropped() {
        val got = LinkShare.sitesIn(JSONObject().put("splitMode", "bypass").put("splitIran", "yes")
            .put("webrtcGuard", true).put("tunnelDomain", "a.b").put("introSeen", true))
        assertEquals(mapOf("splitMode" to "bypass", "webrtcGuard" to true), got)
    }

    /** Proton goes as a sign-in of the TV's own: the session, and nothing else of this phone's. */
    @Test fun protonGoesWithItsOwnSession() {
        val out = LinkShare.protonOut(LinkShare.TvProton("{\"uid\":1}", "me", JSONObject().put("free", true)))
        assertEquals("proton", out.getString("provider"))
        assertEquals(listOf("session"), out.getJSONObject("secrets").keys().asSequence().toList())
        assertTrue(out.getBoolean("active"))
        assertTrue(LinkPayload.fileAllowed("state/proton-fleet.json"))
        assertFalse(LinkPayload.fileAllowed("state/proton-session.json"))
    }

    // -- the two ends together -----------------------------------------------------

    private fun talk(server: LinkServer, k: ByteArray, text: String) = Socket("127.0.0.1", server.port).use {
        LinkSend.exchange(it, LinkAddress("127.0.0.1", server.port, k),
            LinkPayload.seal(k, LinkPayload.TO_TV, text.toByteArray()))
    }

    private fun get(server: LinkServer, path: String) = Socket("127.0.0.1", server.port).use {
        it.getOutputStream().write("GET $path HTTP/1.1\r\n\r\n".toByteArray())
        String(it.getInputStream().readBytes())
    }

    @Test fun onePackageIsTakenAndThenItIsShut() {
        var got = ""
        val s = LinkServer("TV", key) { got = String(it); true to "Surfshark" }
        assertTrue(s.start())
        val said = talk(s, key, "hello")
        assertTrue(said.ok)
        assertEquals("Surfshark", said.text)
        assertEquals("hello", got)
        assertThrows(IOException::class.java) { talk(s, key, "again") }
    }

    /** Cut off before anything was sent it did not arrive; after, nobody can know. */
    @Test fun aLineThatBreaksSaysWhetherItMayHaveArrived() {
        val at = LinkAddress("127.0.0.1", 1, key)
        java.net.ServerSocket(0).use { gone ->
            Thread {
                gone.accept().use { c ->
                    val from = c.getInputStream()
                    var left = 200
                    while (left > 0) { val n = from.read(ByteArray(left)); if (n < 0) break; left -= n }
                }
            }.start()
            val said = LinkSend.carry(Socket("127.0.0.1", gone.localPort), at, ByteArray(100))
            assertFalse(said.ok)
            assertEquals(LinkSend.UNSURE, said.code)
        }
        val dead = Socket().apply { close() }
        assertEquals(0, LinkSend.carry(dead, at, ByteArray(100)).code)
    }

    @Test fun aPackageThatCouldNotBeUsedLeavesTheCodeGood() {
        var n = 0
        val s = LinkServer("TV", key) { (++n > 1) to "x" }
        s.start()
        assertFalse(talk(s, key, "a").ok)
        assertTrue(talk(s, key, "b").ok)
    }

    @Test fun wrongKeysShutItAndAreNeverTaken() {
        var taken = false
        val s = LinkServer("TV", key) { taken = true; true to "" }
        s.start()
        repeat(5) { assertFalse(talk(s, LinkPayload.newKey(), "x").ok) }
        Thread.sleep(100)
        assertThrows(IOException::class.java) { talk(s, key, "x") }
        assertFalse(taken)
    }

    @Test fun thePageNamesTheTvAndCannotBeWrittenInto() {
        val s = LinkServer("<script>'\"", key)
        s.start()
        val page = get(s, "/")
        assertTrue(page.contains("Open in SABI-VPN"))
        assertFalse(page.contains("<script>'"))
        assertFalse(page.contains(LinkAddress.encode(key)))
        assertTrue(get(s, "/other").startsWith("HTTP/1.1 404"))
        s.close()
    }

    @Test fun aReportIsServedOnlyAtItsOwnAddress() {
        val s = LinkServer("TV", key, "a <b> report" to "https://github.com/x?a=1&b=2")
        s.start()
        assertTrue(get(s, "/" + LinkAddress.encode(key)).contains("a &lt;b&gt; report"))
        assertTrue(get(s, "/").startsWith("HTTP/1.1 404"))
        s.close()
        assertNotNull(LinkPage.esc("x"))
    }
}
