package com.sabi.vpn.link

import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Where a television is waiting, and the key to talk to it with. Shown as
 * http://192.168.1.20:41234/#key, which any phone's camera opens; the part
 * after # is never sent by a browser. The page there passes the same thing
 * on to SABI-VPN as sabivpntv://192.168.1.20:41234/?n=name#key - relay:// is
 * already a server's key.
 *
 * [wifi] is the television's own small network (LinkDirect), for a phone that
 * shares none with it: after the key and a dot.
 */
data class LinkAddress(val host: String, val port: Int, val key: ByteArray, val name: String = "",
                       val wifi: LinkWifi? = null) {

    fun web() = "http://$host:$port/#${encode(key)}" +
        (wifi?.let { "." + encode("${it.name}\n${it.pass}".toByteArray()) } ?: "")

    override fun equals(other: Any?) = other is LinkAddress && host == other.host && port == other.port &&
        key.contentEquals(other.key) && name == other.name && wifi == other.wifi

    override fun hashCode() = host.hashCode() * 31 + port

    companion object {
        const val SCHEME = "sabivpntv"

        /** The code itself, read by SABI-VPN's own camera screen rather than by way of the page. */
        fun scanned(text: String): LinkAddress? =
            if (text.startsWith("http://")) parse(SCHEME + text.removePrefix("http")) else null

        /** Null for anything that is not a television on a home network. */
        fun parse(link: String): LinkAddress? = try {
            val u = URI(link.trim())
            val parts = u.rawFragment.orEmpty().split('.')
            val key = decode(parts[0])
            val wifi = parts.getOrNull(1)?.let(::decode)?.let { String(it).split('\n') }
                ?.takeIf { it.size == 2 && it.all(String::isNotEmpty) }?.let { LinkWifi(it[0], it[1]) }
            val host = u.host.orEmpty()
            val name = u.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("n=") }
                ?.let { URLDecoder.decode(it.drop(2), "UTF-8") }.orEmpty()
            if (u.scheme != SCHEME || !homeAddress(host) || u.port !in 1..65535 ||
                key?.size != LinkPayload.KEY_BYTES) null
            else LinkAddress(host, u.port, key, name.filterNot(Char::isISOControl).take(40), wifi)
        } catch (e: Exception) {
            null
        }

        /** A name inside an address, with nothing left in it that a quote or a tag could use. */
        fun nameOut(name: String): String = URLEncoder.encode(name, "UTF-8").replace("+", "%20")

        /**
         * A private IPv4 address, written out. Accounts are sent there, so a
         * code somebody else made cannot name a server on the internet.
         */
        fun homeAddress(host: String): Boolean {
            if (!Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host)) return false
            val b = host.split('.').map { it.toInt() }
            if (b.any { it > 255 }) return false
            return b[0] == 10 || (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168)
        }

        /** This device's own address at home: a cable or Wi-Fi, never a tunnel. */
        fun mine(): String? = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && !it.name.startsWith("tun") }
                .sortedBy { n -> listOf("eth", "wlan").indexOfFirst(n.name::startsWith).let { if (it < 0) 9 else it } }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
                .firstOrNull(::homeAddress)
        } catch (e: Exception) {
            null
        }

        /**
         * Every address another device could type for this one: Wi-Fi first,
         * then a hotspot or a cable. What core's LocalAddrs lists, for when
         * no tunnel is up to ask it: tunnels are left out, and the cellular
         * interfaces, whose address is the carrier's.
         */
        fun everywhere(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && reachable(it.name) }
                .sortedBy { if (it.name.startsWith("wlan0")) 0 else 1 }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
                .filter(::homeAddress).distinct()
        } catch (e: Exception) {
            emptyList()
        }

        fun reachable(name: String) = listOf("tun", "tap", "ppp", "rmnet", "ccmni", "dummy", "lo").none(name::startsWith)

        private const val ABC = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        /** Base64 for an address, by hand: java.util's needs Android 8 and android.util's a phone. */
        fun encode(b: ByteArray): String {
            val out = StringBuilder()
            var bits = 0
            var held = 0
            for (x in b) {
                bits = (bits shl 8) or (x.toInt() and 0xff)
                held += 8
                while (held >= 6) {
                    held -= 6
                    out.append(ABC[(bits shr held) and 63])
                }
                bits = bits and ((1 shl held) - 1)
            }
            if (held > 0) out.append(ABC[(bits shl (6 - held)) and 63])
            return out.toString()
        }

        fun decode(s: String): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            var bits = 0
            var held = 0
            for (ch in s) {
                val v = ABC.indexOf(ch)
                if (v < 0) return null
                bits = (bits shl 6) or v
                held += 6
                if (held >= 8) {
                    held -= 8
                    out.write((bits shr held) and 0xff)
                }
                bits = bits and ((1 shl held) - 1)
            }
            return out.toByteArray()
        }
    }
}
