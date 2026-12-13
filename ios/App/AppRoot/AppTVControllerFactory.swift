import Foundation
import ProtocolSupport
import RemoteCore

/// Creates the controller for a saved TV from the brand adapters this build ships, plus the Demo
/// TV. A protocol the backend switched off (a firmware update broke it) is refused before any
/// socket opens; the Demo TV never touches the network, so no kill switch applies to it.
struct AppTVControllerFactory: TVControllerFactory {
    /// The adapter for each protocol this build supports.
    let adapters: [TVProtocol: any TVAdapter.Type]
    let dependencies: AdapterDependencies
    let killSwitches: any KillSwitchProvider

    /// `adapters` may list each protocol once; a later duplicate replaces an earlier one.
    init(adapters: [any TVAdapter.Type], dependencies: AdapterDependencies, killSwitches: any KillSwitchProvider) {
        var table: [TVProtocol: any TVAdapter.Type] = [:]
        for adapter in adapters {
            table[adapter.tvProtocol] = adapter
        }
        self.adapters = table
        self.dependencies = dependencies
        self.killSwitches = killSwitches
    }

    /// Protocols this build can control.
    var supportedProtocols: Set<TVProtocol> { Set(adapters.keys) }

    func makeController(for device: TVDevice) async throws -> any TVController {
        guard let adapter = adapters[device.tvProtocol] else { throw TVError.unsupported }
        if device.tvProtocol != .demo, await killSwitches.isDisabled(device.tvProtocol) {
            throw TVError.disabledRemotely
        }
        return adapter.makeController(for: device, dependencies: dependencies)
    }
}

/// Kill switches from a fixed set: previews, tests, and the moment before the first remote config
/// arrives (nothing is switched off then).
struct FixedKillSwitches: KillSwitchProvider {
    var disabled: Set<TVProtocol> = []

    func isDisabled(_ tvProtocol: TVProtocol) async -> Bool {
        disabled.contains(tvProtocol)
    }
}
