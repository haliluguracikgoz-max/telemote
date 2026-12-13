import Foundation
import RemoteCore
import Synchronization

/// Keeps one Demo TV per demo device for the life of the app, so the session's controller and the
/// virtual TV screen are the same instance: what the remote does shows up on the screen.
///
/// ```swift
/// // The controller factory, for a device whose protocol is `.demo`:
/// DemoTVStation.shared.controller(for: device)
/// // The Demo TV screen, once it appears:
/// await DemoTVStation.shared.useNames(names)  // in the user's language
/// ```
public final class DemoTVStation: Sendable {
    /// The app's station.
    public static let shared = DemoTVStation()

    private struct Contents {
        var controllers: [DeviceID: DemoTVController] = [:]
        var names: DemoTVNames
    }

    private let contents: Mutex<Contents>
    private let makeController: @Sendable (TVDevice, DemoTVNames) -> DemoTVController

    /// - Parameters:
    ///   - names: names for Demo TVs made before `useNames(_:)` is called.
    ///   - makeController: makes a Demo TV (tests pass one with a manual clock).
    public init(
        names: DemoTVNames = DemoTVNames(),
        makeController: @escaping @Sendable (TVDevice, DemoTVNames) -> DemoTVController = {
            DemoTVController(device: $0, names: $1)
        }
    ) {
        contents = Mutex(Contents(names: names))
        self.makeController = makeController
    }

    /// The Demo TV for `device`, made the first time it is asked for and kept afterwards.
    public func controller(for device: TVDevice) -> DemoTVController {
        contents.withLock { contents in
            if let existing = contents.controllers[device.id] {
                return existing
            }
            let controller = makeController(device, contents.names)
            contents.controllers[device.id] = controller
            return controller
        }
    }

    /// Uses `names` for every Demo TV, the ones already made and those made later.
    public func useNames(_ names: DemoTVNames) async {
        let existing = contents.withLock { contents in
            contents.names = names
            return Array(contents.controllers.values)
        }
        for controller in existing {
            await controller.setNames(names)
        }
    }
}
