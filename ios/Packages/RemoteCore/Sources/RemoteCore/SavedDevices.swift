import Foundation

/// The TVs the user saved, the one they used last, and removed TVs whose secrets are still to be
/// deleted.
public struct SavedDevices: Hashable, Sendable {
    /// Saved TVs, oldest first.
    public var devices: [TVDevice]
    /// The TV the user picked last; the app connects to it at launch.
    public var lastUsedID: DeviceID?
    /// Removed TVs whose credentials and client identities are not deleted yet. The repository
    /// retries at the next load or change; the app can ignore this list.
    public var pendingRemovals: [DeviceID]

    public init(devices: [TVDevice] = [], lastUsedID: DeviceID? = nil, pendingRemovals: [DeviceID] = []) {
        self.devices = devices
        self.lastUsedID = lastUsedID
        self.pendingRemovals = pendingRemovals
    }

    /// The TV the user picked last, if it is still saved.
    public var lastUsed: TVDevice? {
        guard let lastUsedID else { return nil }
        return device(lastUsedID)
    }

    /// The saved TV with this id.
    public func device(_ id: DeviceID) -> TVDevice? {
        devices.first { $0.id == id }
    }

    /// Takes the TV out of the list and queues the deletion of its secrets.
    mutating func remove(_ id: DeviceID) {
        devices.removeAll { $0.id == id }
        if lastUsedID == id {
            lastUsedID = nil
        }
        if !pendingRemovals.contains(id) {
            pendingRemovals.append(id)
        }
    }
}

/// Where the saved TVs live. The app uses `JSONFileDeviceStore` in the App Group container;
/// tests and previews use `InMemoryDeviceStore`.
public protocol DeviceStore: Sendable {
    /// The stored TVs; empty when nothing is saved yet. Damaged data loads as an empty list
    /// instead of failing. Throws only when the storage cannot be read.
    func load() async throws -> SavedDevices

    /// Replaces the stored TVs.
    func save(_ devices: SavedDevices) async throws
}

/// Saved TVs kept in memory: tests, previews and the Demo TV.
public actor InMemoryDeviceStore: DeviceStore {
    private var stored: SavedDevices

    public init(_ initial: SavedDevices = SavedDevices()) {
        stored = initial
    }

    public func load() async throws -> SavedDevices {
        stored
    }

    public func save(_ devices: SavedDevices) async throws {
        stored = devices
    }
}
