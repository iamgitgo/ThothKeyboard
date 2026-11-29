// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream

/**
 * Thoth F: photo / screenshot to text.
 *
 * Decision (license + privacy): Google ML Kit text recognition was NOT used. It is a closed-source SDK (ML Kit terms, not
 * GPL-compatible to ship inside this GPL-3 fork) and its common layer carries Google usage telemetry, which breaks the
 * "no analytics, nothing leaves the phone except to the Mac" rule. Instead the picked image is shrunk on the phone and
 * sent to the Mac route `/v1/ocr` (Apple Vision, same Bearer token, Tailscale only, gated by [ThothPrivacy] as
 * "Photo to text", image kept only in memory on both sides). Offline mode blocks it like every other network feature.
 *
 * The result waits here (memory only, [TTL_MS]) until the keyboard can show it in the preview bar.
 */
object ThothOcr {
    const val TTL_MS = 5 * 60_000L

    class Scan(val text: String, val at: Long)

    @Volatile private var pending: Scan? = null

    fun store(text: String, now: Long = System.currentTimeMillis()) { pending = Scan(text, now) }

    /** The waiting scan, or null when none / older than [TTL_MS] (then it is dropped). */
    fun peek(now: Long = System.currentTimeMillis()): Scan? {
        val s = pending ?: return null
        if (now - s.at > TTL_MS) { pending = null; return null }
        return s
    }

    fun clear() { pending = null }

    /** Decode the picked image (any size) into a JPEG of at most [ThothVault.OCR_MAX_SIDE] px / [ThothVault.OCR_MAX_BYTES]. Blocking. */
    fun prepare(cr: ContentResolver, uri: Uri): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        (cr.openInputStream(uri) ?: throw HermesException("Could not open that image")).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw HermesException("That file is not an image")
        val opts = BitmapFactory.Options().apply { inSampleSize = ThothVault.sampleSize(bounds.outWidth, bounds.outHeight) }
        var bmp = (cr.openInputStream(uri) ?: throw HermesException("Could not open that image")).use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw HermesException("Could not read that image")
        val (tw, th) = ThothVault.scaledSize(bmp.width, bmp.height)
        if (tw != bmp.width || th != bmp.height) bmp = Bitmap.createScaledBitmap(bmp, tw, th, true)
        val rotation = try {
            cr.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) { ExifInterface.ORIENTATION_NORMAL }
        degrees(rotation).takeIf { it != 0 }?.let { d ->
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(d.toFloat()) }, true)
        }
        for (q in intArrayOf(90, 78, 62, 45)) {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, q, out)
            if (out.size() <= ThothVault.OCR_MAX_BYTES) return out.toByteArray()
        }
        throw HermesException("Image is too large")
    }

    fun degrees(exif: Int) = when (exif) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }
}
