package com.sabi.vpn

import com.sabi.vpn.data.guardWanted
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a public issue holds, and what it must not: app/report-test.py's cases. */
class ReportTest {

    @Test
    fun nothingPrivateIsInIt() {
        val hide = Report.secretsIn(mapOf("tunnelDomain" to "my-own-box.example",
            "apiPassword" to "hunter2222", "splitIran" to true, "mode" to "single")) + "Zx81Spectrum"
        val text = Report.build(listOf("SABI-VPN" to "0.4.5"), listOf(
            Report.Message("Signed in as sara@example.com", false, 0),
            Report.Message("my-own-box.example refused Zx81Spectrum and hunter2222", true, 0),
            Report.Message("CONNECT private-clinic.example.org:443 via 193.176.86.91: timed out", true, 0),
            Report.Message("https://news.example.net/a?q=words and 2a02:4780:f:1::5 failed", true, 0),
            Report.Message("de-ber.prod.surfshark.com_tcp_193.176.86.91: refused", true, 0),
            Report.Message("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9xx was refused", true, 0)), hide)
        for (private in listOf("sara", "my-own-box", "hunter2222", "Zx81", "clinic", "193.176",
            "news.example", "words", "2a02", "eyJhb"))
            assertFalse(private, text.contains(private))
        for (kept in listOf("SABI-VPN: 0.4.5", "timed out", "de-ber Surfshark: refused"))
            assertTrue(kept, text.contains(kept))
    }

    @Test
    fun failedConnectsAreInItWithWhatTheServersSaid() {
        val log = FailureLog.entry("all-refused: 2 no internet",
            "de-ber Surfshark: dial tcp 193.176.86.91:443: network is unreachable\n" +
                "de-ber Surfshark: dial tcp 193.176.86.91:443: network is unreachable", 0) +
            FailureLog.entry("my-own-box.example did not take the exit", "de-ber Surfshark: old", 0)
        assertEquals("", FailureLog.entry("cancelled", "x", 0))
        val text = Report.build(emptyList(), emptyList(), setOf("my-own-box.example"), log)
        assertTrue(text, text.contains("  all-refused: 2 no internet\n    de-ber Surfshark: dial tcp <ip>:443: " +
            "network is unreachable\n"))
        assertTrue(text, text.contains("<private> did not take the exit"))
        assertFalse("another race's words", text.contains("old"))
        assertFalse(text, text.contains("193.176"))
        // Cut to size from the start of an entry, never the middle of one.
        val cut = FailureLog.tail(log.repeat(50), 1000)
        assertTrue(cut, cut.length <= 1000 && Regex("^\\d{4}-").containsMatchIn(cut))
    }

    @Test
    fun theAddressFits() {
        val url = Report.issueUrl("Problem report", "a & b\n#1")
        assertTrue(url, url.startsWith("https://github.com/sabi-karami/SABI-VPN/issues/new?title=Problem+report"))
        assertTrue(url, url.endsWith("body=a+%26+b%0A%231"))
        assertTrue(Report.issueUrl("t", "\u0633".repeat(20_000)).length <= 7000)
    }

    @Test
    fun leakProtectionStartsWithIranianSites() {
        assertEquals(true, guardWanted(null, iran = true))
        assertEquals(false, guardWanted(null, iran = false))
        assertEquals("an answer once given is kept", false, guardWanted(false, iran = true))
        assertEquals(true, guardWanted(true, iran = false))
    }
}
