package id.kemon.discovery

import id.kemon.pairing.PairedDevice

/** How a device-list row was learned; replaces instance-id prefix sniffing. */
enum class DeviceListOrigin { Discovered, Manual, PairedStore }

/** One row in the Phone's device list, in either A2 section. */
data class DeviceListEntry(
    val pc: DiscoveredPc,
    val isOnline: Boolean = true,
    val lastUsedAtMs: Long? = null,
    /** The paired entry behind a Paired row; null for discovered/manual rows. */
    val pairedDevice: PairedDevice? = null,
    val origin: DeviceListOrigin = DeviceListOrigin.Discovered,
) {
    /** Single source of truth for the A2 section a row belongs to. */
    val isPaired: Boolean get() = pairedDevice != null
}

/**
 * Immutable device-list model. Read the ordered rows through [devices], or
 * the A2 sections through [paired] and [discovered] (issue #19, UX-SPEC A2).
 *
 * Rows come from mDNS discovery ([upsert]), from a manual address typed by
 * the user during FR-02 ([upsertManual]), or from the Paired Device store
 * ([applyPaired]). A paired PC is listed under Paired even while offline or
 * undiscovered, so [applyPaired] synthesizes a peerless row for every
 * Paired Device the advertisements have not produced yet. A manual row and
 * an advertisement for the same IP:port are one PC and merge into one row;
 * a paired row and an advertisement for the same PC are likewise one row,
 * shown under Paired with the Phone-side Display Name.
 */
