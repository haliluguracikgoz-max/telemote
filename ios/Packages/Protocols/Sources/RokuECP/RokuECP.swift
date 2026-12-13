import Foundation
import ProtocolSupport
import RemoteCore
import Transport

/// Roku External Control Protocol (ECP): plain HTTP on TCP port 8060, no authentication and no
/// pairing (spec §6.3). Protocol notes, sources and open questions: `docs/protocols/roku.md`;
/// fixtures: `shared/protocol-fixtures/roku`; mock TV: `tools/mock-tvs/roku`.
///
/// Roku OS 14.1+ refuses keys and most queries while "Control by mobile apps" is Limited (the
/// default) or Disabled: `connect` and `perform` then throw `TVError.limitedMode`, and the pairing
/// screen shows the guide to the setting and tests again when the app returns to the foreground.
public enum RokuECPAdapter: TVAdapter {
    public static let tvProtocol: TVProtocol = .rokuECP

    /// The ECP port, used when the device has no `port` of its own.
    public static let defaultPort = 8060

    public static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        RokuECPController(device: device, http: dependencies.http)
    }
}
