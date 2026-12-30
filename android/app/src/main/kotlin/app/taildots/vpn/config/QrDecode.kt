package app.taildots.vpn.config

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.io.File

// Offline QR decoding with ZXing core under Apache-2.0, without camera permission or Play services.

sealed interface QrResult {
    data class Link(val value: String) : QrResult
    data class SubscriptionUrl(val value: String) : QrResult
    data class Unsupported(val message: String) : QrResult
    data class Unreadable(val message: String) : QrResult
    data object Cancelled : QrResult
}

object QrDecode {
    private const val MAX_FILE_BYTES = 4 * 1024 * 1024
    private const val MAX_DIMENSION = 4096
    private val LINK_SCHEMES = setOf("vless", "trojan", "vmess", "hysteria2", "hy2", "anytls")

    fun decodeFile(file: File): QrResult {
        if (!file.isFile) return QrResult.Unreadable("That picture couldn't be read.")
        if (file.length() > MAX_FILE_BYTES) return QrResult.Unreadable("That picture is too large to read.")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return QrResult.Unreadable("That picture couldn't be read.")
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = runCatching { BitmapFactory.decodeFile(file.path, options) }.getOrNull()
            ?: return QrResult.Unreadable("That picture couldn't be read.")
        return try {
            decodeBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (width / sample > MAX_DIMENSION || height / sample > MAX_DIMENSION) sample *= 2
        return sample
    }

    fun decodeBitmap(bitmap: Bitmap): QrResult {
        if (bitmap.width <= 0 || bitmap.height <= 0) return QrResult.Unreadable("That picture couldn't be read.")
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return decodePixels(bitmap.width, bitmap.height, pixels)
    }

    fun decodePixels(width: Int, height: Int, pixels: IntArray): QrResult {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return QrResult.Unreadable("That picture couldn't be read.")
        val source: LuminanceSource = RGBLuminanceSource(width, height, pixels)
        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8",
        )
        val payload = try {
            MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (e: NotFoundException) {
            return QrResult.Unreadable("No QR code was found in that picture.")
        } catch (e: Exception) {
            return QrResult.Unreadable("That QR code couldn't be read.")
        }
        return classify(payload)
    }

    fun classify(payload: String): QrResult {
        val text = payload.removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return QrResult.Unsupported("That QR code doesn't contain a supported link.")
        if (text.toByteArray(Charsets.UTF_8).size > MAX_LINK_BYTES) {
            return QrResult.Unsupported("That QR code contains too much data for a config link.")
        }
        val scheme = text.substringBefore("://", "").lowercase()
        if (scheme in LINK_SCHEMES) return QrResult.Link(text)
        if (scheme == "https" && runCatching { Subscriptions.validateUrl(text) }.isSuccess) {
            return QrResult.SubscriptionUrl(text)
        }
        return QrResult.Unsupported("That QR code isn't a supported config link or HTTPS subscription URL.")
    }

    fun cleanCapture(file: File) {
        runCatching { if (file.exists()) file.delete() }
    }

    fun cleanAbandoned(dir: File, olderThanMs: Long = 24 * 60 * 60 * 1000L) {
        runCatching {
            val now = System.currentTimeMillis()
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith("qr-") && now - file.lastModified() > olderThanMs) file.delete()
            }
        }
    }
}