data class DeviceListState(
    val entries: Map<String, DeviceListEntry> = emptyMap(),
    val discoveryError: String? = null,
) {
    /** A resolved advertisement is online; any pairing history survives. */
    fun upsert(pc: DiscoveredPc): DeviceListState {
        // A live advertisement supersedes a manual or store-synthesized row
        // for the same address; all three are the same PC.
        val manual = manualEntryAt(pc.host, pc.port)
        val synthetic = pairedSyntheticAt(pc.host, pc.port)
        val previous = entries[pc.instanceId] ?: manual ?: synthetic
        val paired = previous?.pairedDevice
        val entry = DeviceListEntry(
            // The Paired row shows the Phone-side Display Name (per-side
            // cosmetic label, UX-SPEC A2/Q18), not the advertised name —
            // unless the stored Display Name carries no usable name (the
            // address it was paired at), where the advertised name titles
            // the row instead. Stored identity is untouched either way.
            pc = if (paired != null) {
                pc.copy(name = PcDisplay.pairedTitle(paired) ?: pc.name)
            } else {
                pc
            },
            isOnline = true,
            lastUsedAtMs = paired?.lastUsedAtMs ?: previous?.lastUsedAtMs,
            pairedDevice = paired,
            origin = DeviceListOrigin.Discovered,
        )
        val superseded = listOfNotNull(manual, synthetic)
            .map { it.pc.instanceId }
            .filter { it != pc.instanceId }
            .toSet()
        val withoutSuperseded = if (superseded.isEmpty()) entries else entries - superseded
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
        val merged = upsert(pc)
        // A fresh manual row keeps its Manual origin (the superseded-row
        // merge in upsert stamps Discovered); a merge into an existing row
        // keeps that row's origin and pairing state.
        return if (existing == null) {
            val key = pc.instanceId
            val row = merged.entries[key]
            if (row == null) merged else merged.copy(
                entries = merged.entries + (key to row.copy(origin = DeviceListOrigin.Manual)),
            )
        } else {
            merged
        }
    }

    /**
     * A lost service, by origin (issue #19 manual-testing fix; UX-SPEC A2):
     *
     * - **Paired** rows (pairedDevice != null, incl. store-synthesized ones)
     *   stay and flip offline — Paired lists every Paired Device including
     *   offline ones.
     * - **Discovered** unpaired rows are removed: Discovered shows PCs that
     *   are actually discovered. A lingering offline row blocked the
     *   causes-plus-Retry empty state (AC5 could not be exercised after the
     *   agent quit). Re-advertisement re-adds the row online via [upsert].
     * - **Manual** rows stay and flip offline: the user typed the PC on
     *   purpose and mDNS never watches it, so a lost event for its instance
     *   id must not silently drop an explicitly added row.
     */
    fun markLost(instanceId: String): DeviceListState {
        val entry = entries[instanceId] ?: return this
        return when {
            entry.isPaired || entry.origin == DeviceListOrigin.Manual ->
                copy(entries = entries + (instanceId to entry.copy(isOnline = false)))
            else ->
                copy(entries = entries - instanceId)
        }
    }

    fun withError(message: String?): DeviceListState = copy(discoveryError = message)

    /**
     * FR-04 + issue #19: reconcile the rows with the Paired Device store.
     * Every Paired Device gets a Paired row — matched to its discovered row
     * when one exists at the cached address, synthesized offline otherwise —
     * and a row whose Paired Device has left the store (removed in A9) is
     * dropped, whatever its origin/key. Online it refreshed correctly
     * before; offline it left the stale Paired row behind until relaunch
     * (issue #19 manual-testing defect 1).
     */
    fun applyPaired(devices: List<PairedDevice>): DeviceListState {
        val liveIds = devices.map { it.idHex }.toSet()
        val updated = LinkedHashMap<String, DeviceListEntry>()
        entries.forEach { (key, entry) ->
            val paired = entry.pairedDevice
            if (paired != null && paired.idHex !in liveIds) {
                // Removed from the store: the row goes, online or offline.
            } else {
                updated[key] = entry
            }
        }

        devices.forEach { device ->
            val host = device.host
            val port = device.port
            val existing = updated.values.firstOrNull {
                it.pairedDevice?.idHex == device.idHex
            } ?: if (host != null && port != null) {
                updated.values.firstOrNull {
                    it.pc.host == host && it.pc.port == port && it.pairedDevice == null
                }
            } else {
                null
            }
            if (existing != null) {
                updated[existing.pc.instanceId] = existing.copy(
                    // Same display choice as upsert: Display Name when
                    // usable, otherwise the row's existing (advertised) name.
                    pc = existing.pc.copy(
                        name = PcDisplay.pairedTitle(device) ?: existing.pc.name,
                    ),
                    pairedDevice = device,
                    lastUsedAtMs = device.lastUsedAtMs ?: existing.lastUsedAtMs,
                )
            } else {
                val instanceId = "$PAIRED_PREFIX${device.idHex}"
                updated[instanceId] = DeviceListEntry(
                    pc = DiscoveredPc(
                        instanceId = instanceId,
                        name = device.displayName,
                        host = host ?: "",
                        port = port ?: 0,
                        protocolVersion = DiscoveryProtocol.SUPPORTED_VERSION,
                    ),
                    isOnline = false,
                    pairedDevice = device,
                    lastUsedAtMs = device.lastUsedAtMs,
                    origin = DeviceListOrigin.PairedStore,
                )
            }
        }
        return copy(entries = updated)
    }

    /** Last-used PC first, then paired, then online, then name (stable). */
    fun devices(): List<DeviceListEntry> = entries.values.sortedWith(
        compareByDescending<DeviceListEntry> { it.lastUsedAtMs ?: Long.MIN_VALUE }
            .thenByDescending { it.isPaired }
            .thenByDescending { it.isOnline }
            .thenBy { it.pc.name },
    )

    /** A2 Paired section: every Paired Device, last-used first, offline included. */
    fun paired(): List<DeviceListEntry> = devices().filter { it.isPaired }

    /** A2 Discovered section: unpaired PCs only, never a duplicate of Paired. */
    fun discovered(): List<DeviceListEntry> = devices().filter { !it.isPaired }

    /** The row for whichever PC advertises or is typed at this address. */
    private fun entryAt(host: String, port: Int): DeviceListEntry? =
        entries.values.firstOrNull { it.pc.host == host && it.pc.port == port }

    /** The manual (typed) row for this address, if the user typed it. */
    private fun manualEntryAt(host: String, port: Int): DeviceListEntry? =
        entryAt(host, port)?.takeIf { it.origin == DeviceListOrigin.Manual }

    /** The offline row synthesized from the store for this address, if any. */
    private fun pairedSyntheticAt(host: String, port: Int): DeviceListEntry? =
        entryAt(host, port)?.takeIf { it.origin == DeviceListOrigin.PairedStore }
}

/** Keys the rows that came from manual entry rather than mDNS. */
private const val MANUAL_PREFIX = "manual:"

/** Keys the offline rows synthesized from the Paired Device store. */
private const val PAIRED_PREFIX = "paired:"
