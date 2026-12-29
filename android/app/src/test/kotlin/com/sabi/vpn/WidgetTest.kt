package com.sabi.vpn

import com.sabi.vpn.data.Conn
import com.sabi.vpn.data.Mode
import com.sabi.vpn.ui.theme.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WidgetTest {

    private fun face(conn: Conn, picked: String = "de", stalled: Boolean = false) =
        SabiVpnWidget.face(conn, picked, Palette.MIDNIGHT, true, stalled)

    @Test fun offShowsWhatConnectWouldTake() {
        val f = face(Conn(), "nl/ams:surfshark")
        assertEquals("nl", f.code)
        assertEquals("Netherlands", f.place)
        assertEquals("Not connected", f.state)
    }

    @Test fun upShowsWhereItCameOutRatherThanThePick() {
        val f = face(Conn(Mode.ON, exitAddress = "1.2.3.4", exitName = "fr-par.x.com", exitProvider = "surfshark"))
        assertEquals("fr", f.code)
        assertEquals("France", f.place)
        assertEquals("Connected", f.state)
    }

    @Test fun ownServerHasNoFlag() {
        val f = face(Conn(Mode.ON, exitAddress = "1.2.3.4", exitName = "my.server"))
        assertEquals("", f.code)
        assertEquals("Your server", f.place)
    }

    @Test fun aStallIsNotAFirstConnect() {
        val up = Conn(Mode.BUSY, exitAddress = "1.2.3.4", exitName = "de-ber.x.com", exitProvider = "nordvpn")
        assertEquals("Reconnecting…", face(up, stalled = true).state)
        assertEquals("Connecting…", face(Conn(Mode.BUSY)).state)
    }

    /** A race reports hundreds of times; none of it is worth waking the launcher for. */
    @Test fun progressIsTheSamePicture() {
        val a = face(Conn(Mode.BUSY, note = "asked 3", asked = 3, total = 90))
        assertEquals(a, face(Conn(Mode.BUSY, note = "asked 40", asked = 40, total = 90)))
        assertNotEquals(a, face(Conn(Mode.FAIL, note = "failed: all-refused")))
    }
}
