import Foundation
import RemoteCore

@testable import RemoteFeature

/// Records what the model sends, and fails the calls it is told to fail.
actor RecordingSink: RemoteCommandSink {
    enum Call: Hashable, Sendable {
        case tap(RemoteKey)
        case hold(RemoteKey)
        case release(RemoteKey)
        case wake
        case reconnect
        case inputs
        case switchInput(String)
    }

    private(set) var calls: [Call] = []
    private var failures: [Call: TVError] = [:]
    private var tvInputs: [TVInput] = []

    func fail(_ call: Call, with error: TVError) {
        failures[call] = error
    }

    /// Lets `call` work again after `fail(_:with:)`.
    func succeed(_ call: Call) {
        failures[call] = nil
    }

    /// What `inputs()` returns.
    func setInputs(_ inputs: [TVInput]) {
        tvInputs = inputs
    }

    func tap(_ key: RemoteKey) async throws(TVError) {
        try record(.tap(key))
    }

    func hold(_ key: RemoteKey) async throws(TVError) {
        try record(.hold(key))
    }

    func release(_ key: RemoteKey) async throws(TVError) {
        try record(.release(key))
    }

    func wake() async throws(TVError) {
        try record(.wake)
    }

    func reconnect() async throws(TVError) {
        try record(.reconnect)
    }

    func inputs() async throws(TVError) -> [TVInput] {
        try record(.inputs)
        return tvInputs
    }

    func switchInput(id: String) async throws(TVError) {
        try record(.switchInput(id))
    }

    private func record(_ call: Call) throws(TVError) {
        calls.append(call)
        if let error = failures[call] {
            throw error
        }
    }
}

/// A scheduler driven by hand: `advance(by:)` runs the work that falls due, in order.
@MainActor
final class ManualScheduler: RemoteScheduler {
    private struct Entry {
        let due: Duration
        let order: Int
        let work: @MainActor @Sendable () -> Void
        let handle: RemoteScheduledWork
    }

    private var entries: [Entry] = []
    private var scheduledCount = 0
    private(set) var now: Duration = .zero

    /// Work still waiting and not cancelled.
    var pendingCount: Int {
        entries.filter { !$0.handle.isCancelled }.count
    }

    func schedule(after delay: Duration, _ work: @escaping @MainActor @Sendable () -> Void) -> RemoteScheduledWork {
        scheduledCount += 1
        let handle = RemoteScheduledWork()
        entries.append(Entry(due: now + delay, order: scheduledCount, work: work, handle: handle))
        return handle
    }

    func advance(by duration: Duration) {
        let target = now + duration
        while let next = nextDue(by: target) {
            entries.removeAll { $0.order == next.order }
            now = next.due
            if !next.handle.isCancelled {
                next.work()
            }
        }
        now = target
    }

    private func nextDue(by target: Duration) -> Entry? {
        entries.filter { $0.due <= target }.min { ($0.due, $0.order) < ($1.due, $1.order) }
    }
}

/// A suite that drives a `RemoteScreenModel` through a recording sink and a manual scheduler.
/// Swift Testing makes a new suite value for every test, so each test starts fresh.
@MainActor
protocol RemoteModelTesting {
    var sink: RecordingSink { get }
    var scheduler: ManualScheduler { get }
}

extension RemoteModelTesting {
    func makeModel(
        keys: Set<RemoteKey> = Fixtures.typicalKeys,
        holdableKeys: Set<RemoteKey> = [],
        connection: ConnectionState = .connected,
        device: TVDevice = Fixtures.device
    ) -> RemoteScreenModel {
        RemoteScreenModel(
            device: device,
            state: ControllerState(connection: connection, supportedKeys: keys, holdableKeys: holdableKeys),
            sink: sink,
            scheduler: scheduler
        )
    }
}

/// Collects the routes the model asks for.
@MainActor
final class RouteRecorder {
    private(set) var routes: [RemoteRoute] = []

    func record(_ route: RemoteRoute) {
        routes.append(route)
    }
}

/// A connected TV that records the commands it receives.
actor FakeController: TVController {
    nonisolated let device = Fixtures.device
    private(set) var performed: [Command] = []

    var state: ControllerState {
        ControllerState(connection: .connected)
    }

    func stateUpdates() -> AsyncStream<ControllerState> {
        AsyncStream { $0.finish() }
    }

    func connect(pairing: (any PairingInteraction)?) async throws {}

    func disconnect() async {}

    func perform(_ command: Command) async throws {
        performed.append(command)
    }
}

enum Fixtures {
    static let device = TVDevice(
        id: DeviceID(rawValue: "living-room"),
        tvProtocol: .rokuECP,
        name: "Living Room TV",
        host: "192.168.1.40"
    )

    /// A TV that can be woken: it supports power on and its MAC address is known.
    static let wakeableDevice = TVDevice(
        id: DeviceID(rawValue: "bedroom"),
        tvProtocol: .lgWebOS,
        name: "Bedroom TV",
        host: "192.168.1.41",
        macAddress: MACAddress(bytes: [0xA0, 0xB1, 0xC2, 0xD3, 0xE4, 0xF5]),
        capabilities: [.dpad, .volume, .powerOn]
    )

    /// The keys of a typical TV: everything the free remote shows.
    static let typicalKeys: Set<RemoteKey> = {
        var keys: Set<RemoteKey> = [
            .up, .down, .left, .right, .select, .back, .home, .menu,
            .volumeUp, .volumeDown, .mute, .channelUp, .channelDown, .previousChannel, .power,
            .rewind, .playPause, .fastForward, .skipBackward, .stop, .skipForward,
        ]
        keys.formUnion((0...9).compactMap { RemoteKey.digit($0) })
        return keys
    }()
}
