import Foundation
import RemoteCore

/// Hands out the registered fake for a device, or a new one that connects at once.
public final class FakeFactory: TVControllerFactory {
    private let controllers = Locked<[DeviceID: FakeTVController]>([:])

    public init() {}

    public func register(_ controller: FakeTVController) {
        controllers.update { $0[controller.device.id] = controller }
    }

    public func makeController(for device: TVDevice) async throws -> any TVController {
        if let existing = controllers.value[device.id] {
            return existing
        }
        let controller = FakeTVController(device: device)
        register(controller)
        return controller
    }
}

/// Kill switches a test turns on and off.
public final class FakeKillSwitches: KillSwitchProvider {
    /// The protocols switched off.
    public let disabled: Locked<Set<TVProtocol>>

    public init(disabled: Set<TVProtocol> = []) {
        self.disabled = Locked(disabled)
    }

    public func isDisabled(_ tvProtocol: TVProtocol) async -> Bool {
        disabled.value.contains(tvProtocol)
    }
}

/// A waker that records the TVs it was asked to wake.
public final class FakeWaker: TVWaker {
    /// Counts `wake` calls.
    public let wakes = AsyncCounter()
    private let devices = Locked<[TVDevice]>([])

    public init() {}

    /// The TVs woken, in order.
    public var woken: [TVDevice] {
        devices.value
    }

    public func wake(_ device: TVDevice) async throws {
        devices.update { $0.append(device) }
        wakes.increment()
    }
}

/// Hears the TV announce itself whenever the test says so, and records the TVs it was asked about.
public final class FakePresence: TVPresence {
    /// Counts `isAnnouncing` calls. Once a call counts, its answer is settled, unless it is held.
    public let questions = AsyncCounter()
    /// Counts held questions that were cancelled before the test let them answer.
    public let cancellations = AsyncCounter()
    private let announcing: Locked<Bool>
    private let devices = Locked<[TVDevice]>([])
    private let held = Locked<Suspension?>(nil)

    public init(isAnnouncing: Bool = false) {
        announcing = Locked(isAnnouncing)
    }

    /// The TVs asked about, in order.
    public var asked: [TVDevice] {
        devices.value
    }

    /// What the next questions are answered.
    public func setAnnouncing(_ isAnnouncing: Bool) {
        announcing.set(isAnnouncing)
    }

    /// The next question waits until the returned suspension is resumed, and then gets the answer
    /// of that moment; false at once when it is cancelled.
    public func holdNextAnswer() -> Suspension {
        let wait = Suspension()
        held.set(wait)
        return wait
    }

    public func isAnnouncing(_ device: TVDevice) async -> Bool {
        devices.update { $0.append(device) }
        let answer = announcing.value
        let wait = held.value
        held.set(nil)
        questions.increment()
        guard let wait else { return answer }
        do {
            try await wait.wait()
        } catch {
            cancellations.increment()
            return false
        }
        return announcing.value
    }
}

/// A pairing UI that shows nothing and answers a code request with `code`, or cancels without one.
public struct FakePairing: PairingInteraction {
    public let code: String?

    public init(code: String? = nil) {
        self.code = code
    }

    public func show(_ prompt: PairingPrompt) async {}

    public func requestCode(_ format: CodeFormat, attempt: Int) async throws -> String {
        guard let code else { throw TVError.cancelled }
        return code
    }

    public func finish() async {}
}
