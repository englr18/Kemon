package id.kemon.discovery

/** One row in the Phone's device list. */
data class DeviceListEntry(
    val pc: DiscoveredPc,
    val isOnline: Boolean = true,
    val isPaired: Boolean = false,
    val lastUsedAtMs: Long? = null,
)

/**
 * Immutable device-list model. Read the ordered rows through [devices].
 *
 * FR-01 only populates discovery results, so `isPaired` stays false and
 * `lastUsedAtMs` stays null for every row: until FR-03/FR-04 supply that data,
 * discovered PCs are effectively ordered by online status and name. The
 * "last-used first" and paired-first tie-breaks are ready for those tickets
 * but are not yet asserted by FR-01 behaviour.
 */
data class DeviceListState(
    val entries: Map<String, DeviceListEntry> = emptyMap(),
    val discoveryError: String? = null,
) {
    /** A resolved advertisement is online; any previous pairing history survives. */
    fun upsert(pc: DiscoveredPc): DeviceListState {
        val previous = entries[pc.instanceId]
        val entry = DeviceListEntry(
            pc = pc,
            isOnline = true,
            isPaired = previous?.isPaired ?: false,
            lastUsedAtMs = previous?.lastUsedAtMs,
        )
        return copy(entries = entries + (pc.instanceId to entry))
    }

    /** A lost service stays in the list as an offline row. */
    fun markLost(instanceId: String): DeviceListState {
        val entry = entries[instanceId] ?: return this
        return copy(entries = entries + (instanceId to entry.copy(isOnline = false)))
    }

    fun withError(message: String?): DeviceListState = copy(discoveryError = message)

    /** Last-used PC first, then paired, then online, then name (stable). */
    fun devices(): List<DeviceListEntry> = entries.values.sortedWith(
        compareByDescending<DeviceListEntry> { it.lastUsedAtMs ?: Long.MIN_VALUE }
            .thenByDescending { it.isPaired }
            .thenByDescending { it.isOnline }
            .thenBy { it.pc.name },
    )
}
