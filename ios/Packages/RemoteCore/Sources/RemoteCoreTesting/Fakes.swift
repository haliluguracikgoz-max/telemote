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
