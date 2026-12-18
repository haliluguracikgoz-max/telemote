import Discovery
import Entitlements
import OnboardingFeature
import RemoteCore
import Transport

/// The parts of a live launch that reach outside the app: the backend's HTTP client, TV discovery
/// on the local network, and the store for the signed-in backend user id (nil when signed out).
struct LiveServices {
    var http: @MainActor () -> any HTTPClient
    /// Discovery that knows the saved TVs in `devices`: found again, they keep their id, so their
    /// stored secrets apply, and the user's names for them.
    var discovery: @MainActor (_ devices: DeviceRepository) -> any TVDiscovering
    /// The store; RevenueCat collects the Apple Ads attribution token while `measurement` allows it.
    var purchases: @MainActor (_ appUserID: String?, _ measurement: MeasurementConsent) -> any PurchaseProviding

    /// The services of a real launch: URLSession for the backend; Bonjour, SSDP and unicast probes
    /// for TVs; RevenueCat with the build's key (the stub store for `--stub-purchases` in DEBUG
    /// builds, an unavailable store without a usable key).
    static func live(configuration: AppConfiguration, options: LaunchOptions) -> LiveServices {
        LiveServices(
            http: { URLSessionHTTPClient() },
            discovery: { devices in
                let service = DiscoveryService(
                    dependencies: .live(
                        http: URLSessionHTTPClient(),
                        webSockets: NWWebSocketConnector(),
                        streams: NWStreamConnector(),
                        // The app holds the multicast entitlement, so discovery sends multicast
                        // M-SEARCH, and falls back to unicast searches when sending to the group
                        // fails (no route, a VPN, a build without the entitlement).
                        isMulticastEntitled: true
                    )
                )
                return LiveTVDiscovery(service: service) { devices.saved.devices }
            },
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
