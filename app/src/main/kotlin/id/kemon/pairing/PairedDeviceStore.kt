package id.kemon.pairing

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/**
 * A durable authorization for one PC, stored on the Phone.
 *
 * On the Phone a Paired Device entry represents a PC: [deviceId] is the PC's
 * certificate fingerprint (the same bytes as [pcFp]), and [displayName] is
 * the Phone-side cosmetic label for that PC — the PC's advertised name by
 * default, independently renameable in A9. (Entries saved by older versions
 * were keyed by the Phone's own fingerprint under the Phone's own name;
 * [migrateLegacyEntry] re-keys them on load.)
 */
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

/**
 * Re-keys a pre-fix Phone-side entry (issue #19 addendum). Such entries were
 * saved with `deviceId` == the Phone's fingerprint and the Phone's own name
 * (e.g. "SM-A23"), and every PC overwrote the same slot. An entry whose
 * [PairedDevice.deviceId] matches one of [phoneFingerprints] (the current
 * Phone identity plus any earlier reinstall identities — see
 * [PairedDeviceStore.migrateLegacyEntries]) is re-keyed to its [pcFp]; its
 * movement key, cached address, and timestamps survive untouched. The
 * Display Name survives only when it is not the Phone's own name (an owner
 * A9 rename is kept); otherwise it falls back to the cached host, then the
 * PC fingerprint prefix. Entries already keyed by their PC pass through.
 */
fun migrateLegacyEntry(
    device: PairedDevice,
    phoneFingerprints: List<ByteArray>,
    phoneName: String = phoneDisplayName(),
): PairedDevice {
    val legacy = phoneFingerprints.any { it.contentEquals(device.deviceId) } &&
        !device.deviceId.contentEquals(device.pcFp)
    if (!legacy) return device
    val ownName = device.displayName.trim()
    val displayName = if (ownName.isEmpty() || ownName == phoneName) {
        device.host?.takeIf { it.isNotBlank() }
            ?: "PC " + device.pcFp.idHexString().take(8)
    } else {
        device.displayName
    }
    return device.copy(deviceId = device.pcFp, displayName = displayName)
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

/**
 * The PC fingerprint is the key on the Phone side; a Display Name never
 * selects or replaces an entry. [migrateLegacyEntries] re-keys pre-fix
 * entries (keyed by the Phone's fingerprint) on load — see
 * [migrateLegacyEntry] for the exact rules. The default implementation is
 * a no-op for stores that never held legacy entries (tests, in-memory).
 */
interface PairedDeviceStore {
    fun all(): List<PairedDevice>
    fun findByDeviceId(deviceId: ByteArray): PairedDevice?
    fun save(device: PairedDevice)
    fun revoke(deviceId: ByteArray)

    /** Re-keys legacy entries in place; called once per store load. */
    fun migrateLegacyEntries() = Unit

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
    fun fromJson(json: JSONObject): PairedDevice? = fromJson(json, migration = null)

    /**
     * [migration] applies the pre-fix re-keying ([migrateLegacyEntry]) with
     * the Phone fingerprints known at load time; null means no migration.
     */
    fun fromJson(json: JSONObject, migration: ((PairedDevice) -> PairedDevice)?): PairedDevice? =
        runCatching {
            val legacy = PairedDevice(
                deviceId = decoder.decode(json.getString("deviceId")),
                displayName = json.getString("displayName"),
                pcFp = decoder.decode(json.getString("pcFp")),
                movementKey = decoder.decode(json.getString("movementKey")),
                createdAtMs = json.getLong("createdAtMs"),
                host = json.optStringOrNull("host"),
                port = json.optLongOrNull("port")?.toInt(),
                lastUsedAtMs = json.optLongOrNull("lastUsedAtMs"),
            )
            migration?.invoke(legacy) ?: legacy
        }.getOrNull()

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key)) getString(key) else null

    private fun JSONObject.optLongOrNull(key: String): Long? =
        if (has(key)) getLong(key) else null
}

/**
 * JSON-in-SharedPreferences store; survives restarts and IP/network changes.
 * Loads re-key pre-fix entries (see [migrateLegacyEntry]) once and persist
 * the result, so the Phone-name entry becomes the PC-keyed entry with its
 * keys, address, and any owner rename intact.
 */
class SharedPreferencesPairedDeviceStore(context: Context) : PairedDeviceStore {
    private val prefs = context.applicationContext.getSharedPreferences("kemon_paired", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    override fun all(): List<PairedDevice> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        val array = JSONArray(raw)
        val fingerprints = DeviceIdentity.legacyFingerprints(appContext)
        val loaded = (0 until array.length()).mapNotNull { index ->
            PairedDeviceJson.fromJson(array.getJSONObject(index)) { legacy ->
                migrateLegacyEntry(legacy, fingerprints)
            }
        }
        // Persist the re-keyed form once so later loads are a clean read.
        // (migrateLegacyEntry is idempotent, so this converges immediately.)
        val migrated = loaded.map { migrateLegacyEntry(it, fingerprints) }
        if (migrated != loaded) write(migrated)
        return loaded
    }

    override fun migrateLegacyEntries() {
        val loaded = all()
        val migrated = loaded.map { migrateLegacyEntry(it, DeviceIdentity.legacyFingerprints(appContext)) }
        if (migrated != loaded) write(migrated)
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
