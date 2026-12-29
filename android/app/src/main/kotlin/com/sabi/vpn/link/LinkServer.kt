package com.sabi.vpn.link

import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The television's end: a few minutes of a very small web server, open only
 * while its QR code is on the screen.
 *
 * It answers three things: the page the phone's camera opens, a sealed
 * package from SABI-VPN on the phone, and - while About shows one - a problem
 * report to read on the phone. One package is taken and then it stops; a few
 * that do not open with the key and it stops too.
 */
class LinkServer(
    private val name: String,
    val key: ByteArray,
    /** The report to serve instead of the link page, and GitHub's form with it in. */
    private val report: Pair<String, String>? = null,
    /** Puts what arrived in place; answers with whether it went, and a line about it. */
    private val take: (ByteArray) -> Pair<Boolean, String> = { false to "" },
) {
    private var socket: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "link").apply { isDaemon = true } }
    private val taken = AtomicBoolean(false)
    private var wrong = 0

    val port get() = socket?.localPort ?: 0

    /** Opens on any free port. False when it cannot. */
    fun start(): Boolean = try {
        val s = ServerSocket()
        s.bind(InetSocketAddress(0), 8)
        socket = s
        Thread({ serve(s) }, "link-accept").apply { isDaemon = true }.start()
        true
    } catch (e: Exception) {
        false
    }

    fun close() {
        try { socket?.close() } catch (e: Exception) { }
        pool.shutdown()
    }

    private fun serve(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (e: Exception) { return }
            try {
                pool.execute { c.use { try { answer(it) } catch (e: Exception) { } } }
            } catch (e: Exception) {
                c.close()
            }
        }
    }

    private fun answer(c: Socket) {
        c.soTimeout = 20_000
        val input = BufferedInputStream(c.getInputStream())
        val first = line(input).split(' ')
        var length = 0
        for (i in 0 until 64) {
            val h = line(input)
            if (h.isEmpty()) break
            if (h.startsWith("content-length:", ignoreCase = true)) length = h.substringAfter(':').trim().toIntOrNull() ?: -1
        }
        val method = first.getOrElse(0) { "" }
        val path = first.getOrElse(1) { "" }.substringBefore('?')
        when {
            // The report's address carries its own secret: the key, in the path.
            report != null && method == "GET" && path == "/" + LinkAddress.encode(key) ->
                reply(c, 200, HTML, LinkPage.report(report.first, report.second).toByteArray())
            report == null && method == "GET" && path == "/" ->
                reply(c, 200, HTML, LinkPage.link(name).toByteArray())
            report == null && method == "POST" && path == "/link" -> receive(c, input, length)
            else -> reply(c, 404, "text/plain", ByteArray(0))
        }
    }

    private fun receive(c: Socket, input: InputStream, length: Int) {
        if (length !in 1..LinkPayload.MAX_SEALED) return reply(c, 413, "text/plain", ByteArray(0))
        val body = ByteArray(length)
        var at = 0
        while (at < length) {
            val n = input.read(body, at, length - at)
            if (n < 0) return
            at += n
        }
        val plain = LinkPayload.open(key, LinkPayload.TO_TV, body)
        if (plain == null) {
            reply(c, 403, "text/plain", ByteArray(0))
            if (synchronized(this) { ++wrong } >= MAX_WRONG) close()
            return
        }
        if (!taken.compareAndSet(false, true)) return reply(c, 410, "text/plain", ByteArray(0))
        val (ok, said) = take(plain)
        // One that could not be used leaves the code good for another try.
        if (!ok) taken.set(false)
        val answer = (if (ok) "1" else "0") + said
        reply(c, 200, "application/octet-stream",
            LinkPayload.seal(key, LinkPayload.TO_PHONE, answer.toByteArray()))
        if (ok) close()
    }

    private fun reply(c: Socket, code: Int, type: String, body: ByteArray) {
        val out = c.getOutputStream()
        out.write(("HTTP/1.1 $code SABI-VPN\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
            "Connection: close\r\n\r\n").toByteArray())
        out.write(body)
        out.flush()
    }

    private fun line(input: InputStream): String {
        val sb = StringBuilder()
        while (sb.length < 4096) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private companion object {
        const val HTML = "text/html; charset=utf-8"
        const val MAX_WRONG = 5
    }
}
