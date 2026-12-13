import Foundation

/// Saved TVs in one JSON file, `devices.json`, in a directory the app chooses: the App Group
/// container, so widgets and intents read the same list. Writes are atomic. A damaged file is
/// moved aside to `devices.damaged.json` and loads as an empty list, so the app never gets stuck.
/// One process writes (the app); extensions only read.
public struct JSONFileDeviceStore: DeviceStore {
    public static let fileName = "devices.json"
    public static let damagedFileName = "devices.damaged.json"

    public let directory: URL

    public init(directory: URL) {
        self.directory = directory
    }

    public var fileURL: URL {
        directory.appendingPathComponent(Self.fileName, isDirectory: false)
    }

    public func load() async throws -> SavedDevices {
        try read()
    }

    /// `load()` without suspending, for the launch path.
    public func read() throws -> SavedDevices {
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return SavedDevices() }
        let handle = try FileHandle(forReadingFrom: fileURL)
        defer { try? handle.close() }
        let data = try handle.read(upToCount: DeviceListCoding.maximumBytes + 1) ?? Data()
        if let devices = DeviceListCoding.decode(data) {
            return devices
        }
        try? moveAside()
        return SavedDevices()
    }

    public func save(_ devices: SavedDevices) async throws {
        let data = try DeviceListCoding.encode(devices)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try data.write(to: fileURL, options: .atomic)
    }

    private func moveAside() throws {
        let fileManager = FileManager.default
        let damaged = directory.appendingPathComponent(Self.damagedFileName, isDirectory: false)
        if fileManager.fileExists(atPath: damaged.path) {
            try fileManager.removeItem(at: damaged)
        }
        try fileManager.moveItem(at: fileURL, to: damaged)
    }
}

/// The file format of the saved TV list: a versioned JSON object. Decoding is defensive: size and
/// nesting are checked first, a TV that does not decode (damaged, or from a newer version) is
/// skipped instead of failing the whole list, and duplicate ids and dangling references are
/// dropped.
enum DeviceListCoding {
    static let version = 1
    static let maximumBytes = 1 << 20
    static let maximumDepth = 16

    static func encode(_ saved: SavedDevices) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return try encoder.encode(
            Envelope(
                version: version,
                devices: saved.devices,
                lastUsedID: saved.lastUsedID,
                pendingRemovals: saved.pendingRemovals
            )
        )
    }

    /// The saved TVs in `data`, or nil when it is not a saved TV list at all.
    static func decode(_ data: Data) -> SavedDevices? {
        guard JSONShape.fits(data, maximumBytes: maximumBytes, maximumDepth: maximumDepth),
            let stored = try? JSONDecoder().decode(StoredEnvelope.self, from: data)
        else { return nil }
        return stored.sanitized()
    }

    private struct Envelope: Encodable {
        var version: Int
        var devices: [TVDevice]
        var lastUsedID: DeviceID?
        var pendingRemovals: [DeviceID]
    }

    private struct StoredEnvelope: Decodable {
        var version: Int
        var devices: [Lossy<TVDevice>]
        var lastUsedID: Lossy<DeviceID>?
        var pendingRemovals: [Lossy<DeviceID>]?

        func sanitized() -> SavedDevices {
            var ids = Set<DeviceID>()
            let kept = devices.compactMap(\.value).filter { ids.insert($0.id).inserted }
            var pending = Set<DeviceID>()
            let removals = (pendingRemovals ?? []).compactMap(\.value).filter { id in
                !ids.contains(id) && pending.insert(id).inserted
            }
            let lastUsed = lastUsedID?.value.flatMap { ids.contains($0) ? $0 : nil }
            return SavedDevices(devices: kept, lastUsedID: lastUsed, pendingRemovals: removals)
        }
    }

    /// A value that is nil instead of failing when it does not decode.
    private struct Lossy<Value: Decodable>: Decodable {
        let value: Value?

        init(from decoder: any Decoder) throws {
            value = try? decoder.singleValueContainer().decode(Value.self)
        }
    }
}
