import Foundation

/// How the repository recognizes a saved TV again and merges fresh data into it. The rules match
/// the discovery registry's, so discovery and the repository agree on what "the same TV" is:
/// the same protocol, then the MAC address (decisive when both are known), a shared hardware id,
/// or the same host.
enum DeviceMatching {
    /// How strongly a saved TV matches; earlier cases are stronger.
    enum Strength: Comparable {
        case id
        case macAddress
        case hardwareID
        case host
    }

    /// How `saved` matches `device`, or nil when they are different TVs.
    static func strength(of saved: TVDevice, against device: TVDevice) -> Strength? {
        if saved.id == device.id {
            return .id
        }
        guard saved.tvProtocol == device.tvProtocol else { return nil }
        if let left = saved.macAddress, let right = device.macAddress {
            return left == right ? .macAddress : nil
        }
        if !saved.hardwareIDs.isDisjoint(with: device.hardwareIDs) {
            return .hardwareID
        }
        return saved.host.lowercased() == device.host.lowercased() ? .host : nil
    }

    /// The index of the saved TV that is the same TV as `device`: the strongest match, and the
    /// oldest saved TV among equally strong ones.
    static func bestMatch(for device: TVDevice, in devices: [TVDevice]) -> Int? {
        var best: (index: Int, strength: Strength)?
        for (index, saved) in devices.enumerated() {
            guard let match = strength(of: saved, against: device) else { continue }
            if let best, best.strength <= match {
                continue
            }
            best = (index, match)
        }
        return best?.index
    }

    /// `fresh` merged into `saved`. Fresh data wins and the result keeps `fresh.id`, but the
    /// user's name and room, a known MAC address, port, model details, capabilities and supported
    /// keys survive when fresh data lacks them, and hardware ids accumulate.
    static func merge(_ fresh: TVDevice, into saved: TVDevice) -> TVDevice {
        var result = fresh
        if fresh.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            result.name = saved.name
        }
        result.manufacturer = fresh.manufacturer ?? saved.manufacturer
        result.model = fresh.model ?? saved.model
        result.customName = fresh.customName ?? saved.customName
        result.room = fresh.room ?? saved.room
        result.port = fresh.port ?? saved.port
        result.macAddress = fresh.macAddress ?? saved.macAddress
        if fresh.capabilities.isEmpty {
            result.capabilities = saved.capabilities
        }
        if fresh.supportedKeys.isEmpty {
            result.supportedKeys = saved.supportedKeys
        }
        result.lastSeen = [fresh.lastSeen, saved.lastSeen].compactMap { $0 }.max()
        result.hardwareIDs = fresh.hardwareIDs.union(saved.hardwareIDs)
        return normalized(result)
    }

    /// Hardware ids a TV report may add, and their longest accepted length: a TV cannot grow the
    /// saved list without bound.
    static let maximumHardwareIDs = 32
    static let maximumHardwareIDLength = 128

    /// `known` updated with what the TV reported about itself while connecting: its own name,
    /// manufacturer, model, MAC address, capabilities, supported keys and hardware ids. What the
    /// user chose (a custom name, the room) and the address stay as they are. Reported text is
    /// cleaned like a name, too long or too many hardware ids are dropped, and empty sets keep
    /// the known ones.
    static func refreshed(_ known: TVDevice, with reported: TVDevice) -> TVDevice {
        var result = known
        result.name = cleanName(reported.name) ?? known.name
        result.manufacturer = cleanName(reported.manufacturer) ?? known.manufacturer
        result.model = cleanName(reported.model) ?? known.model
        result.macAddress = reported.macAddress ?? known.macAddress
        if !reported.capabilities.isEmpty {
            result.capabilities = reported.capabilities
        }
        if !reported.supportedKeys.isEmpty {
            result.supportedKeys = reported.supportedKeys
        }
        result.lastSeen = [reported.lastSeen, known.lastSeen].compactMap { $0 }.max()
        let capacity = max(0, maximumHardwareIDs - known.hardwareIDs.count)
        let added = reported.hardwareIDs
            .subtracting(known.hardwareIDs)
            .filter { !$0.isEmpty && $0.count <= maximumHardwareIDLength }
            .sorted()
            .prefix(capacity)
        result.hardwareIDs = known.hardwareIDs.union(added)
        return result
    }

    /// `device` (an edit of the name or room) with the TV's own facts it lacks taken from `known`,
    /// so an edit never drops a MAC address the TV reported.
    static func filling(_ device: TVDevice, from known: TVDevice) -> TVDevice {
        var result = device
        result.manufacturer = device.manufacturer ?? known.manufacturer
        result.model = device.model ?? known.model
        result.macAddress = device.macAddress ?? known.macAddress
        if device.capabilities.isEmpty {
            result.capabilities = known.capabilities
        }
        if device.supportedKeys.isEmpty {
            result.supportedKeys = known.supportedKeys
        }
        result.hardwareIDs = device.hardwareIDs.union(known.hardwareIDs)
        return result
    }

    /// The device with its custom name and room cleaned (see `cleanName`).
    static func normalized(_ device: TVDevice) -> TVDevice {
        var result = device
        result.customName = customName(device.customName, for: device)
        result.room = cleanName(device.room)
        return result
    }

    /// A custom name worth keeping: cleaned, and nil when it only repeats the TV's own name.
    static func customName(_ name: String?, for device: TVDevice) -> String? {
        guard let cleaned = cleanName(name), cleaned != device.name else { return nil }
        return cleaned
    }

    /// Control characters become spaces, the ends are trimmed and the name is cut to
    /// `DeviceRepository.maximumNameLength` characters; nil when nothing is left.
    static func cleanName(_ name: String?) -> String? {
        guard let name else { return nil }
        let space: Unicode.Scalar = " "
        var scalars = String.UnicodeScalarView()
        for scalar in name.unicodeScalars {
            scalars.append(scalar.properties.generalCategory == .control ? space : scalar)
        }
        let trimmed = String(scalars).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        return String(trimmed.prefix(DeviceRepository.maximumNameLength))
    }
}
