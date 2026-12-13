// swift-tools-version: 6.2
import PackageDescription

// Feature logic for the app's screens: view models and state machines (@Observable, @MainActor),
// Foundation + Observation only, so it is unit tested on Linux. The SwiftUI views that render it
// live in the app target (ios/App/Features/<Feature>).

let remoteCore: Target.Dependency = .product(name: "RemoteCore", package: "RemoteCore")
let discovery: Target.Dependency = .product(name: "Discovery", package: "Discovery")
let backendClient: Target.Dependency = .product(name: "BackendClient", package: "BackendClient")
let entitlements: Target.Dependency = .product(name: "Entitlements", package: "Entitlements")

let features: [(name: String, dependencies: [Target.Dependency])] = [
    ("AuthFeature", [backendClient]),
    ("SettingsFeature", ["AuthFeature", backendClient, entitlements]),
    ("OnboardingFeature", [remoteCore, discovery]),
    ("PairingFeature", [remoteCore]),
    ("RemoteFeature", [remoteCore]),
]

let featureTargets: [Target] = features.flatMap { feature -> [Target] in
    [
        .target(name: feature.name, dependencies: feature.dependencies),
        .testTarget(
            name: "\(feature.name)Tests",
            dependencies: [.target(name: feature.name)] + feature.dependencies
        ),
    ]
}

let package = Package(
    name: "Features",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "Features", targets: features.map(\.name))
    ],
    dependencies: [
        .package(path: "../RemoteCore"),
        .package(path: "../Discovery"),
        .package(path: "../BackendClient"),
        .package(path: "../Entitlements"),
    ],
    targets: featureTargets
)
