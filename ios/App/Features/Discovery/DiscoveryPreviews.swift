#if DEBUG
import OnboardingFeature
import RemoteCore
import SwiftUI

/// Sample TVs and models for SwiftUI previews of the onboarding and discovery screens. The names
/// stand for what TVs report about themselves (data, not app copy).
enum DiscoveryPreviewData {
    static let supportedProtocols: Set<TVProtocol> = [.samsungTizen, .lgWebOS, .rokuECP, .androidTVRemote]

    static let devices: [TVDevice] = [
        TVDevice(tvProtocol: .samsungTizen, model: "QN65S90D", name: "Living Room", host: "192.168.1.20"),
        TVDevice(tvProtocol: .lgWebOS, model: "OLED55C4", name: "Bedroom", host: "192.168.1.21"),
        TVDevice(tvProtocol: .rokuECP, model: "55R646", name: "Kitchen", host: "192.168.1.22"),
        TVDevice(tvProtocol: .philipsJointSpace, name: "Office", host: "192.168.1.23"),
    ]

    /// Dependencies whose scans report `devices` after `delay`. With no TV, the empty state shows
    /// after 15 seconds instead of minutes.
    static func dependencies(
        devices: [TVDevice] = DiscoveryPreviewData.devices,
        delay: Duration = .zero
    ) -> DiscoveryDependencies {
        DiscoveryDependencies(
            discovery: StaticTVDiscovery(devices: devices, delay: delay),
            supportedProtocols: supportedProtocols,
            timings: .short
        )
    }

    @MainActor
    static func listModel(
        devices: [TVDevice] = DiscoveryPreviewData.devices,
        delay: Duration = .zero
    ) -> DiscoveryListModel {
        DiscoveryListModel(dependencies: dependencies(devices: devices, delay: delay))
    }
}

#Preview("TVs found") {
    DiscoveryListView(model: DiscoveryPreviewData.listModel(), openSettings: {})
}

#Preview("Searching, then nothing found") {
    DiscoveryListView(model: DiscoveryPreviewData.listModel(devices: []), openSettings: {})
}

#Preview("Manual IP entry") {
    ManualIPEntryView(model: DiscoveryPreviewData.listModel(devices: []).manualEntry, openSettings: {})
}
#endif
