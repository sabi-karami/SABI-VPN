package com.sabi.vpn.link

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * What a phone hands a television, and how it is wrapped for the way there.
 *
 * The two are on the same home network with nothing in common beforehand, so
 * the television makes a key and shows it in a QR code: whoever can see the
 * screen can send to it, and nobody listening on the Wi-Fi can read what is
 * sent. Everything both ways is AES-256-GCM under that key, which also means
 * a wrong key, a changed byte or a message for the other direction is
 * refused rather than half believed.
 */
object LinkPayload {

    const val KEY_BYTES = 32
    /** A phone's whole pinned folder is a megabyte or two once packed. */
    const val MAX_SEALED = 24 * 1024 * 1024
    private const val MAX_OPEN = 160L * 1024 * 1024
    private const val MAX_FILES = 20_000
    private const val IV = 12
    private const val TAG = 128

    /** To the television, and its answer. Bound in, so neither passes for the other. */
    const val TO_TV = "sabi-vpn-link-1 to-tv"
    const val TO_PHONE = "sabi-vpn-link-1 to-phone"

    fun newKey(): ByteArray = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }

    fun seal(key: ByteArray, way: String, plain: ByteArray): ByteArray {
        val iv = ByteArray(IV).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG, iv))
        c.updateAAD(way.toByteArray())
        return iv + c.doFinal(plain)
    }

    /** Null for anything not sealed with this key for this direction. */
    fun open(key: ByteArray, way: String, sealed: ByteArray): ByteArray? {
        if (sealed.size < IV + TAG / 8) return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG, sealed, 0, IV))
            c.updateAAD(way.toByteArray())
            c.doFinal(sealed, IV, sealed.size - IV)
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    /** [about] is link.json; [files] are the pinned configs and what was measured of them. */
    fun pack(about: JSONObject, files: Sequence<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put(ABOUT, about.toString().toByteArray())
            for ((name, bytes) in files) if (fileAllowed(name)) put(name, bytes)
        }
        return out.toByteArray()
    }

    /**
     * Reads a package: link.json first, then each file to [file]. A name that
     * is not one of ours ends it - the names become paths, and one with a
     * "../" in it would be written wherever it liked.
     */
    fun unpack(packed: ByteArray, file: (String, ByteArray) -> Unit): JSONObject {
        var about: JSONObject? = null
        var total = 0L
        var count = 0
        ZipInputStream(ByteArrayInputStream(packed)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (++count > MAX_FILES) throw IOException("too many files")
                val bytes = ByteArrayOutputStream()
                val buf = ByteArray(1 shl 14)
                while (true) {
                    val n = zip.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_OPEN) throw IOException("too large")
                    bytes.write(buf, 0, n)
                }
                when {
                    about == null && e.name == ABOUT -> about = JSONObject(bytes.toString("UTF-8"))
                    about != null && fileAllowed(e.name) -> file(e.name, bytes.toByteArray())
                    else -> throw IOException("not a SABI-VPN link")
                }
            }
        }
        val got = about ?: throw IOException("not a SABI-VPN link")
        if (got.optInt("v") != 1) throw IOException("made by a newer SABI-VPN")
        return got
    }

    private val PINNED = Regex("^pinned/[A-Za-z0-9][A-Za-z0-9 ._()+@-]{0,180}\\.ovpn$")
    private val STATE = Regex("^state/([a-z]{2,20}-meta|windscribe-fleet|proton-fleet|reach)\\.json$")

    fun fileAllowed(name: String) = (PINNED.matches(name) || STATE.matches(name)) && ".." !in name

    private const val ABOUT = "link.json"
}
