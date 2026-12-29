package com.sabi.vpn

import com.sabi.vpn.data.LISTED_PINNED
import com.sabi.vpn.data.PROVIDERS
import com.sabi.vpn.data.exitPort
import com.sabi.vpn.data.protonCodeAgain
import com.sabi.vpn.data.providerOfFile
import com.sabi.vpn.ui.failureSaid
import com.sabi.vpn.ui.heardIn
import com.sabi.vpn.ui.protonsOwn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtonTest {
    private val file = "nl-ams.pv.4445.node-nl-01.protonvpn.net_203.0.113.1.ovpn"

    @Test fun aConfigSaysWhoseItIsAndWhichPort() {
        assertEquals(Accounts.PROTON, providerOfFile(file))
        assertEquals(4445, exitPort(file))
        assertEquals(4445, exitPort("01.8s-$file"))
        assertEquals(443, exitPort("de-fra.prod.surfshark.com_203.0.113.2.ovpn"))
        assertEquals(89, exitPort("de-ber.nv.de1.proxy.nordvpn.com_203.0.113.2.ovpn"))
        assertEquals(2499, exitPort("de-muc.fx.muc139.m1.fastly-masque.net_203.0.113.2.ovpn"))
        assertTrue(Accounts.PROTON in PROVIDERS && Accounts.PROTON in LISTED_PINNED)
        assertEquals("Proton VPN", Accounts.title(Accounts.PROTON))
    }

    @Test fun theCaptchaPageStaysProtons() {
        for (ok in listOf("https://verify.proton.me/?methods=captcha", "https://proton.me", "https://account.proton.me/x"))
            assertTrue(ok, protonsOwn(ok))
        for (no in listOf("http://verify.proton.me/", "https://verify.proton.me.evil.test/", "https://evilproton.me/",
            "https://a@evil.test/.proton.me", "", "intent://proton.me"))
            assertFalse(no, protonsOwn(no))
    }

    @Test fun onlyAWrongCodeOrNoAnswerIsTypedAgain() {
        assertTrue(protonCodeAgain(422, 8002))
        assertTrue("no answer", protonCodeAgain(0, 0))
        assertFalse("the sign-in is over", protonCodeAgain(401, 8002))
        assertFalse("too many tries", protonCodeAgain(429, 2028))
    }

    @Test fun whatThePageWasHeardToSay() {
        assertEquals("a\"b", heardIn("\"a\\\"b\""))
        for (nothing in listOf(null, "", "null", "\"\"", "{}", "12")) assertEquals("", heardIn(nothing))
    }

    @Test fun aRefusalSaysWhatToDo() {
        val busy = failureSaid("credentials-refused: 6 of 6 Proton VPN exits turned this account away", "de", emptyMap())
        assertTrue(busy, "single device" in busy && "Update servers" in busy && "manual-setup" !in busy)
        val ended = failureSaid("proton-plan", "de", emptyMap())
        assertTrue(ended, "no paid plan" in ended && "free servers" in ended)
    }

    @Test fun aReportNamesTheProviderAndNotTheServer() {
        val said = Report.scrub("$file: refused", emptySet())
        assertEquals("nl-ams Proton VPN: refused", said)
    }
}
