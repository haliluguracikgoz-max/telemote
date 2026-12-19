import Discovery
import Entitlements
import OnboardingFeature
import RemoteCore
import Transport

/// The parts of a live launch that reach outside the app: the backend's HTTP client, TV discovery and
/// TV announcements on the local network, and the store for the signed-in backend user id (nil when
/// signed out).
struct LiveServices {
    var http: @MainActor () -> any HTTPClient
    /// Discovery that knows the saved TVs in `devices`: found again, they keep their id, so their
    /// stored secrets apply, and the user's names for them.
    var discovery: @MainActor (_ devices: DeviceRepository) -> any TVDiscovering
    /// Hears a TV that is on although nobody can reach it (#28). It listens only while the session
    /// asks about a TV that does not answer.
    var presence: any TVPresence
    /// The store; RevenueCat collects the Apple Ads attribution token while `measurement` allows it.
    var purchases: @MainActor (_ appUserID: String?, _ measurement: MeasurementConsent) -> any PurchaseProviding

    /// The services of a real launch: URLSession for the backend; Bonjour, SSDP, unicast probes and
    /// the TVs' own announcements for TVs; RevenueCat with the build's key (the stub store for
    /// `--stub-purchases` in DEBUG builds, an unavailable store without a usable key).
    static func live(configuration: AppConfiguration, options: LaunchOptions) -> LiveServices {
        // The app holds the multicast entitlement: discovery sends multicast M-SEARCH, and falls back
        // to unicast searches when sending to the group fails (no route, a VPN, a build without the
        // entitlement), and iOS delivers what TVs announce to everyone on the network.
        let isMulticastEntitled = true
        return LiveServices(
            http: { URLSessionHTTPClient() },
            discovery: { devices in
                let service = DiscoveryService(
                    dependencies: .live(
                        http: URLSessionHTTPClient(),
                        webSockets: NWWebSocketConnector(),
                        streams: NWStreamConnector(),
                        isMulticastEntitled: isMulticastEntitled
                    )
                )
                return LiveTVDiscovery(service: service) { devices.saved.devices }
            },
            presence: AnnouncementPresence.live(isMulticastEntitled: isMulticastEntitled),
            purchases: { appUserID, measurement in
                PurchaseServices.make(
                    apiKey: configuration.revenueCatAPIKey,
                    appUserID: appUserID,
                    usesStub: options.usesStubPurchases,
                    measurement: measurement
                )
            }
        )
    }
}
