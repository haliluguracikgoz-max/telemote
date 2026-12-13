// swift-tools-version: 6.2
import PackageDescription

// Subscription access logic (ADR 0002): the 24-hour free window after the first login, the
// `premium` entitlement, the paywall model. Foundation + Observation only, unit tested on Linux.
// The RevenueCat SDK is linked to the app target, which implements this package's purchase
// protocol (ios/App/Features/Paywall).
let package = Package(
    name: "Entitlements",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "Entitlements", targets: ["Entitlements"])
    ],
    targets: [
        .target(name: "Entitlements"),
        .testTarget(name: "EntitlementsTests", dependencies: ["Entitlements"]),
    ]
)
