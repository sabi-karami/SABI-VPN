package com.sabi.vpn

import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The report behind About's "Report a problem": app/report.py, on a phone.
 * What somebody fixing SABI-VPN would ask for, with whatever says who this
 * person is or where they go left out.
 *
 * Nothing here sends anything. The text is shown in a box that can be
 * edited, and the button opens GitHub's own new-issue page with it; it
 * leaves when the person submits it there. An issue is public, so what goes
 * in is named one by one, and every message goes through [scrub].
 */
object Report {

    private const val NEW_ISSUE = "https://github.com/sabi-karami/SABI-VPN/issues/new"
    /** GitHub refuses an address much longer than this; the rest is cut. */
    private const val URL_MAX = 7000

    private val PROVIDERS = mapOf("prod" to "Surfshark", "ws" to "Windscribe",
        "nv" to "NordVPN", "fx" to "Firefox VPN", "pv" to "Proton VPN")
    private val EXIT = Regex("""\b([a-z]{2}-[a-z]{3})\.(prod|ws|nv|fx|pv)\.[^\s:'"]+""", RegexOption.IGNORE_CASE)
    private val URL = Regex("""\b[a-z][a-z0-9+.-]*://\S+""", RegexOption.IGNORE_CASE)
    private val EMAIL = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")
    private val IP4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    private val IP6 = Regex("""(?<![\w:])(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){7}|""" +
        """(?:[0-9a-f]{1,4}:)*[0-9a-f]{0,4}::[0-9a-f:]*)(?![\w:])""", RegexOption.IGNORE_CASE)
    private val HOST = Regex("""\b(?:[a-z0-9_-]+\.)+[a-z][a-z0-9-]+\b""", RegexOption.IGNORE_CASE)
    private val TOKEN = Regex("""\b(?=\w*\d)[A-Za-z0-9_+/=-]{24,}""")

    /** A preference whose value must never be in a report. */
    private val SECRET = Regex("pass|key|host|pin$|user|domain|token|secret|label|server", RegexOption.IGNORE_CASE)

    /** Every string in the preferences a message may have repeated. */
    fun secretsIn(prefs: Map<String, *>): Set<String> = prefs.entries
        .filter { SECRET.containsMatchIn(it.key) }
        .mapNotNull { it.value as? String }
        .flatMap { it.lines() }.map { it.trim() }.filter { it.length >= 4 }.toSet()

    fun scrub(text: String, secrets: Set<String> = emptySet()): String {
        var t = text
        for (s in secrets.sortedByDescending { it.length }) t = t.replace(s, "<private>")
        t = EXIT.replace(t) { "${it.groupValues[1].lowercase()} ${PROVIDERS[it.groupValues[2].lowercase()]}" }
        t = URL.replace(t, "<url>")
        t = EMAIL.replace(t, "<email>")
        t = IP4.replace(t, "<ip>")
        t = IP6.replace(t, "<ip>")
        t = HOST.replace(t, "<site>")
        return TOKEN.replace(t, "<token>")
    }

    /** One message the app showed: what it said, whether it was a failure, when. */
    data class Message(val text: String, val bad: Boolean, val at: Long)

    /**
     * [facts] in the order given, then the last failed connects out of
     * [failures] (FailureLog), then the last failures among [messages].
     */
    fun build(facts: List<Pair<String, String>>, messages: List<Message>,
              secrets: Set<String> = emptySet(), failures: String = ""): String {
        val connects = failures.split(Regex("\\n(?=\\d{4}-)")).filter { it.isNotBlank() }.takeLast(6)
            .flatMap { it.trimEnd().lines().take(5) }.map {
                // The time apart: nothing in it is an address.
                val at = Regex("^\\d{4}-\\S+ \\S+").find(it)?.value.orEmpty()
                at + scrub(it.removePrefix(at), secrets).take(300)
            }
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val bad = messages.filter { it.bad }.takeLast(8).map {
            "${stamp.format(Date(it.at))}  ${scrub(it.text, secrets).replace(Regex("\\s+"), " ").take(300)}"
        }
        return (listOf("What happened, and what did you expect?", "", "", "") +
            facts.map { (k, v) -> "$k: $v" } +
            listOf("", "Last failed connects", "```") + connects.ifEmpty { listOf("none") } +
            listOf("```", "", "Last errors shown", "```") + bad.ifEmpty { listOf("none") } + "```").joinToString("\n")
    }

    private fun address(title: String, body: String) = NEW_ISSUE +
        "?title=" + URLEncoder.encode(title, "UTF-8") + "&body=" + URLEncoder.encode(body, "UTF-8")

    /** GitHub's form with the text in it. A text too long for an address loses its end. */
    fun issueUrl(title: String, text: String): String {
        var body = text
        while (body.isNotEmpty() && address(title, body).length > URL_MAX)
            body = body.dropLast((body.length / 10).coerceAtLeast(1))
        return address(title, body)
    }
}
