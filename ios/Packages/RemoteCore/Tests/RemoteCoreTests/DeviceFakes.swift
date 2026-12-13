import Foundation
import Synchronization

@testable import RemoteCore

struct StoreFailure: Error {}

/// A device store whose writes can be made to fail.
actor FlakyDeviceStore: DeviceStore {
    private var stored = SavedDevices()
    private var failsSaves = false

    func load() async throws -> SavedDevices {
        stored
    }

    func save(_ devices: SavedDevices) async throws {
        guard !failsSaves else { throw StoreFailure() }
        stored = devices
    }

    func setFailsSaves(_ fails: Bool) {
        failsSaves = fails
    }
}

/// Records the removal hook's calls and fails the first `failures` of them.
final class RemovalLog: Sendable {
    private struct State {
        var removed: [DeviceID] = []
        var failuresLeft: Int
    }

    private let state: Mutex<State>

    init(failures: Int = 0) {
        state = Mutex(State(failuresLeft: failures))
    }

    var removed: [DeviceID] {
        state.withLock { $0.removed }
    }

    func record(_ id: DeviceID) throws {
        let fails = state.withLock { state -> Bool in
            state.removed.append(id)
            guard state.failuresLeft > 0 else { return false }
            state.failuresLeft -= 1
            return true
        }
        if fails {
            throw StoreFailure()
        }
    }
}

/// A new, empty folder under the system's temporary directory.
struct TemporaryFolder {
    let url = FileManager.default.temporaryDirectory
        .appendingPathComponent("remotecore-tests-\(UUID().uuidString)", isDirectory: true)

    func file(_ name: String) -> URL {
        url.appendingPathComponent(name, isDirectory: false)
    }

    func remove() {
        try? FileManager.default.removeItem(at: url)
    }
}

extension DeviceRepository {
    /// A repository over in-memory stores, for tests.
    static func inMemory(
        store: any DeviceStore = InMemoryDeviceStore(),
        credentials: any CredentialStore = InMemoryCredentialStore(),
        log: RemovalLog = RemovalLog()
    ) -> DeviceRepository {
        DeviceRepository(store: store, credentials: credentials, onRemove: { try log.record($0) })
    }
}
