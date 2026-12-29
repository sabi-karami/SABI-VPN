package com.sabi.vpn.link

/**
 * The two pages a television serves to a phone's browser. Plain and small:
 * they are read once, on whatever browser the camera opens.
 */
object LinkPage {

    private const val DOWNLOAD = "https://github.com/sabi-karami/SABI-VPN/releases"

    private const val STYLE = "body{margin:0;background:#09090e;color:#f0f3f2;font:17px/1.5 system-ui,sans-serif;" +
        "padding:14vh 28px 40px;max-width:30em}h1{font-size:30px;line-height:1.15;margin:0 0 12px}" +
        "p{color:#a5afac;margin:0 0 26px}a.go{display:block;background:#4adbad;color:#08281f;font-weight:700;" +
        "text-align:center;text-decoration:none;border-radius:14px;padding:17px}" +
        "a.quiet{color:#6fe3c8}pre{white-space:pre-wrap;word-break:break-word;font:12.5px/1.5 ui-monospace,monospace;" +
        "color:#c9d2cf;border-top:1px solid #23272b;padding-top:18px;margin-top:28px}"

    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")

    private fun page(title: String, body: String) = "<!DOCTYPE html><html lang=en><meta charset=utf-8>" +
        "<meta name=viewport content=\"width=device-width,initial-scale=1\"><title>${esc(title)}</title>" +
        "<style>$STYLE</style><body>$body</body></html>"

    /**
     * Hands the key in this page's own address to SABI-VPN. The key is read here,
     * in the browser: it is after the #, so the television never saw it asked for.
     * The address is the one the phone reached this page at.
     */
    fun link(tv: String) = page("Link to ${tv}", """
        <h1>Link ${esc(tv)} to SABI-VPN on this phone</h1>
        <p>SABI-VPN opens and asks which accounts to send. Nothing is sent before you say so.</p>
        <a class=go id=go href="#">Open in SABI-VPN</a>
        <p style="margin-top:22px">SABI-VPN not on this phone, or older than 0.5? <a class=quiet href="$DOWNLOAD">Get it here</a>,
        then scan the code again.</p>
        <script>var k=location.hash.slice(1);
        if(/^[A-Za-z0-9_-]{43}(\.[A-Za-z0-9_-]+)?${'$'}/.test(k))document.getElementById('go').href=
        '${LinkAddress.SCHEME}://'+location.host+'/?n=${LinkAddress.nameOut(tv)}#'+k;</script>""")

    fun report(text: String, issue: String) = page("SABI-VPN problem report", """
        <h1>Report a problem</h1>
        <p>Passwords, account names, addresses and sites are left out. GitHub shows it to you once more, where you
        can change it. Issues are public.</p>
        <a class=go href="${esc(issue)}">Open on GitHub</a><pre>${esc(text)}</pre>""")
}
