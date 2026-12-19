// Ported from ios/Packages/Discovery/Sources/Discovery/Merge/DeviceRegistry.swift.
package app.telemote.discovery

import app.telemote.core.DeviceId
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol

/**
 * Merges what the strategies find into one entry per TV and protocol.
 *
 * A finding joins an entry of the same protocol that shares a hardware id (UUID, serial, MAC) or has
 * the same MAC address or, when not both MAC addresses are known, the same address; two different
 * MAC addresses without a shared hardware id never merge. Hints (names, models, ids learned before
 * the brand is known) are kept per address and applied to every entry there. Entries keep their id
 * and their place for the whole scan; a known device gives its id, custom name, room and
 * capabilities to the entry that matches it.
 *
 * Not thread-safe: a scan confines it.
 */
internal class DeviceRegistry(private val knownDevices: List<TVDevice>) {
    private class Entry(
        var device: TVDevice,
        var nameRank: RankedName.Rank?,
        val sources: MutableSet<DiscoverySource>,
        var support: TVSupport,
        val isKnown: Boolean,
    )

    private val entries = ArrayList<Entry>()
    private val hints = HashMap<String, HostHint>()

    /** Every entry, in the order it was first found. */
    val results: List<DiscoveryResult>
        get() = entries.map { DiscoveryResult(it.device, it.sources.toSet(), it.support, it.isKnown) }

    /** The TV of every entry, in the same order. */
    val devices: List<TVDevice> get() = entries.map { it.device }

    val isEmpty: Boolean get() = entries.isEmpty()

    fun hasEntry(tvProtocol: TVProtocol, host: String): Boolean =
        entries.any { it.device.tvProtocol == tvProtocol && it.device.host == host }

    /** Merges [candidate], seen at [epochMillis], into the entry it matches, or adds an entry. */
    fun add(candidate: DeviceCandidate, epochMillis: Long) {
        val entry = entries.firstOrNull { isSameTv(it.device, candidate) }
        if (entry != null) merge(candidate, entry, epochMillis) else insert(candidate, epochMillis)
    }

    fun addHint(hint: HostHint, host: String) {
        val previous = hints[host] ?: HostHint()
        val name = hint.name?.takeIf { new -> previous.name.let { it == null || it.rank < new.rank } } ?: previous.name
        val merged = HostHint(
            name = name,
            manufacturer = previous.manufacturer ?: hint.manufacturer,
            model = previous.model ?: hint.model,
            hardwareIds = previous.hardwareIds + hint.hardwareIds,
        )
        hints[host] = merged
        for (entry in entries) {
            if (entry.device.host == host) apply(merged, entry)
        }
    }

    private fun insert(candidate: DeviceCandidate, epochMillis: Long) {
        val known = knownDevices.firstOrNull { isSameTv(it, candidate) }
        val capabilities = when {
            known == null || known.capabilities.isEmpty() -> candidate.capabilities
            else -> known.capabilities
        }
        val device = TVDevice(
            id = known?.id ?: DeviceId.random(),
            tvProtocol = candidate.tvProtocol,
            manufacturer = candidate.manufacturer,
            model = candidate.model,
            name = "",
            customName = known?.customName,
            host = candidate.host,
            port = candidate.port,
            macAddress = candidate.macAddress ?: known?.macAddress,
            room = known?.room ?: candidate.room,
            capabilities = capabilities,
            supportedKeys = known?.supportedKeys.orEmpty(),
            lastSeenEpochMillis = epochMillis,
            hardwareIds = candidate.hardwareIds + known?.hardwareIds.orEmpty(),
        )
        val entry = Entry(
            device = device,
            nameRank = null,
            sources = linkedSetOf(candidate.source),
            support = candidate.support ?: TVSupport.Supported,
            isKnown = known != null,
        )
        if (known != null) {
            entry.sources += DiscoverySource.KnownDevice
            apply(RankedName(known.name, RankedName.Rank.Stored), entry)
        }
        apply(candidate.name, entry)
        hints[candidate.host]?.let { apply(it, entry) }
        entries += entry
    }

    private fun merge(candidate: DeviceCandidate, entry: Entry, epochMillis: Long) {
        if (entry.device.host != candidate.host) {
            entry.device = entry.device.copy(host = candidate.host)
            hints[candidate.host]?.let { apply(it, entry) }
        }
        val device = entry.device
        entry.device = device.copy(
            port = candidate.port ?: device.port,
            macAddress = device.macAddress ?: candidate.macAddress,
            manufacturer = device.manufacturer ?: candidate.manufacturer,
            model = device.model ?: candidate.model,
            room = device.room ?: candidate.room,
            hardwareIds = device.hardwareIds + candidate.hardwareIds,
            capabilities = if (entry.isKnown) device.capabilities else device.capabilities + candidate.capabilities,
            lastSeenEpochMillis = epochMillis,
        )
        candidate.support?.let { entry.support = it }
        entry.sources += candidate.source
        apply(candidate.name, entry)
    }

    private fun apply(name: RankedName?, entry: Entry) {
        if (name == null) return
        val rank = entry.nameRank
        if (rank != null && rank >= name.rank) return
        entry.device = entry.device.copy(name = name.text)
        entry.nameRank = name.rank
    }

    private fun apply(hint: HostHint, entry: Entry) {
        apply(hint.name, entry)
        val device = entry.device
        entry.device = device.copy(
            manufacturer = device.manufacturer ?: hint.manufacturer,
            model = device.model ?: hint.model,
            hardwareIds = device.hardwareIds + hint.hardwareIds,
        )
    }

    companion object {
        /**
         * Same protocol, and a shared hardware id, the same MAC address or (when not both MAC
         * addresses are known) the same host.
         */
        fun isSameTv(device: TVDevice, candidate: DeviceCandidate): Boolean {
            if (device.tvProtocol != candidate.tvProtocol) return false
            if (device.hardwareIds.any { it in candidate.hardwareIds }) return true
            val left = device.macAddress
            val right = candidate.macAddress
            if (left != null && right != null) return left == right
            return device.host == candidate.host
        }
    }
}
