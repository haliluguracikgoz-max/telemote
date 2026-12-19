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

    /// A TV that was never saved: only its brand is known.
    static let unresponsiveTV = UnresponsiveTV(id: "uuid:preview-1", tvProtocol: .samsungTizen, host: "192.168.1.24")
    static let savedUnresponsiveTV = UnresponsiveTV(
        id: "uuid:preview-2",
        tvProtocol: .samsungTizen,
        host: "192.168.1.25",
        knownDevice: TVDevice(tvProtocol: .samsungTizen, name: "Playroom", host: "192.168.1.25")
    )

    /// Dependencies whose scans report these TVs after `delay`. With no TV, the empty state shows
    /// after 15 seconds instead of minutes.
    static func dependencies(
        devices: [TVDevice] = DiscoveryPreviewData.devices,
        unresponsiveTVs: [UnresponsiveTV] = [],
        delay: Duration = .zero
    ) -> DiscoveryDependencies {
        DiscoveryDependencies(
            discovery: StaticTVDiscovery(devices: devices, unresponsiveTVs: unresponsiveTVs, delay: delay),
            supportedProtocols: supportedProtocols,
            timings: .short
        )
    }

    @MainActor
    static func listModel(
        devices: [TVDevice] = DiscoveryPreviewData.devices,
        unresponsiveTVs: [UnresponsiveTV] = [],
        delay: Duration = .zero
    ) -> DiscoveryListModel {
        DiscoveryListModel(
            dependencies: dependencies(devices: devices, unresponsiveTVs: unresponsiveTVs, delay: delay)
        )
    }
}

/// The TV list when the only TV on the network does not respond.
private struct UnresponsiveTVPreview: View {
    @State private var model = DiscoveryPreviewData.listModel(
        devices: [],
        unresponsiveTVs: [DiscoveryPreviewData.unresponsiveTV]
    )

    var body: some View {
        DiscoveryListView(model: model, openSettings: {})
    }
}

/// Manual entry after the address of a TV that does not respond was checked.
private struct UnresponsiveAddressPreview: View {
    @State private var model = DiscoveryPreviewData.listModel(
        devices: [],
        unresponsiveTVs: [DiscoveryPreviewData.unresponsiveTV]
    )

    var body: some View {
        ManualIPEntryView(model: model.manualEntry, openSettings: {})
            .task {
                model.manualEntry.text = DiscoveryPreviewData.unresponsiveTV.host
                model.manualEntry.submit()
                await model.run()
            }
    }
}

#Preview("TVs found") {
    DiscoveryListView(model: DiscoveryPreviewData.listModel(), openSettings: {})
}

#Preview("Searching, then nothing found") {
    DiscoveryListView(model: DiscoveryPreviewData.listModel(devices: []), openSettings: {})
}

#Preview("A TV does not respond") {
    UnresponsiveTVPreview()
}

#Preview("A TV does not respond, largest text") {
    UnresponsiveTVPreview()
        .dynamicTypeSize(.accessibility5)
}

#Preview("A TV does not respond, Arabic") {
    UnresponsiveTVPreview()
        .environment(\.locale, Locale(identifier: "ar"))
        .environment(\.layoutDirection, .rightToLeft)
}

#Preview("TVs found, one does not respond") {
    DiscoveryListView(
        model: DiscoveryPreviewData.listModel(unresponsiveTVs: [DiscoveryPreviewData.savedUnresponsiveTV]),
        openSettings: {}
    )
}

#Preview("Manual IP entry") {
    ManualIPEntryView(model: DiscoveryPreviewData.listModel(devices: []).manualEntry, openSettings: {})
}

#Preview("Manual IP entry, the TV does not respond") {
    UnresponsiveAddressPreview()
}
#endif
