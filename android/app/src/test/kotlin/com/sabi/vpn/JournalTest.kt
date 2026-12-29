package com.sabi.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalTest {

    @Test fun aLineIsTakenApart() {
        val lines = Journal.parse("2026-12-27 05:24:54.123 W conn: x.com:443 did not open: refused\nnot a line\n")
        assertEquals(listOf(LogLine("05:24:54", 'W', "conn", "x.com:443 did not open: refused")), lines)
    }

    @Test fun passwordsAndEmailsStayAndSitesGo() {
        val hide = Journal.secretsIn(mapOf("tunnelPassword" to "hunter22x", "splitDomains" to "instagram.com",
            "lanSharePort" to 8877, "wsUser" to "abc"))
        val text = Journal.file(listOf("SABI-VPN" to "0.5.0", "Exit" to ""),
            "signed in as me@example.com with hunter22x, instagram.com did not open", "", hide)
        assertFalse(text.contains("hunter22x"))
        assertFalse(text.contains("me@example.com"))
        assertTrue(text.contains("instagram.com did not open"))
        assertFalse(text.contains("Exit"))
        assertFalse(text.contains("Open connections"))
    }

    @Test fun whatIsOpenComesLast() {
        val text = Journal.file(emptyList(), "", "x.com:443 open 9s", emptySet())
        assertTrue(text.contains("nothing written yet"))
        assertTrue(text.trimEnd().endsWith("x.com:443 open 9s"))
    }
}
