package com.sabi.vpn

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {

    private fun rel(tag: String, draft: Boolean = false, pre: Boolean = false) = JSONObject()
        .put("tag_name", tag).put("draft", draft).put("prerelease", pre)
        .put("html_url", "https://github.com/sabi-karami/SABI-VPN/releases/tag/$tag")

    @Test
    fun numbers() {
        assertEquals(listOf(1, 2, 0, 0), Updates.parse("android-v1.2"))
        assertEquals(listOf(0, 2, 0, 0), Updates.parse("0.2.0"))
        assertEquals(listOf(1, 2, 0, 0), Updates.parse("v1.2"))
        assertNull(Updates.parse("dev"))
        assertNull(Updates.parse("desktop-v1.0"))
    }

    @Test
    fun onlyAndroidsOwnPublishedReleases() {
        val list = JSONArray()
            .put(rel("desktop-v9.0"))
            .put(rel("android-v0.3.0", draft = true))
            .put(rel("android-v0.4.0", pre = true))
            .put(rel("android-v0.2.1"))
            .put(rel("android-v0.2.0"))
        val a = Updates.compare("0.2.0", list)
        assertTrue(a.ok)
        assertEquals("0.2.1", a.latest)
        assertTrue(a.newer)
        assertTrue(a.url.endsWith("android-v0.2.1"))
    }

    @Test
    fun oneReleaseForEveryApp() {
        val shared = { tag: String, names: List<String> ->
            rel(tag).put("assets", JSONArray().also { all ->
                names.forEach { all.put(JSONObject().put("name", it)
                    .put("browser_download_url", "https://github.com/sabi-karami/SABI-VPN/releases/download/$tag/$it")) }
            })
        }
        val list = JSONArray()
            .put(shared("v0.5.1", listOf("SABI-VPN-windows-x64-v0.5.1.zip")))
            .put(shared("v0.5.0", listOf("SABI-VPN-windows-x64-v0.5.0.zip", "sabi-vpn-android-v0.5.0.apk")))
            .put(rel("android-v0.4.4"))
        val a = Updates.compare("0.4.4", list)
        assertTrue(a.newer)
        assertEquals("0.5.0", a.latest)
        assertEquals("https://github.com/sabi-karami/SABI-VPN/releases/download/v0.5.0/sabi-vpn-android-v0.5.0.apk", a.apk)
        assertFalse(Updates.compare("0.5.0", list).newer)
    }

    @Test
    fun theSameIsNotNewer() {
        assertFalse(Updates.compare("0.2.1", JSONArray().put(rel("android-v0.2.1"))).newer)
    }

    @Test
    fun theApkIsGitHubsOnly() {
        val asset = { name: String, url: String ->
            JSONObject().put("name", name).put("browser_download_url", url) }
        val good = rel("android-v0.4.0").put("assets", JSONArray()
            .put(asset("notes.txt", "https://github.com/x/notes.txt"))
            .put(asset("sabi-vpn-android-v0.4.0.apk", "https://github.com/x/sabi-vpn-android-v0.4.0.apk")))
        assertEquals("https://github.com/x/sabi-vpn-android-v0.4.0.apk",
            Updates.compare("0.3.0", JSONArray().put(good)).apk)
        val off = rel("android-v0.4.0").put("assets", JSONArray()
            .put(asset("sabi-vpn-android-v0.4.0.apk", "https://evil.example/a.apk")))
        assertEquals("", Updates.compare("0.3.0", JSONArray().put(off)).apk)
    }

    @Test
    fun nothingToCompare() {
        assertFalse(Updates.compare("0.2.0", JSONArray().put(rel("desktop-v1.0"))).ok)
    }
}
