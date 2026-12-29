package com.sabi.vpn.link

import android.content.Context
import android.content.SharedPreferences
import com.sabi.vpn.Accounts
import com.sabi.vpn.AppFiles
import com.sabi.vpn.Secrets
import com.sabi.vpn.data.PROVIDERS
import com.sabi.vpn.data.providerOfFile
import org.json.JSONArray
import org.json.JSONObject
import relay.Relay
import java.io.File

/**
 * What goes into a link and where it lands: the accounts with what each signs
 * in with, the servers already pinned for them, and which sites go around the
 * tunnel. The desktop has no part in this.
 */
object LinkShare {

    /**
     * The split tunnel's sites. Not its apps, which are other apps on a
     * television. Leak protection goes only when somebody has set it: unset
     * means "as Iranian sites is" (guardWanted), and has to stay unset.
     */
    private val SITES_TEXT = setOf("splitMode", "splitIranOff", "splitIranOwn", "splitDomains")
    private val SITES_SWITCH = setOf("splitIran", "webrtcGuard")

    fun sitesOf(saved: Map<String, *>) = JSONObject().apply {
        for ((k, v) in saved) if ((k in SITES_TEXT && v is String) || (k in SITES_SWITCH && v is Boolean)) put(k, v)
    }

    /** Only the names above, and only of their own kind: what arrives is written into the settings. */
    fun sitesIn(o: JSONObject): Map<String, Any> {
        val got = LinkedHashMap<String, Any>()
        for (k in o.keys()) {
            val v = o.get(k)
            if ((k in SITES_TEXT && v is String) || (k in SITES_SWITCH && v is Boolean)) got[k] = v
        }
        return got
    }

    private fun write(prefs: SharedPreferences, values: Map<String, Any>) = prefs.edit().apply {
        for ((k, v) in values) if (v is String) putString(k, v) else if (v is Boolean) putBoolean(k, v)
    }.apply()

    /**
     * A Proton sign-in made for the television. Proton replaces a session's
     * tokens at each use, so one session lives on one device: the phone signs
     * in once more, keeps that only until it is sent, and never uses it.
     */
    class TvProton(val session: String, val name: String, val plan: JSONObject?)

    private val SLOTS = listOf("pw", "session", "proxyUser", "proxyPass")

    /** One account and what it signs in with; null when this device could not use it either. */
    private fun accountOut(ctx: Context, a: JSONObject, active: Boolean): JSONObject? {
        val id = a.optString("id")
        val provider = a.optString("provider")
        val secrets = JSONObject()
        for (s in SLOTS) Secrets.get(ctx, "$s:$id")?.takeIf { it.isNotEmpty() }?.let { secrets.put(s, it) }
        var username = a.optString("username")
        // Adopted from a credential file: the file is the only copy there is.
        if (secrets.length() == 0 && active) Accounts.credentials(ctx, provider)?.let { (user, pass) ->
            if (provider == Accounts.SURFSHARK) {
                username = user
                secrets.put("pw", pass)
            } else secrets.put("proxyUser", user).put("proxyPass", pass)
        }
        val enough = when (provider) {
            Accounts.SURFSHARK -> secrets.has("pw")
            Accounts.FIREFOX -> secrets.has("session")
            // This phone's own session stays on it: see TvProton.
            Accounts.PROTON -> false
            else -> secrets.has("proxyUser") && secrets.has("proxyPass")
        }
        if (!enough) return null
        return JSONObject().put("provider", provider).put("label", a.optString("label"))
            .put("username", username).put("active", active).put("secrets", secrets)
            .apply { a.optJSONObject("plan")?.let { put("plan", it) } }
    }

    /** The whole package. Reads every pinned file: call off the main thread. */
    fun pack(ctx: Context, prefs: SharedPreferences, from: String, ids: Set<String>,
             sites: Boolean, proton: TvProton?): ByteArray {
        val state = Accounts.load(ctx)
        val activeIds = state.optJSONObject("active") ?: JSONObject()
        val rows = state.optJSONArray("accounts") ?: JSONArray()
        val out = JSONArray()
        val providers = HashSet<String>()
        for (i in 0 until rows.length()) {
            val a = rows.getJSONObject(i)
            if (a.optString("id") !in ids) continue
            val p = a.optString("provider")
            accountOut(ctx, a, activeIds.optString(p) == a.optString("id"))?.let { out.put(it); providers.add(p) }
        }
        if (proton != null) {
            out.put(protonOut(proton))
            // This phone's Proton servers go with it when they are off the same list, free or paid.
            if (Relay.protonFleetTier() == if (Accounts.isFree(proton.plan)) "free" else "pro") providers.add(Accounts.PROTON)
        }
        val about = JSONObject().put("v", 1).put("from", from).put("accounts", out)
        if (sites) about.put("sites", sitesOf(prefs.all))
        fun files(dir: File) = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty().asSequence()
        return LinkPayload.pack(about, sequence {
            for (f in files(AppFiles.pinned(ctx)))
                if (providerOfFile(f.name) in providers) yield("pinned/${f.name}" to f.readBytes())
            // What was measured of the servers sent, and nothing of the others'.
            for (f in files(AppFiles.state(ctx))) if (f.name == "reach.json" ||
                f.name.substringBefore('-') in providers) yield("state/${f.name}" to f.readBytes())
        })
    }

