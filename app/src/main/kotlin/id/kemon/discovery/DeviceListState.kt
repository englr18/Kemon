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
 * Rows come from mDNS discovery ([upsert]) or from a manual address typed by
 * the user during FR-02 ([upsertManual]). A manual row and an advertisement
 * for the same IP:port are one PC, so the two paths merge into a single row.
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
        // A live advertisement supersedes a manual row for the same address.
        val manual = manualEntryAt(pc.host, pc.port)
        val previous = entries[pc.instanceId] ?: manual
        val entry = DeviceListEntry(
            pc = pc,
            isOnline = true,
            isPaired = previous?.isPaired ?: false,
            lastUsedAtMs = previous?.lastUsedAtMs,
        )
        val superseded = manual?.pc?.instanceId?.takeIf { it != pc.instanceId }
        val withoutSuperseded = if (superseded == null) entries else entries - superseded
        return copy(entries = withoutSuperseded + (pc.instanceId to entry))
    }

    /**
     * FR-02: a PC typed as IP:port, used when mDNS is blocked. The row is
     * online by default — mDNS does not watch a typed PC, so reachability is
     * proven by the pairing connection itself, which reports its own failures.
     * The row merges with any advertisement for the same address, and
     * re-adding it never duplicates it.
     */
    fun upsertManual(host: String, port: Int): DeviceListState {
        val existing = entryAt(host, port)
        val pc = DiscoveredPc(
            instanceId = existing?.pc?.instanceId ?: "$MANUAL_PREFIX$host:$port",
            name = existing?.pc?.name ?: host,
            host = host,
            port = port,
            protocolVersion = DiscoveryProtocol.SUPPORTED_VERSION,
        )
        return upsert(pc)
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

    /** The row for whichever PC advertises or is typed at this address. */
    private fun entryAt(host: String, port: Int): DeviceListEntry? =
        entries.values.firstOrNull { it.pc.host == host && it.pc.port == port }

    /** The manual (typed) row for this address, if the user typed it. */
    private fun manualEntryAt(host: String, port: Int): DeviceListEntry? =
        entryAt(host, port)?.takeIf { it.pc.instanceId.startsWith(MANUAL_PREFIX) }
}

/** Keys the rows that came from manual entry rather than mDNS. */
private const val MANUAL_PREFIX = "manual:"
