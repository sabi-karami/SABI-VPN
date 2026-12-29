package com.sabi.vpn

import relay.Relay

/**
 * android.util.Log, and the app's own log as well (journal.go): what somebody
 * sends when something does not work. Android's can be read only with a cable.
 *
 * These lines are kept on the phone's disk, so none of them may name a site.
 */
object Log {
    fun d(tag: String, text: String) { android.util.Log.d(tag, text); note(Relay.LogDetail, text) }
    fun i(tag: String, text: String) { android.util.Log.i(tag, text); note(Relay.LogInfo, text) }
    fun w(tag: String, text: String, e: Throwable? = null) {
        android.util.Log.w(tag, text, e); note(Relay.LogWarn, said(text, e))
    }
    fun e(tag: String, text: String, e: Throwable? = null) {
        android.util.Log.e(tag, text, e); note(Relay.LogError, said(text, e))
    }

    private fun said(text: String, e: Throwable?) = if (e == null) text else "$text: $e"

    private fun note(level: Long, text: String) = try {
        Relay.noteLine(level, "app", text, false)
    } catch (e: Throwable) {
        // The core is not there in a unit test, and a log is not worth a crash.
    }
}
