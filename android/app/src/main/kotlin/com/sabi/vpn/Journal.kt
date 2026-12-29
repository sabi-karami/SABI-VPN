package com.sabi.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.telephony.TelephonyManager
import relay.Relay
import java.util.TimeZone

/** One line of the log, taken apart for the screen. */
data class LogLine(val time: String, val level: Char, val area: String, val text: String)

/** What the log is asked for. [least] is the core's own level. */
enum class LogKind(val label: String, val least: Long) {
    ERRORS("Errors", 3), WARNINGS("Warnings", 2), MAIN("Main", 1), FULL("Full", 0)
}

/**
 * The log as the app opens, reads and sends it. The lines are the core's
 * (journal.go); here are the facts that go above them, which are what decides
 * most of the questions: which network, which DNS, which exit.
 */
object Journal {

    fun open(ctx: Context) {
        try {
            Relay.openJournal(ctx.filesDir.absolutePath,
                (TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000).toLong())
        } catch (e: Throwable) {
            android.util.Log.w(SabiVpnService.TAG, "log: ${e.message}")
        }
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            Log.e(SabiVpnService.TAG, "CRASHED on ${thread.name}: " +
                android.util.Log.getStackTraceString(e).lines().take(12).joinToString(" | ") { it.trim() })
            before?.uncaughtException(thread, e)
        }
    }

    private val LINE = Regex("""^\d{4}-\d\d-\d\d (\d\d:\d\d:\d\d)\.\d{3} ([DIWE]) ([^:]+): (.*)$""")

    fun parse(text: String): List<LogLine> = text.lines().mapNotNull { l ->
        LINE.find(l)?.destructured?.let { (time, level, area, said) -> LogLine(time, level[0], area, said) }
    }

    /** Whose value never leaves the phone, whatever line it got into. */
    private val SECRET = Regex("pass|key|token|secret|user", RegexOption.IGNORE_CASE)
    private val EMAIL = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")

    fun secretsIn(prefs: Map<String, *>): Set<String> = prefs.entries
        .filter { SECRET.containsMatchIn(it.key) }
        .mapNotNull { (it.value as? String)?.trim() }.filter { it.length >= 6 }.toSet()

    /** The whole file: the facts, the lines, and what is open at this moment. */
    fun file(facts: List<Pair<String, String>>, lines: String, open: String, secrets: Set<String>): String {
        var t = (listOf("SABI-VPN log") + facts.filter { it.second.isNotEmpty() }.map { (k, v) -> "$k: $v" } +
            listOf("", "D every connection and lookup, I what happened, W went wrong, E stopped", "") +
            lines.ifEmpty { "nothing written yet" } +
            (if (open.isEmpty()) emptyList() else listOf("", "Open connections now", open))).joinToString("\n")
        for (s in secrets.sortedByDescending { it.length }) t = t.replace(s, "<private>")
        return EMAIL.replace(t, "<email>") + "\n"
    }

    /** The networks under the tunnel, and the tunnel's own as Android sees it. */
    @Suppress("DEPRECATION")
    fun networks(ctx: Context): List<Pair<String, String>> = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val facts = cm.allNetworks.mapNotNull { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
            val link = cm.getLinkProperties(n) ?: return@mapNotNull null
            val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val kind = when {
                vpn -> "VPN"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Cable"
                else -> "Other"
            }
            val said = mutableListOf("DNS " + link.dnsServers.joinToString(" ") { it.hostAddress.orEmpty() }.ifEmpty { "none" })
            if (Build.VERSION.SDK_INT >= 28) said += when {
                link.privateDnsServerName != null -> "private DNS ${link.privateDnsServerName}"
                link.isPrivateDnsActive -> "private DNS automatic"
                else -> "private DNS off"
            }
            if (Build.VERSION.SDK_INT >= 29 && link.mtu > 0) said += "MTU ${link.mtu}"
            // Whether, and not which: the address itself is the person's.
            if (link.linkAddresses.any { it.address is java.net.Inet6Address && !it.address.isLinkLocalAddress })
                said += "has IPv6"
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) said += "Android says no internet"
            if (n == cm.activeNetwork) said += "in use"
            kind to said.joinToString(", ")
        }
        val sim = (ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.networkOperatorName.orEmpty()
        facts + ("Operator" to sim)
    } catch (e: Exception) {
        listOf("Network" to "not known: ${e.message}")
    }
}
