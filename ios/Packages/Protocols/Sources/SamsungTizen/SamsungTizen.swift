import ProtocolSupport
import RemoteCore

/// Samsung Tizen TVs, 2016 and later (spec §6.1, docs/protocols/samsung.md). The app registers it in
/// its `TVControllerFactory` under `TVProtocol.samsungTizen`.
public enum SamsungTizenAdapter: TVAdapter {
    public static let tvProtocol: TVProtocol = .samsungTizen

    public static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        SamsungTizenController(device: device, dependencies: dependencies)
    }
}
