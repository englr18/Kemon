package id.kemon.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * FR-04 regression: on API 34+ (targetSdk 36) starting a foreground service
 * with the `connectedDevice` type crashes with a SecurityException unless
 * the manifest declares both FOREGROUND_SERVICE_CONNECTED_DEVICE and at
 * least one qualifying local-network permission. Unit tests cannot really
 * start a foreground service, so the agreement between the manifest, the
 * service declaration and the runtime type is asserted here instead —
 * this is the earliest place the missing permission can be caught, before
 * any manual testing on a real phone.
 *
 * Crash it guards against:
 * `java.lang.SecurityException: Starting FGS with type connectedDevice
 * targetSDK=36 requires permissions: all of
 * [android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE] and any of
 * [BLUETOOTH_*, CHANGE_NETWORK_STATE, CHANGE_WIFI_STATE,
 * CHANGE_WIFI_MULTICAST_STATE, NFC, TRANSMIT_IR, UWB_RANGING, USB*]`
 */
class ForegroundServiceManifestTest {

    // ---------------------------------------------------------------------
    // Kemon's deliberate qualifier choice: mDNS/DNS-SD over multicast Wi-Fi
    // is the connected-device use (FR-01 discovery, FR-04 re-resolution).
    // Everything else in the qualifying list is unrelated hardware.
    // ---------------------------------------------------------------------

    private val requiredPermissions = listOf(
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
        "android.permission.CHANGE_WIFI_MULTICAST_STATE",
    )

    private val forbiddenQualifiers = listOf(
        // Bluetooth family
        "android.permission.BLUETOOTH",
        "android.permission.BLUETOOTH_ADVERTISE",
        "android.permission.BLUETOOTH_CONNECT",
        "android.permission.BLUETOOTH_SCAN",
        // NFC, infrared, ultra-wideband, USB — unrelated hardware
        "android.permission.NFC",
        "android.permission.TRANSMIT_IR",
        "android.permission.UWB_RANGING",
        "android.permission.USB_DEVICE",
        "android.permission.USB_ACCESSORY",
        // Network/Wi-Fi *state change* qualifiers: Kemon reads network and
        // Wi-Fi state but never changes either, so these stay undeclared too.
        "android.permission.CHANGE_NETWORK_STATE",
        "android.permission.CHANGE_WIFI_STATE",
    )

    // ---------------------------------------------------------------------
    // The manifest and the runtime source, located the same way for both the
    // Gradle module working directory (app/) and the repository root.
    // ---------------------------------------------------------------------

    private fun locate(relative: String): File {
        val start = System.getProperty("user.dir") ?: "."
        var dir = File(start).absoluteFile
        repeat(6) {
            listOf(
                File(dir, relative),
                File(dir, "app/$relative"),
            ).firstOrNull { it.isFile }?.let { return it }
            dir = dir.parentFile ?: return@repeat
        }
        error("could not locate $relative from the unit-test working directory")
    }

    private val manifest: Document by lazy {
        DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(locate("src/main/AndroidManifest.xml"))
    }

    private fun declaredPermissions(): List<String> =
        manifest.getElementsByTagName("uses-permission").toList()
            .map { it.getAttribute("android:name") }

    private fun sessionService(): Element =
        manifest.getElementsByTagName("service").toList()
            .first { it.getAttribute("android:name").endsWith(".session.SessionService") }

    @Test
    fun `the session service declares the connectedDevice type`() {
        val service = sessionService()
        assertEquals("connectedDevice", service.getAttribute("android:foregroundServiceType"))
        assertEquals("false", service.getAttribute("android:exported"))
    }

    @Test
    fun `every permission the connectedDevice type requires at install time is declared`() {
        val declared = declaredPermissions().toSet()
        requiredPermissions.forEach { permission ->
            assertTrue(
                "$permission must be declared: starting the connectedDevice FGS crashes on API 34+ without it",
                permission in declared,
            )
        }
    }

    @Test
    fun `no unrelated connectedDevice qualifier is requested`() {
        val declared = declaredPermissions().toSet()
        forbiddenQualifiers.forEach { permission ->
            assertFalse(
                "$permission is unrelated to Kemon's local Wi-Fi use and must not be declared",
                permission in declared,
            )
        }
    }

    @Test
    fun `the runtime start uses the same foregroundService type the manifest declares`() {
        // The runtime half of the agreement: SessionService must start the
        // FGS with the connectedDevice type on API 34+, matching the
        // declaration asserted above.
        val source = locate("src/main/kotlin/id/kemon/session/SessionService.kt").readText()
        assertTrue(
            "SessionService must start the FGS with ServiceCompat.startForeground",
            source.contains("ServiceCompat.startForeground"),
        )
        assertTrue(
            "SessionService must pass FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE as the runtime type",
            source.contains("ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE"),
        )
    }

    private fun org.w3c.dom.NodeList.toList(): List<Element> =
        (0 until length).map { item(it) as Element }
}