    fun protonOut(p: TvProton): JSONObject = JSONObject().put("provider", Accounts.PROTON).put("label", p.name)
        .put("username", p.name).put("active", true).put("secrets", JSONObject().put("session", p.session))
        .apply { p.plan?.let { put("plan", it) } }

    /**
     * What an arrived package put in place: whose accounts, those this device
     * could not keep the secrets of, and Proton sessions that were replaced
     * and are still open at Proton.
     */
    class Landed(val accounts: List<String>, val lost: List<String>, val replaced: List<String>, val sites: Boolean)

    /** Accounts, servers and settings into place. Throws on a package that is not one. */
    fun land(ctx: Context, prefs: SharedPreferences, packed: ByteArray): Landed {
        val root = AppFiles.root(ctx)
        // Aside first: a package that breaks off halfway changes nothing.
        val aside = File(ctx.cacheDir, "link").apply { deleteRecursively(); mkdirs() }
        try {
            val names = ArrayList<String>()
            val about = LinkPayload.unpack(packed) { name, bytes ->
                File(aside, name).apply { parentFile?.mkdirs() }.writeBytes(bytes)
                names.add(name)
            }
            val accounts = about.optJSONArray("accounts") ?: JSONArray()
            for (name in names) {
                val to = File(root, name.replaceFirst("state/", ".state/"))
                // This television's own times are its own.
                if (name == "state/reach.json" && to.isFile) continue
                to.parentFile?.mkdirs()
                File(aside, name).copyTo(to, overwrite = true)
            }
            val added = ArrayList<String>()
            val active = ArrayList<String>()
            val lost = ArrayList<String>()
            val replaced = ArrayList<String>()
            for (i in 0 until accounts.length()) {
                val a = accounts.getJSONObject(i)
                val p = a.optString("provider")
                val user = a.optString("username")
                val s = a.optJSONObject("secrets") ?: continue
                if (p !in PROVIDERS || user.isEmpty()) continue
                val before = if (p == Accounts.PROTON) Accounts.sessionOf(ctx, p, user) else null
                val row = Accounts.put(ctx, p, a.optString("label"), user, password = s.optString("pw"),
                    session = s.optString("session"), proxyUser = s.optString("proxyUser"),
                    proxyPass = s.optString("proxyPass"), plan = a.optJSONObject("plan"))
                // A pass that came from the phone is minutes from its end:
                // forgetting its time has this device buy its own.
                if (p == Accounts.FIREFOX) for (k in listOf("fxAccess", "fxAccessExp", "fxPassExp"))
                    Secrets.drop(ctx, "$k:${row.optString("id")}")
                val id = row.optString("id")
                if (p == Accounts.PROTON) Secrets.drop(ctx, "pvPassExp:$id")
                // A box whose keystore is broken keeps nothing, and would
                // show an account here that can never connect.
                val slot = when (p) {
                    Accounts.SURFSHARK -> "pw"
                    Accounts.FIREFOX, Accounts.PROTON -> "session"
                    else -> "proxyPass"
                }
                if (s.optString(slot).isEmpty() || Secrets.get(ctx, "$slot:$id") != s.optString(slot)) {
                    Accounts.remove(ctx, id)
                    lost.add(p)
                    continue
                }
                if (!before.isNullOrEmpty() && before != s.optString("session")) replaced.add(before)
                added.add(p)
                if (a.optBoolean("active")) active.add(id)
            }
            // Each one added became the one in use; the phone's choice stands.
            for (id in active) Accounts.activate(ctx, id)
            val sites = about.optJSONObject("sites")?.let(::sitesIn).orEmpty()
            if (sites.isNotEmpty()) write(prefs, sites)
            return Landed(added, lost, replaced, sites.isNotEmpty())
        } finally {
            aside.deleteRecursively()
        }
    }
}
