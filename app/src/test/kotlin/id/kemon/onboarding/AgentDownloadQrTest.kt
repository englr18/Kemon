package id.kemon.onboarding

import com.google.zxing.BinaryBitmap
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Issue #26 acceptance 5 (value set by issue #40): the link target and the
 * QR payload both follow the one named [AgentDownload.RELEASES_URL]
 * constant, whose value is exactly the published GitHub Releases URL — any
 * future edit to the baked-in URL fails this test deliberately.
 */
class AgentDownloadQrTest {

    @Test
    fun `RELEASES_URL is exactly the GitHub releases URL`() {
        assertEquals(
            "https://github.com/englr18/Kemon/releases/latest",
            AgentDownload.RELEASES_URL,
        )
    }

    @Test
    fun `the QR decodes back to exactly the named constant`() {
        // AC5: the QR payload is the one named constant the link opens, so
        // changing the constant changes both identically — proven by
        // rendering the matrix and decoding it, not by re-reading the const.
        val matrix = AgentDownloadQr.matrix(AgentDownload.RELEASES_URL)
        assertNotNull(matrix)
        assertEquals(AgentDownload.RELEASES_URL, decode(matrix!!))
    }

    /** Decodes a rendered QR matrix via ZXing's reader (round-trip check). */
    private fun decode(matrix: BitMatrix): String {
        val source = object : com.google.zxing.LuminanceSource(matrix.width, matrix.height) {
            override fun getRow(y: Int, row: ByteArray?): ByteArray {
                val out = row ?: ByteArray(width)
                for (x in 0 until width) {
                    out[x] = if (matrix[x, y]) 0 else 0xFF.toByte()
                }
                return out
            }

            override fun getMatrix(): ByteArray {
                val out = ByteArray(width * height)
                for (y in 0 until height) {
                    for (x in 0 until width) {
                        out[y * width + x] = if (matrix[x, y]) 0 else 0xFF.toByte()
                    }
                }
                return out
            }
        }
        return QRCodeReader().decode(BinaryBitmap(GlobalHistogramBinarizer(source))).text
    }
}
