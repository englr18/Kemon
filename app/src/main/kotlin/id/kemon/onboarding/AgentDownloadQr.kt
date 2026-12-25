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

    /** Bitmap size for the rendered QR; large enough to scan on-screen. */
    const val SIZE_PX: Int = 512

    /**
     * The encoded module matrix for [contents] (issue #26 AC5): the same
     * contents the downloads link opens. Pure ZXing, unit-testable without
     * Android graphics; decoding this matrix yields exactly [contents].
     */
    fun matrix(contents: String): com.google.zxing.common.BitMatrix? {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        return try {
            QRCodeWriter().encode(contents, BarcodeFormat.QR_CODE, SIZE_PX, SIZE_PX, hints)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Renders the QR for [AgentDownload.RELEASES_URL] as a [SIZE_PX] bitmap,
     * or null when the contents cannot be encoded (the caller then omits it).
     */
    fun bitmap(): Bitmap? {
        val matrix = matrix(AgentDownload.RELEASES_URL) ?: return null
        val bitmap = Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888)
        for (x in 0 until SIZE_PX) {
            for (y in 0 until SIZE_PX) {
                bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        return bitmap
    }
}
