package com.sabi.vpn.link

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeReader

/**
 * The QR code in one camera frame: its brightness, a byte a pixel, whatever
 * follows that ignored.
 *
 * Read four ways, until one gets it. The first alone, which is what most
 * scanners do, missed 29 of 100 frames of a television's code held close and
 * a little askew, and about one code in a hundred from any angle: the pattern
 * inside it can look like a fourth corner. The global threshold is right for
 * a lit screen, the local one for a room's uneven light, and the reader that
 * looks for several codes tries more than one set of corners.
 */
object QrRead {
    private val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true)

    /** The code in the frame, or null. */
    fun read(grey: ByteArray, w: Int, h: Int): String? {
        val seen = try {
            PlanarYUVLuminanceSource(grey, w, h, 0, 0, w, h, false)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val lit = BinaryBitmap(GlobalHistogramBinarizer(seen))
        val room = BinaryBitmap(HybridBinarizer(seen))
        val ways = listOf<() -> String?>(
            { QRCodeReader().decode(lit, hints).text },
            { QRCodeReader().decode(room, hints).text },
            { QRCodeMultiReader().decodeMultiple(lit, hints).firstOrNull()?.text },
            { QRCodeMultiReader().decodeMultiple(room, hints).firstOrNull()?.text })
        return ways.firstNotNullOfOrNull { way ->
            try {
                way()
            } catch (e: Exception) {
                // Nothing found, or half of one: the next frame is a moment away.
                null
            }
        }
    }
}
