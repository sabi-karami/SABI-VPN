package com.sabi.vpn

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The last connects that failed, and what each server said, kept on the phone
 * for "Report a problem": the messages in the app are gone when it is closed,
 * which is often the first thing somebody does. The desktop's
 * connect-errors.log. Never sent anywhere by itself.
 */
object FailureLog {

    private const val MAX = 32_000

    private fun file(ctx: Context) = File(ctx.filesDir, "connect-errors.log")

    /** One failure as the file has it; "" for what is not one worth keeping. */
    fun entry(why: String, said: String, at: Long): String {
        if (why.isBlank() || why.startsWith("cancelled")) return ""
        // The servers' words belong to a race: any other failure would be
        // given those of a race before it. A whole place refusing says it all
        // itself, and the race after it asked other places.
        val theirs = if (listOf("all-refused", "turned-away").any(why::startsWith)) said.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            else emptyList()
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(at)) +
            "  " + why.replace(Regex("\\s+"), " ") + "\n" + theirs.joinToString("") { "    $it\n" }
    }

    /** The end of [text], from the start of an entry. */
    fun tail(text: String, max: Int = MAX): String {
        if (text.length <= max) return text
        val cut = text.takeLast(max)
        val at = Regex("^\\d{4}-", RegexOption.MULTILINE).findAll(cut).firstOrNull { it.range.first > 0 }
        return if (at == null) "" else cut.substring(at.range.first)
    }

    /** Best effort: a failure that cannot be written down is still only said. */
    @Synchronized
    fun add(ctx: Context, why: String, said: String) {
        try {
            val more = entry(why, said, System.currentTimeMillis())
            if (more.isEmpty()) return
            val f = file(ctx)
            f.appendText(more)
            if (f.length() > MAX * 2) f.writeText(tail(f.readText()))
        } catch (e: Exception) {
            Log.w(SabiVpnService.TAG, "failure log: ${e.message}")
        }
    }

    fun read(ctx: Context): String = try { file(ctx).readText() } catch (e: Exception) { "" }
}
