import Foundation
import ProtocolSupport
import RemoteCore

/// The Demo TV as a protocol adapter: register it with the brand adapters, and a device whose
/// protocol is `.demo` gets the station's Demo TV. The session and the Demo TV screen then drive
/// the same instance, which keeps what it shows across connections.
public enum DemoTVAdapter: TVAdapter {
    public static let tvProtocol: TVProtocol = .demo

    /// The shared Demo TV for `device` (`DemoTVStation.shared`). It needs no network, so it uses
    /// none of `dependencies`.
    public static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        DemoTVStation.shared.controller(for: device)
    }
}
