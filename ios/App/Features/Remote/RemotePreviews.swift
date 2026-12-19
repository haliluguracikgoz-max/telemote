#if DEBUG
import DemoTV
import RemoteCore
import RemoteFeature
import SwiftUI

/// A Demo TV driven by the real command engine, for previews of the remote and the Demo TV
/// screen. Its own station keeps previews apart from the app's Demo TV.
private struct DemoRemotePreview: View {
    private let device = DemoTVController.makeDevice(name: String(localized: L10n.Demo.deviceName))
    private let connection: ConnectionState
    private let showsSources: Bool

    @State private var station = DemoTVStation(names: .localized)
    @State private var model: RemoteScreenModel?

    init(connection: ConnectionState = .connected, showsSources: Bool = false) {
        self.connection = connection
        self.showsSources = showsSources
    }

    var body: some View {
        Group {
            if let model {
                DemoRemoteScreen(model: model, station: station)
            } else {
                Color.clear
            }
        }
        .task {
            let controller = station.controller(for: device)
            let model = RemoteScreenModel(
                device: device,
                state: ControllerState(connection: connection),
                sink: EngineCommandSink(engine: CommandEngine(controller: controller), controller: controller)
            )
            self.model = model
            guard connection == .connected else { return }
            try? await controller.connect(pairing: nil)
            if showsSources {
                model.activateSourceButton()
            }
            await model.follow(controller.stateUpdates())
        }
    }
}

#Preview("Demo TV") {
    DemoRemotePreview()
}

#Preview("Demo TV, landscape", traits: .landscapeLeft) {
    DemoRemotePreview()
}

#Preview("Source list") {
    DemoRemotePreview(showsSources: true)
}

#Preview("TV is off") {
    DemoRemotePreview(connection: .asleep)
}

#Preview("Restart the TV") {
    DemoRemotePreview(connection: .failed(.unreachable))
}

#Preview("Restart the TV, landscape", traits: .landscapeLeft) {
    DemoRemotePreview(connection: .failed(.unreachable))
}

#Preview("Restart the TV, largest text") {
    DemoRemotePreview(connection: .failed(.unreachable))
        .dynamicTypeSize(.accessibility5)
}

#Preview("Restart the TV, Arabic") {
    DemoRemotePreview(connection: .failed(.unreachable))
        .environment(\.locale, Locale(identifier: "ar"))
        .environment(\.layoutDirection, .rightToLeft)
}

#Preview("Answer the prompt on the TV") {
    DemoRemotePreview(connection: .pairing(.acceptOnTV))
}

#Preview("Pairing lost") {
    DemoRemotePreview(connection: .failed(.unauthorized))
}

#Preview("Request not answered") {
    DemoRemotePreview(connection: .failed(.pairingTimedOut))
}
#endif
