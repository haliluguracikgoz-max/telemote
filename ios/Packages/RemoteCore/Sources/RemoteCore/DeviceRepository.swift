import Foundation

/// The saved TVs: added or updated after discovery and pairing, renamed, placed in rooms, the last
/// used one remembered, removed. Changes run one at a time in call order, and each one is written
/// through the `DeviceStore` before it is published. Removing a TV deletes its credentials and
/// calls `onRemove`, so adapters delete their client identities; a removal that fails is retried
/// at the next load or change.
public actor DeviceRepository {
    /// Deletes what adapters keep per TV outside the `CredentialStore` (client identities). It
    /// must not call the repository, and it may run again for a TV it already cleaned up.
    public typealias RemovalHook = @Sendable (DeviceID) async throws -> Void

    /// The longest custom name or room kept, in characters.
    public static let maximumNameLength = 64

    private let store: any DeviceStore
    private let credentials: any CredentialStore
    private let onRemove: RemovalHook
    private let broadcaster: StateBroadcaster<SavedDevices>
    private var contents: SavedDevices?
    private var isBusy = false
    private var queue: [CheckedContinuation<Void, Never>] = []

    public init(
        store: any DeviceStore,
        credentials: any CredentialStore,
        onRemove: @escaping RemovalHook = { _ in }
    ) {
        self.store = store
        self.credentials = credentials
        self.onRemove = onRemove
        broadcaster = StateBroadcaster(SavedDevices())
    }

    /// A repository over `devices.json` in `directory` (see `JSONFileDeviceStore`) that reads the
    /// saved TVs right away, so `saved` and its last used TV are ready at launch without waiting.
    /// When the file cannot be read, the first call reads it again. Removals that failed earlier
    /// are finished by `load()` or the next change.
    public init(directory: URL, credentials: any CredentialStore, onRemove: @escaping RemovalHook = { _ in }) {
        let store = JSONFileDeviceStore(directory: directory)
        let preloaded = try? store.read()
        self.store = store
        self.credentials = credentials
        self.onRemove = onRemove
        contents = preloaded
        broadcaster = StateBroadcaster(preloaded ?? SavedDevices())
    }

    /// The saved TVs as last loaded or changed; empty before the first load (the directory
    /// initializer loads at once).
    public nonisolated var saved: SavedDevices {
        broadcaster.value
    }

    /// The saved TVs now and after every change.
    public nonisolated func updates() -> AsyncStream<SavedDevices> {
        broadcaster.stream()
    }

    /// Reads the saved TVs from the store, also again later (a widget refreshing its list). Call
    /// it at launch; the other methods load on first use.
    @discardableResult
    public func load() async throws -> SavedDevices {
        let loaded: SavedDevices
        do {
            await acquireTurn()
            defer { releaseTurn() }
            loaded = try await store.load()
            publish(loaded)
        }
        await finishRemovals()
        return contents ?? loaded
    }

    /// The saved TV that is the same TV as `device` (a discovery result or a manual entry): the
    /// same id, else the same protocol and MAC address, hardware id or host. Connect with its id,
    /// so the TV's stored credentials are used.
    public func device(matching device: TVDevice) async throws -> TVDevice? {
        await acquireTurn()
        defer { releaseTurn() }
        let current = try await loadedContents()
        return DeviceMatching.bestMatch(for: device, in: current.devices).map { current.devices[$0] }
    }

    /// Adds `device`, or updates the saved TV that is the same TV (see `device(matching:)`).
    /// Fresh data wins, but the user's name and room, a known MAC address, port and capabilities
    /// and all hardware ids are kept. When the saved TV had another id, `device.id` replaces it
    /// (its credentials are the newest) and the old id's credentials are deleted.
    /// - Returns: The TV as saved.
    @discardableResult
    public func save(_ device: TVDevice) async throws -> TVDevice {
        var result = DeviceMatching.normalized(device)
        try await change { saved in
            saved.pendingRemovals.removeAll { $0 == device.id }
            guard let index = DeviceMatching.bestMatch(for: device, in: saved.devices) else {
                saved.devices.append(result)
                return
            }
            let previous = saved.devices[index]
            result = DeviceMatching.merge(device, into: previous)
            saved.devices[index] = result
            if previous.id != device.id {
                let wasLastUsed = saved.lastUsedID == previous.id
                saved.remove(previous.id)
                if wasLastUsed {
                    saved.lastUsedID = device.id
                }
            }
        }
        return result
    }

    /// Saves what a TV reported about itself while connecting (see
    /// `TVController.refreshedDevice()`): its own name, manufacturer, model, MAC address,
    /// capabilities, supported keys and hardware ids. The user's name and room, the address and
    /// the order stay. A TV that is not saved is not added; nothing is written when nothing
    /// changes.
    /// - Returns: The TV as saved, or nil when it is not saved.
    @discardableResult
    public func refresh(_ reported: TVDevice) async throws -> TVDevice? {
        try await updateSaved(reported.id) { DeviceMatching.refreshed($0, with: reported) }
    }

    /// Saves the keys a TV reported at a successful connection (`ControllerState.supportedKeys`),
    /// so its remote can show them at the next launch before it connects. An empty set never
    /// replaces saved keys, and nothing is written when the keys are the same. A TV that is not
    /// saved is not added.
    /// - Returns: The TV as saved, or nil when it is not saved.
    @discardableResult
    public func saveSupportedKeys(_ keys: Set<RemoteKey>, for id: DeviceID) async throws -> TVDevice? {
        try await updateSaved(id) { device in
            var result = device
            if !keys.isEmpty {
                result.supportedKeys = keys
            }
            return result
        }
    }

    /// Replaces the saved TV `id` with `transform` of it; written only when that changes it.
    private func updateSaved(_ id: DeviceID, _ transform: (TVDevice) -> TVDevice) async throws -> TVDevice? {
        var result: TVDevice?
        try await change { saved in
            guard let index = saved.devices.firstIndex(where: { $0.id == id }) else { return }
            let updated = transform(saved.devices[index])
            saved.devices[index] = updated
            result = updated
        }
        return result
    }

    /// Remembers the TV the user picked last. Unknown ids are ignored.
    public func markUsed(_ id: DeviceID) async throws {
        try await change { saved in
            if saved.device(id) != nil {
                saved.lastUsedID = id
            }
        }
    }

    /// Sets the user's own name for a TV. Nil, an empty name or the TV's own name shows the TV's
    /// name again. Names are trimmed and cut to `maximumNameLength`. Unknown ids are ignored.
    public func rename(_ id: DeviceID, to name: String?) async throws {
        try await change { saved in
            guard let index = saved.devices.firstIndex(where: { $0.id == id }) else { return }
            saved.devices[index].customName = DeviceMatching.customName(name, for: saved.devices[index])
        }
    }

    /// Sets the room of a TV; nil or an empty name clears it. Unknown ids are ignored.
    public func setRoom(_ room: String?, for id: DeviceID) async throws {
        try await change { saved in
            guard let index = saved.devices.firstIndex(where: { $0.id == id }) else { return }
            saved.devices[index].room = DeviceMatching.cleanName(room)
        }
    }

    /// Removes a TV, deletes its credentials and calls `onRemove`. Unknown ids are ignored.
    public func remove(_ id: DeviceID) async throws {
        try await change { saved in
            if saved.device(id) != nil {
                saved.remove(id)
            }
        }
    }

    /// Removes every saved TV and deletes their credentials (resetting the app).
    public func removeAll() async throws {
        try await change { saved in
            for device in saved.devices {
                saved.remove(device.id)
            }
        }
    }

    // MARK: - Changes

    /// Applies `body` to the saved TVs and writes the result when it changed, then finishes
    /// pending removals. Nothing changes when the write fails.
    private func change(_ body: (inout SavedDevices) -> Void) async throws {
        do {
            await acquireTurn()
            defer { releaseTurn() }
            let current = try await loadedContents()
            var next = current
            body(&next)
            if next != current {
                try await store.save(next)
                publish(next)
            }
        }
        await finishRemovals()
    }

    /// The saved TVs, loaded on first use. Call only during a turn.
    private func loadedContents() async throws -> SavedDevices {
        if let contents {
            return contents
        }
        let loaded = try await store.load()
        publish(loaded)
        return loaded
    }

    private func publish(_ next: SavedDevices) {
        contents = next
        broadcaster.send(next)
    }

    /// Deletes the credentials of removed TVs and calls `onRemove` for each. It runs outside a
    /// turn, so a slow hook never blocks other changes; whatever fails stays pending.
    private func finishRemovals() async {
        for id in contents?.pendingRemovals ?? [] {
            do {
                try await credentials.setCredentials(nil, for: id)
                try await onRemove(id)
            } catch {
                continue
            }
            await dropPendingRemoval(id)
        }
    }

    /// Forgets a finished removal. When the write fails it stays pending, which only repeats the
    /// cleanup later.
    private func dropPendingRemoval(_ id: DeviceID) async {
        await acquireTurn()
        defer { releaseTurn() }
        guard var next = contents, let index = next.pendingRemovals.firstIndex(of: id) else { return }
        next.pendingRemovals.remove(at: index)
        guard (try? await store.save(next)) != nil else { return }
        publish(next)
    }

    // MARK: - Turns

    private func acquireTurn() async {
        guard isBusy else {
            isBusy = true
            return
        }
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            queue.append(continuation)
        }
    }

    private func releaseTurn() {
        if queue.isEmpty {
            isBusy = false
        } else {
            queue.removeFirst().resume()
        }
    }
}
