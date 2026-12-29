package com.sabi.vpn.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.sabi.vpn.data.Said
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The phone's end: one sealed package, one sealed answer. On a socket of its
 * own rather than HttpURLConnection, which Android will not let carry plain
 * HTTP - and here it is the package that is encrypted, not the line.
 */
object LinkSend {

    /** Blocking: call off the main thread. */
    fun send(ctx: Context, to: LinkAddress, packed: ByteArray): Said {
        val sealed = LinkPayload.seal(to.key, LinkPayload.TO_TV, packed)
        if (sealed.size > LinkPayload.MAX_SEALED) return Said.no("That is too much to send at once.")
        dial(ctx, to)?.let { return carry(it, to, sealed) }
        val wifi = to.wifi ?: return Said.no("Could not reach the TV. If its code is no longer on the screen, show " +
            "a new one and scan that. If this phone is not on the same Wi-Fi, press Not on the same Wi-Fi on the TV " +
            "and scan the code it shows then.")
        // Android 9 and older let only the person join a network.
        if (android.os.Build.VERSION.SDK_INT < 29) return Said.no("In this phone's Wi-Fi settings, join " +
            "${wifi.name} with the password ${wifi.pass}. Then come back and send again.")
        return LinkDirect.joined(ctx, wifi) { net ->
            val s = net.socketFactory.createSocket()
            try {
                s.connect(InetSocketAddress(to.host, to.port), 8000)
                carry(s, to, sealed)
            } catch (e: Exception) {
                s.close()
                Said.no("Joined the TV's Wi-Fi, but the TV did not answer. Show a new code and scan it.")
            }
        } ?: Said.no("This phone did not join the TV's Wi-Fi. Turn Wi-Fi on, stay near the TV, and press " +
            "Connect when Android asks.")
    }

    /** The whole of it went, and no answer came back: it may have arrived. */
    const val UNSURE = -41

    internal fun carry(c: Socket, to: LinkAddress, sealed: ByteArray): Said {
        val gone = BooleanArray(1)
        return try {
            c.use { exchange(it, to, sealed, gone) }
        } catch (e: Exception) {
            if (gone[0]) Said(false, "The TV did not answer back. If it says Linked, everything arrived. If not, " +
                "show a new code on it and scan that.", UNSURE)
            else Said.no("The TV stopped answering. Show a new code on it and scan that.")
        }
    }

    internal fun exchange(c: Socket, to: LinkAddress, sealed: ByteArray, gone: BooleanArray = BooleanArray(1)): Said {
        c.soTimeout = 60_000
        val out = c.getOutputStream()
        out.write(("POST /link HTTP/1.1\r\nHost: ${to.host}\r\nContent-Length: ${sealed.size}\r\n" +
            "Connection: close\r\n\r\n").toByteArray())
        out.write(sealed)
        out.flush()
        gone[0] = true
        val all = BufferedInputStream(c.getInputStream()).readBytes()
        var at = 0
        while (at + 3 < all.size && !(all[at] == CR && all[at + 1] == LF && all[at + 2] == CR && all[at + 3] == LF)) at++
        // Cut off before a word of it.
        if (at == 0) throw java.io.IOException("no answer")
        val head = String(all, 0, at)
        return when (head.split(' ').getOrNull(1)) {
            "200" -> {
                val plain = LinkPayload.open(to.key, LinkPayload.TO_PHONE, all.copyOfRange(at + 4, all.size))
                    ?: return Said.no("That was not the TV that showed the code. Scan it again.")
                val text = String(plain)
                Said(text.startsWith("1"), text.drop(1))
            }
            "410" -> Said.no("That code has been used. Show a new one on the TV and scan it.")
            else -> Said.no("The TV did not accept that code. Show a new one and scan it.")
        }
    }

    /** By the Wi-Fi if there is one, since a phone may be using mobile data beside it. */
    private fun dial(ctx: Context, to: LinkAddress): Socket? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val home = cm?.allNetworks.orEmpty().filter { n ->
            cm?.getNetworkCapabilities(n)?.let {
                !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            } == true
        }.map<_, () -> Socket> { n -> { n.socketFactory.createSocket() } }
        // And plainly: a TV on this phone's own hotspot is on none of those.
        val ways = home + listOf<() -> Socket>({ Socket() })
        // Twice, since a television's Wi-Fi that was asleep can miss the first knock.
        repeat(2) { round ->
            if (round > 0) Thread.sleep(700)
            for (make in ways) {
                val s = try { make() } catch (e: Exception) { continue }
                try {
                    s.connect(InetSocketAddress(to.host, to.port), 4000)
                    return s
                } catch (e: Exception) {
                    s.close()
                }
            }
        }
        return null
    }

    private const val CR = '\r'.code.toByte()
    private const val LF = '\n'.code.toByte()
}
