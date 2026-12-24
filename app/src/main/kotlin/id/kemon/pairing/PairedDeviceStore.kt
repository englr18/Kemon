package id.kemon.pairing

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** A durable authorization bound to the Phone's Device Identity. */
data class PairedDevice(
    val deviceId: ByteArray,
    val displayName: String,
    val pcFp: ByteArray,
    val movementKey: ByteArray,
    val createdAtMs: Long,
    /** FR-04: the cached last-known address, targeted first on reconnect. */
    val host: String? = null,
    val port: Int? = null,
    /** The last time a Session ran for this Paired Device; orders the list. */
    val lastUsedAtMs: Long? = null,
) {
    val idHex: String get() = deviceId.idHexString()
}

/** The one hex encoding of a Device Identity (issue #19, A9 route/saved state). */
fun ByteArray.idHexString(): String = joinToString("") { "%02x".format(it) }

/** Reverse of [idHexString]; null when the text is not valid hex bytes. */
fun String?.hexToByteArrayOrNull(): ByteArray? {
    val text = this ?: return null
    if (text.isEmpty() || text.length % 2 != 0) return null
    return runCatching {
        ByteArray(text.length / 2) { index ->
            text.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }.getOrNull()
}

/** Identity is the key; a Display Name never selects or replaces an entry. */
interface PairedDeviceStore {
    fun all(): List<PairedDevice>
    fun findByDeviceId(deviceId: ByteArray): PairedDevice?
    fun save(device: PairedDevice)
    fun revoke(deviceId: ByteArray)

    /**
     * FR-11: rename the entry bound to [deviceId] on this side only. The
     * Display Name is cosmetic and independently renameable on each side;
     * identity, keys and the cached address are untouched, and a same-named
     * other entry is never affected. Returns the renamed entry, or null
     * when no such Paired Device exists.
     */
    fun rename(deviceId: ByteArray, displayName: String): PairedDevice? {
        val existing = findByDeviceId(deviceId) ?: return null
        val renamed = existing.copy(displayName = displayName)
        save(renamed)
        return renamed
    }
}

class InMemoryPairedDeviceStore : PairedDeviceStore {
    private val devices = LinkedHashMap<String, PairedDevice>()
    override fun all(): List<PairedDevice> = devices.values.toList()
    override fun findByDeviceId(deviceId: ByteArray): PairedDevice? = devices[deviceId.idHex()]
    override fun save(device: PairedDevice) { devices[device.idHex] = device }
    override fun revoke(deviceId: ByteArray) { devices.remove(deviceId.idHex()) }
}

/**
 * Pure JSON codec for the persisted Paired Devices, kept free of Android
 * types so the migration of older entries (before FR-04 cached the address)
 * is unit-testable on the JVM. Identity stays the key; the Display Name and
 * the address are data.
 */
internal object PairedDeviceJson {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun toJson(device: PairedDevice): JSONObject = JSONObject().apply {
        put("deviceId", encoder.encodeToString(device.deviceId))
        put("displayName", device.displayName)
        put("pcFp", encoder.encodeToString(device.pcFp))
        put("movementKey", encoder.encodeToString(device.movementKey))
        put("createdAtMs", device.createdAtMs)
        device.host?.let { put("host", it) }
        device.port?.let { put("port", it) }
        device.lastUsedAtMs?.let { put("lastUsedAtMs", it) }
    }

    /** Returns null for any entry this version cannot use. */
    fun fromJson(json: JSONObject): PairedDevice? = runCatching {
        PairedDevice(
            deviceId = decoder.decode(json.getString("deviceId")),
            displayName = json.getString("displayName"),
            pcFp = decoder.decode(json.getString("pcFp")),
            movementKey = decoder.decode(json.getString("movementKey")),
            createdAtMs = json.getLong("createdAtMs"),
            host = json.optStringOrNull("host"),
            port = json.optLongOrNull("port")?.toInt(),
            lastUsedAtMs = json.optLongOrNull("lastUsedAtMs"),
        )
    }.getOrNull()

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key)) getString(key) else null

    private fun JSONObject.optLongOrNull(key: String): Long? =
        if (has(key)) getLong(key) else null
}

/** JSON-in-SharedPreferences store; survives restarts and IP/network changes. */
class SharedPreferencesPairedDeviceStore(context: Context) : PairedDeviceStore {
    private val prefs = context.applicationContext.getSharedPreferences("kemon_paired", Context.MODE_PRIVATE)

    override fun all(): List<PairedDevice> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        val array = JSONArray(raw)
        return (0 until array.length()).mapNotNull { index ->
            PairedDeviceJson.fromJson(array.getJSONObject(index))
        }
    }

    override fun findByDeviceId(deviceId: ByteArray): PairedDevice? =
        all().firstOrNull { it.deviceId.contentEquals(deviceId) }

    override fun save(device: PairedDevice) {
        val kept = all().filterNot { it.deviceId.contentEquals(device.deviceId) }.toMutableList()
        kept.add(device)
        write(kept)
    }

    override fun revoke(deviceId: ByteArray) {
        write(all().filterNot { it.deviceId.contentEquals(deviceId) })
    }

    private fun write(devices: List<PairedDevice>) {
        val array = JSONArray()
        devices.forEach { array.put(PairedDeviceJson.toJson(it)) }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    companion object {
        private const val KEY = "devices"
    }
}

private fun ByteArray.idHex(): String = idHexString()
