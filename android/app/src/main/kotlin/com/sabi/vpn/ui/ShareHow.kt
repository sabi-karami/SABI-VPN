package com.sabi.vpn.ui

/** A field on the other device: what it is called there, and what goes in it. */
data class ShareRow(val label: String, val holds: Holds, val text: String = "") {
    /** [SAID] is a switch or a field over there, and [text] what it should read. */
    enum class Holds { ADDRESS, PORT, SAID }
}

private fun said(label: String, text: String) = ShareRow(label, ShareRow.Holds.SAID, text)

/**
 * What to do on the other device, in that device's own words, so nothing has
 * to be translated on the way. The desktop says the same (HOW in app.js).
 */
enum class ShareHow(val label: String, val path: List<String>, val rows: List<ShareRow>, val then: String) {
    IPHONE("iPhone",
        listOf("Settings", "Wi-Fi", "(i) beside this network", "Configure Proxy", "Manual"),
        listOf(ShareRow("Server", ShareRow.Holds.ADDRESS), ShareRow("Port", ShareRow.Holds.PORT),
            said("Authentication", "Off")),
        "Save, open any page, and SABI-VPN asks you here to allow it. When you stop sharing, set Configure Proxy " +
            "back to Off: until then that iPhone has no internet on this Wi-Fi."),
    ANDROID("Android",
        listOf("Settings", "Wi-Fi", "this network", "the pencil", "Advanced options", "Proxy", "Manual"),
        listOf(ShareRow("Proxy hostname", ShareRow.Holds.ADDRESS), ShareRow("Proxy port", ShareRow.Holds.PORT)),
        "Save, open any page, and SABI-VPN asks you here to allow it. Browsers and most apps go through. A few " +
            "ignore the Wi-Fi proxy; for those, install SABI-VPN on that phone. Set Proxy back to None when you stop."),
    WINDOWS("Windows",
        listOf("Settings", "Network & internet", "Proxy", "Manual proxy setup", "Set up"),
        listOf(said("Use a proxy server", "On"), ShareRow("Proxy IP address", ShareRow.Holds.ADDRESS),
            ShareRow("Port", ShareRow.Holds.PORT)),
        "Save, open any page, and SABI-VPN asks you here to allow it. When you stop sharing, turn Use a proxy " +
            "server off again on that PC."),
    MAC("Mac",
        listOf("System Settings", "Wi-Fi", "Details beside this network", "Proxies"),
        listOf(said("Web proxy (HTTP)", "On"), said("Secure web proxy (HTTPS)", "On"),
            ShareRow("Server", ShareRow.Holds.ADDRESS), ShareRow("Port", ShareRow.Holds.PORT),
            said("Proxy server requires password", "Off")),
        "The same server and port go in both. Open any page, and SABI-VPN asks you here to allow it. Turn both off " +
            "again when you stop sharing."),
    TELEGRAM("Telegram",
        listOf("Settings", "Data and Storage", "Proxy", "Add Proxy", "SOCKS5"),
        listOf(ShareRow("Server", ShareRow.Holds.ADDRESS), ShareRow("Port", ShareRow.Holds.PORT),
            said("Username", "empty"), said("Password", "empty")),
        "SABI-VPN asks you here to allow it, once for each device. Any app with a proxy setting of its own takes " +
            "the same two, as SOCKS5 or HTTP."),
}
