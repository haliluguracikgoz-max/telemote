package app.telemote.core

import java.text.BreakIterator
import java.util.Locale

/**
 * How the repository recognizes a saved TV again and merges fresh data into it. The rules match the
 * discovery registry's, so discovery and the repository agree on what "the same TV" is: the same
 * protocol, then the MAC address (decisive when both are known), a shared hardware id, or the same
 * host.
 */
internal object DeviceMatching {
    /** How strongly a saved TV matches; earlier entries are stronger. */
    enum class Strength { Id, MacAddress, HardwareId, Host }

    /**
     * Hardware ids a TV report may add, and their longest accepted length: a TV cannot grow the
     * saved list without bound.
     */
    const val MAXIMUM_HARDWARE_IDS: Int = 32
    const val MAXIMUM_HARDWARE_ID_LENGTH: Int = 128

    /** How [saved] matches [device], or null when they are different TVs. */
    fun strength(saved: TVDevice, device: TVDevice): Strength? {
        if (saved.id == device.id) return Strength.Id
        if (saved.tvProtocol != device.tvProtocol) return null
        val left = saved.macAddress
        val right = device.macAddress
        if (left != null && right != null) {
            return if (left == right) Strength.MacAddress else null
        }
        if (saved.hardwareIds.any { it in device.hardwareIds }) return Strength.HardwareId
        return if (saved.host.lowercase(Locale.ROOT) == device.host.lowercase(Locale.ROOT)) Strength.Host else null
    }

    /**
     * The index of the saved TV that is the same TV as [device]: the strongest match, and the oldest
     * saved TV among equally strong ones.
     */
    fun bestMatch(device: TVDevice, devices: List<TVDevice>): Int? {
        var bestIndex: Int? = null
        var bestStrength: Strength? = null
        devices.forEachIndexed { index, saved ->
            val match = strength(saved, device) ?: return@forEachIndexed
            val strongest = bestStrength
            if (strongest != null && strongest <= match) return@forEachIndexed
            bestIndex = index
            bestStrength = match
        }
        return bestIndex
    }

    /**
     * [fresh] merged into [saved]. Fresh data wins and the result keeps `fresh.id`, but the user's
     * name and room, a known MAC address, port, model details, capabilities and supported keys
     * survive when fresh data lacks them, and hardware ids accumulate.
     */
    fun merge(fresh: TVDevice, saved: TVDevice): TVDevice = normalized(
        fresh.copy(
            name = if (fresh.name.isBlank()) saved.name else fresh.name,
            manufacturer = fresh.manufacturer ?: saved.manufacturer,
            model = fresh.model ?: saved.model,
            customName = fresh.customName ?: saved.customName,
            room = fresh.room ?: saved.room,
            port = fresh.port ?: saved.port,
            macAddress = fresh.macAddress ?: saved.macAddress,
            capabilities = fresh.capabilities.ifEmpty { saved.capabilities },
            supportedKeys = fresh.supportedKeys.ifEmpty { saved.supportedKeys },
            lastSeenEpochMillis = latest(fresh.lastSeenEpochMillis, saved.lastSeenEpochMillis),
            hardwareIds = fresh.hardwareIds + saved.hardwareIds,
        ),
    )

    /**
     * [known] updated with what the TV reported about itself while connecting: its own name,
     * manufacturer, model, MAC address, capabilities, supported keys and hardware ids. What the user
     * chose (a custom name, the room) and the address stay as they are. Reported text is cleaned
     * like a name, too long or too many hardware ids are dropped, and empty sets keep the known ones.
     */
    fun refreshed(known: TVDevice, reported: TVDevice): TVDevice {
        val capacity = maxOf(0, MAXIMUM_HARDWARE_IDS - known.hardwareIds.size)
        val added = (reported.hardwareIds - known.hardwareIds)
            .filter { it.isNotEmpty() && characterCount(it) <= MAXIMUM_HARDWARE_ID_LENGTH }
            .sorted()
            .take(capacity)
        return known.copy(
            name = cleanName(reported.name) ?: known.name,
            manufacturer = cleanName(reported.manufacturer) ?: known.manufacturer,
            model = cleanName(reported.model) ?: known.model,
            macAddress = reported.macAddress ?: known.macAddress,
            capabilities = reported.capabilities.ifEmpty { known.capabilities },
            supportedKeys = reported.supportedKeys.ifEmpty { known.supportedKeys },
            lastSeenEpochMillis = latest(reported.lastSeenEpochMillis, known.lastSeenEpochMillis),
            hardwareIds = known.hardwareIds + added,
        )
    }

    /**
     * [device] (an edit of the name or room) with the TV's own facts it lacks taken from [known], so
     * an edit never drops a MAC address the TV reported.
     */
    fun filling(device: TVDevice, known: TVDevice): TVDevice = device.copy(
        manufacturer = device.manufacturer ?: known.manufacturer,
        model = device.model ?: known.model,
        macAddress = device.macAddress ?: known.macAddress,
        capabilities = device.capabilities.ifEmpty { known.capabilities },
        supportedKeys = device.supportedKeys.ifEmpty { known.supportedKeys },
        hardwareIds = device.hardwareIds + known.hardwareIds,
    )

    /** The device with its custom name and room cleaned (see [cleanName]). */
    fun normalized(device: TVDevice): TVDevice =
        device.copy(customName = customName(device.customName, device), room = cleanName(device.room))

    /** A custom name worth keeping: cleaned, and null when it only repeats the TV's own name. */
    fun customName(name: String?, device: TVDevice): String? = cleanName(name)?.takeIf { it != device.name }

    /**
     * Control characters become spaces, the ends are trimmed and the name is cut to
     * [DeviceRepository.MAXIMUM_NAME_LENGTH] characters (as the user sees them); null when nothing is
     * left.
     */
    fun cleanName(name: String?): String? {
        if (name == null) return null
        val cleaned = StringBuilder(name.length)
        var offset = 0
        while (offset < name.length) {
            val codePoint = name.codePointAt(offset)
            offset += Character.charCount(codePoint)
            if (Character.getType(codePoint) == Character.CONTROL.toInt()) {
                cleaned.append(' ')
            } else {
                cleaned.appendCodePoint(codePoint)
            }
        }
        val trimmed = cleaned.toString().trim()
        if (trimmed.isEmpty()) return null
        return prefixCharacters(trimmed, DeviceRepository.MAXIMUM_NAME_LENGTH)
    }

    /** The number of characters as the user sees them (grapheme clusters, like Swift's `count`). */
    fun characterCount(text: String): Int {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var count = 0
        while (iterator.next() != BreakIterator.DONE) {
            count += 1
        }
        return count
    }

    /** The first [limit] characters of [text] as the user sees them, never splitting one. */
    private fun prefixCharacters(text: String, limit: Int): String {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var end = 0
        repeat(limit) {
            val next = iterator.next()
            if (next == BreakIterator.DONE) return text
            end = next
        }
        return text.substring(0, end)
    }

    private fun latest(left: Long?, right: Long?): Long? = when {
        left == null -> right
        right == null -> left
        else -> maxOf(left, right)
    }
}
