package com.sabi.vpn

import com.sabi.vpn.link.LinkAddress
import com.sabi.vpn.ui.ShareHow
import com.sabi.vpn.ui.ShareRow.Holds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareTest {
    @Test fun everyDeviceIsToldBoth() {
        for (how in ShareHow.entries) {
            for (what in listOf(Holds.ADDRESS, Holds.PORT))
                assertEquals("${how.label}: $what", 1, how.rows.count { it.holds == what })
            assertTrue(how.label, how.path.size >= 4 && how.then.isNotEmpty())
        }
    }

    @Test fun aDeviceIsReadAsTheCoreWritesIt() {
        val got = ShareGuest.list(org.json.JSONArray(
            """[{"id":"192.168.1.2|192.168.1.7","ip":"192.168.1.7","kind":"Windows","ok":true,"now":false},
                {"id":"192.168.1.2|192.168.1.8","ip":"192.168.1.8","kind":"","ok":false,"now":false}]"""))
        assertEquals(listOf("Windows PC", "A device"), got.map { it.called })
        assertEquals(listOf(true, false), got.map { it.ok })
        assertTrue(ShareGuest.list(null).isEmpty())
    }

    @Test fun onlyWhoIsLetInIsUsingIt() {
        fun guest(ok: Boolean, now: Boolean) = ShareGuest("$ok$now", "192.168.1.7", "", ok, now)
        assertEquals(1, com.sabi.vpn.data.LanShareState(guests =
            listOf(guest(true, true), guest(true, false), guest(false, true))).using)
    }

    @Test fun onlyNetworksAnotherDeviceCanBeOn() {
        for (n in listOf("wlan0", "ap0", "swlan0", "eth0", "rndis0")) assertTrue(n, LinkAddress.reachable(n))
        for (n in listOf("tun0", "rmnet_data1", "ccmni0", "lo", "dummy0", "ppp0")) assertFalse(n, LinkAddress.reachable(n))
    }
}
