package id.kemon.discovery

import id.kemon.pairing.PairedDevice

/** What a device-list row shows under its name. */
enum class DeviceRowSubtitle { LastConnected, Address, None }

/**
 * The PC's name is its headline identity on the main screens; the local
 * network address is diagnostic detail that stays on the per-PC detail
 * screen (A9) and appears only where no name is known yet (e.g. a manually
 * typed PC before pairing completes).
 *
 * Pure and Android-free so the choice is unit-testable at this seam. Stored
 * identity is never rewritten here: a Paired Device whose stored Display
 * Name is the address it was paired at (the pairing fallback when the PC
 * reported no name) simply yields no name, and callers fall back to
 * non-address copy or to the PC's reported (advertised) name.
 */
object PcDisplay {
    /** The Paired Device's Display Name, or null when it carries no usable name. */
    fun pairedTitle(device: PairedDevice?): String? {
        if (device == null) return null
        return usableName(device.displayName, device.host)
    }

    /** True when a discovered PC reports a name of its own (not its address). */
    fun hasReportedName(pc: DiscoveredPc): Boolean =
        usableName(pc.name, pc.host) != null

    fun rowSubtitle(entry: DeviceListEntry): DeviceRowSubtitle = when {
        entry.isPaired -> DeviceRowSubtitle.LastConnected
        hasReportedName(entry.pc) -> DeviceRowSubtitle.None
        else -> DeviceRowSubtitle.Address
    }

    /**
     * A usable name: present, not the address the PC is known at, and not
     * itself an IPv4 literal (a stored address can outlive the host it was
     * cached under when the PC's address later changes).
     */
    private fun usableName(name: String, host: String?): String? {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed == host?.trim()) return null
        if (isIpv4Literal(trimmed)) return null
        return trimmed
    }

    /** Whole-string dotted quad with in-range octets (Regex.matches anchors both ends). */
    private fun isIpv4Literal(value: String): Boolean =
        IPV4.matches(value) && value.split('.').all { it.toInt() in 0..255 }

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
}
