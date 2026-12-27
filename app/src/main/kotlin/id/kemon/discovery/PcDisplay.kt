package id.kemon.discovery

import id.kemon.pairing.PairedDevice

/** What a device-list row shows under its name. */
enum class DeviceRowSubtitle { LastConnected, Address, None }

/**
 * Display-name ticket (`.scratch/display-name/issues/01`): the PC's Display
 * Name is its headline identity on the main screens; the local network
 * address is diagnostic detail that stays on the per-PC detail screen (A9)
 * and appears only where no name is known yet (ticket requirement 5, e.g. a
 * manually typed PC before pairing completes).
 *
 * Pure and Android-free so the choice is unit-testable at this seam. Stored
 * identity is never rewritten here: a Paired Device whose stored Display
 * Name is the address it was paired at (PairingController's fallback when
 * the PC reported no name) simply yields no name, and callers fall back to
 * non-address copy.
 */
object PcDisplay {
    /** The Paired Device's Display Name, or null when it carries no usable name. */
    fun pairedTitle(device: PairedDevice?): String? {
        val name = device?.displayName?.trim().orEmpty()
        if (name.isEmpty()) return null
        if (name == device?.host?.trim()) return null
        if (IPV4.matches(name)) return null
        return name
    }

    /** True when a discovered PC reports a name of its own (not its address). */
    fun hasReportedName(pc: DiscoveredPc): Boolean {
        val name = pc.name.trim()
        return name.isNotEmpty() && name != pc.host.trim() && !IPV4.matches(name)
    }

    fun rowSubtitle(entry: DeviceListEntry): DeviceRowSubtitle = when {
        entry.isPaired -> DeviceRowSubtitle.LastConnected
        hasReportedName(entry.pc) -> DeviceRowSubtitle.None
        else -> DeviceRowSubtitle.Address
    }

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
}
