// swift-tools-version: 6.2
import PackageDescription

// Feature logic for the app's screens: view models and state machines (@Observable, @MainActor),
// Foundation + Observation only, so it is unit tested on Linux. The SwiftUI views that render it
// live in the app target (ios/App/Features/<Feature>).

let remoteCore: Target.Dependency = .product(name: "RemoteCore", package: "RemoteCore")
let discovery: Target.Dependency = .product(name: "Discovery", package: "Discovery")
let backendClient: Target.Dependency = .product(name: "BackendClient", package: "BackendClient")
let entitlements: Target.Dependency = .product(name: "Entitlements", package: "Entitlements")
// Shared fakes for tests (FakeTVController and friends); test targets only.
let remoteCoreTesting: Target.Dependency = .product(name: "RemoteCoreTesting", package: "RemoteCore")

struct Feature {
    let name: String
    let dependencies: [Target.Dependency]
    /// Extra dependencies of the feature's test target.
    var testDependencies: [Target.Dependency] = []
}

let features: [Feature] = [
    Feature(name: "AuthFeature", dependencies: [backendClient]),
    Feature(name: "SettingsFeature", dependencies: ["AuthFeature", backendClient, entitlements]),
    Feature(name: "OnboardingFeature", dependencies: [remoteCore, discovery], testDependencies: [remoteCoreTesting]),
    Feature(name: "PairingFeature", dependencies: [remoteCore], testDependencies: [remoteCoreTesting]),
    Feature(name: "RemoteFeature", dependencies: [remoteCore], testDependencies: [remoteCoreTesting]),
]

let featureTargets: [Target] = features.flatMap { feature -> [Target] in
    [
        .target(name: feature.name, dependencies: feature.dependencies),
        .testTarget(
            name: "\(feature.name)Tests",
            dependencies: [.target(name: feature.name)] + feature.dependencies + feature.testDependencies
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
