package id.kemon.onboarding

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Encodes [AgentDownload.RELEASES_URL] as a scannable QR code (issue #26,
 * UX-SPEC A1, Q26): the QR payload is read from the one named constant, the
 * same string the downloads link opens, so the two affordances can never
 * drift apart.
 */
object AgentDownloadQr {

    /** The exact string encoded in the QR: always the named download constant. */
    fun payload(): String = AgentDownload.RELEASES_URL

    /**
     * Renders the QR for [payload] as a [sizePx] bitmap, or null when the
     * contents cannot be encoded (the caller then omits the QR).
     */
    fun bitmap(payload: String = payload(), sizePx: Int = 512): Bitmap? {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        return try {
            val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            for (x in 0 until sizePx) {
                for (y in 0 until sizePx) {
                    bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
            bitmap
        } catch (e: Exception) {
            null
        }
    }
}
