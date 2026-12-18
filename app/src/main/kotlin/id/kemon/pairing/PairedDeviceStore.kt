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
) {
    val idHex: String get() = deviceId.joinToString("") { "%02x".format(it) }
}

/** Identity is the key; a Display Name never selects or replaces an entry. */
interface PairedDeviceStore {
    fun all(): List<PairedDevice>
    fun findByDeviceId(deviceId: ByteArray): PairedDevice?
    fun save(device: PairedDevice)
    fun revoke(deviceId: ByteArray)
    fun clear()
}

class InMemoryPairedDeviceStore : PairedDeviceStore {
    private val devices = LinkedHashMap<String, PairedDevice>()
    override fun all(): List<PairedDevice> = devices.values.toList()
    override fun findByDeviceId(deviceId: ByteArray): PairedDevice? = devices[deviceId.idHex()]
    override fun save(device: PairedDevice) { devices[device.idHex] = device }
    override fun revoke(deviceId: ByteArray) { devices.remove(deviceId.idHex()) }
    override fun clear() = devices.clear()
}

/** JSON-in-SharedPreferences store; survives restarts and IP/network changes. */
class SharedPreferencesPairedDeviceStore(context: Context) : PairedDeviceStore {
    private val prefs = context.applicationContext.getSharedPreferences("kemon_paired", Context.MODE_PRIVATE)
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    override fun all(): List<PairedDevice> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        val array = JSONArray(raw)
        return (0 until array.length()).mapNotNull { index -> fromJson(array.getJSONObject(index)) }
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

    override fun clear() = prefs.edit().remove(KEY).apply()

    private fun write(devices: List<PairedDevice>) {
        val array = JSONArray()
        devices.forEach { array.put(toJson(it)) }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private fun toJson(device: PairedDevice) = JSONObject().apply {
        put("deviceId", encoder.encodeToString(device.deviceId))
        put("displayName", device.displayName)
        put("pcFp", encoder.encodeToString(device.pcFp))
        put("movementKey", encoder.encodeToString(device.movementKey))
        put("createdAtMs", device.createdAtMs)
    }

    private fun fromJson(json: JSONObject): PairedDevice? = runCatching {
        PairedDevice(
            deviceId = decoder.decode(json.getString("deviceId")),
            displayName = json.getString("displayName"),
            pcFp = decoder.decode(json.getString("pcFp")),
            movementKey = decoder.decode(json.getString("movementKey")),
            createdAtMs = json.getLong("createdAtMs"),
        )
    }.getOrNull()

    companion object {
        private const val KEY = "devices"
        private fun ByteArray.idHex(): String = joinToString("") { "%02x".format(it) }
    }
}

private fun ByteArray.idHex(): String = joinToString("") { "%02x".format(it) }
