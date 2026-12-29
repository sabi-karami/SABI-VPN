package com.sabi.vpn.link

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A Wi-Fi network's name and password. */
data class LinkWifi(val name: String, val pass: String)

/**
 * A television and a phone with no network in common: the television makes a
 * small Wi-Fi of its own, with nothing behind it, and the phone joins that for
 * as long as the sending takes. No router and no internet, and so nobody's
 * server in the middle either; the two only have to be in the same room.
 *
 * Wi-Fi Direct first, which leaves the television's own Wi-Fi up beside it.
 * Where a box has no Wi-Fi Direct, Android's local-only hotspot.
 */
class LinkDirect(private val ctx: Context) {

    class Open(val wifi: LinkWifi, val host: String)

    private val main = Handler(Looper.getMainLooper())
    private val p2p = ctx.getSystemService(WifiP2pManager::class.java)
    private var channel: WifiP2pManager.Channel? = null
    private var spot: WifiManager.LocalOnlyHotspotReservation? = null

    /** Null when this television can do neither. On the main thread, permission granted. */
    suspend fun open(): Open? = group() ?: hotspot() ?: run { close(); null }

    fun close() {
        channel?.let { c ->
            try { p2p?.removeGroup(c, null) } catch (e: Exception) { }
            if (Build.VERSION.SDK_INT >= 27) try { c.close() } catch (e: Exception) { }
        }
        channel = null
        try { spot?.close() } catch (e: Exception) { }
        spot = null
    }

    @SuppressLint("MissingPermission")
    private suspend fun group(): Open? {
        val m = p2p ?: return null
        if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) return null
        val c = m.initialize(ctx, ctx.mainLooper, null) ?: return null
        channel = c
        // One left over from last time holds the radio, and is not ours to show.
        asked { m.removeGroup(c, it) }
        val made = try {
            if (Build.VERSION.SDK_INT >= 29) {
                val config = WifiP2pConfig.Builder()
                    .setNetworkName("DIRECT-" + word(2) + "-SABI-VPN").setPassphrase(word(12))
                    // Every phone has 2.4 GHz, and a cheap box may have nothing else.
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ).build()
                asked { m.createGroup(c, config, it) } || asked { m.createGroup(c, it) }
            } else asked { m.createGroup(c, it) }
        } catch (e: Exception) {
            false
        }
        if (!made) return null
        // Made is only accepted: the network itself comes up a moment later.
        repeat(20) {
            val got = CompletableDeferred<WifiP2pGroup?>()
            try { m.requestGroupInfo(c) { g -> got.complete(g) } } catch (e: Exception) { return null }
            val g = withTimeoutOrNull(2000) { got.await() }
            val pass = g?.passphrase
            val host = g?.`interface`?.let(::addressOf)
            if (g != null && !pass.isNullOrEmpty() && host != null)
                return Open(LinkWifi(g.networkName, pass), host)
            delay(400)
        }
        asked { m.removeGroup(c, it) }
        return null
    }

    private suspend fun asked(go: (WifiP2pManager.ActionListener) -> Unit): Boolean {
        val done = CompletableDeferred<Boolean>()
        try {
            go(object : WifiP2pManager.ActionListener {
                override fun onSuccess() { done.complete(true) }
                override fun onFailure(reason: Int) { done.complete(false) }
            })
        } catch (e: Exception) {
            return false
        }
        return withTimeoutOrNull(5000) { done.await() } ?: false
    }

    @SuppressLint("MissingPermission")
    private suspend fun hotspot(): Open? {
        if (Build.VERSION.SDK_INT < 26) return null
        val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java) ?: return null
        val before = addresses()
        val got = CompletableDeferred<WifiManager.LocalOnlyHotspotReservation?>()
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) { spot = r; got.complete(r) }
                override fun onFailed(reason: Int) { got.complete(null) }
            }, main)
        } catch (e: Exception) {
            return null
        }
        val r = withTimeoutOrNull(12_000) { got.await() } ?: return null
        val name: String?
        val pass: String?
        if (Build.VERSION.SDK_INT >= 30) {
            @Suppress("DEPRECATION")
            name = r.softApConfiguration.ssid
            pass = r.softApConfiguration.passphrase
        } else {
            @Suppress("DEPRECATION")
            name = r.wifiConfiguration?.SSID
            @Suppress("DEPRECATION")
            pass = r.wifiConfiguration?.preSharedKey
        }
        if (name.isNullOrEmpty() || pass.isNullOrEmpty()) return null
        repeat(15) {
            (addresses() - before).firstOrNull()?.let { return Open(LinkWifi(name, pass), it) }
            delay(300)
        }
        return null
    }

    companion object {
        /** What has to be allowed first: a network nearby is a place, to older Androids. */
        val permission: String get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
            else Manifest.permission.ACCESS_FINE_LOCATION

        /** Letters and digits nobody mixes up, in case they are typed by hand. */
        private fun word(n: Int): String {
            val abc = "abcdefghjkmnpqrstuvwxyz23456789"
            val r = java.security.SecureRandom()
            return String(CharArray(n) { abc[r.nextInt(abc.length)] })
        }

        private fun addressOf(name: String): String? = try {
            NetworkInterface.getByName(name)?.inetAddresses?.toList()?.filterIsInstance<Inet4Address>()
                ?.mapNotNull { it.hostAddress }?.firstOrNull(LinkAddress::homeAddress)
        } catch (e: Exception) {
            null
        }

        private fun addresses(): Set<String> = try {
            NetworkInterface.getNetworkInterfaces().toList().filter { !it.name.startsWith("tun") }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }.filter(LinkAddress::homeAddress).toSet()
        } catch (e: Exception) {
            emptySet()
        }

        /**
         * The phone's end: joins [wifi] and runs [use] on it, then leaves.
         * Android asks the person first. Null when it was not joined.
         * Blocking, off the main thread.
         */
        @RequiresApi(29)
        fun <T> joined(ctx: Context, wifi: LinkWifi, use: (Network) -> T): T? {
            val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
            val ask = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                // There is nothing behind it, and it must not be waited for.
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(WifiNetworkSpecifier.Builder().setSsid(wifi.name)
                    .setWpa2Passphrase(wifi.pass).build())
                .build()
            val done = CountDownLatch(1)
            var got: Network? = null
            val heard = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { got = network; done.countDown() }
                override fun onUnavailable() { done.countDown() }
            }
            try {
                cm.requestNetwork(ask, heard, 60_000)
            } catch (e: Exception) {
                return null
            }
            try {
                done.await(65, TimeUnit.SECONDS)
                return got?.let(use)
            } finally {
                try { cm.unregisterNetworkCallback(heard) } catch (e: Exception) { }
            }
        }
    }
}
