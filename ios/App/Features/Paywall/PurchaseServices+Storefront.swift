import StoreKit

extension PurchaseServices {
    /// The App Store storefront's country, as StoreKit reports it (ISO 3166-1 alpha-3, for example
    /// "FRA"), or nil when StoreKit cannot tell. It needs no RevenueCat key. Give it to
    /// `MeasurementConsent.updateStorefront(country:)` at launch, before the onboarding consent step
    /// (Apple Ads measurement, #23).
    static func storefrontCountry() async -> String? {
        await Storefront.current?.countryCode
    }
}
