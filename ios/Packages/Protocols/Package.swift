// swift-tools-version: 6.2
import PackageDescription

// One target per brand adapter. Each adapter depends only on the RemoteCore and Transport contracts,
// so it is unit tested on Linux with TransportTesting fakes replaying shared/protocol-fixtures.

let remoteCore: Target.Dependency = .product(name: "RemoteCore", package: "RemoteCore")
let transport: Target.Dependency = .product(name: "Transport", package: "Transport")
let transportTesting: Target.Dependency = .product(name: "TransportTesting", package: "Transport")

let brands = ["SamsungTizen", "LGWebOS", "RokuECP", "AndroidTVRemote"]

// Each brand gets a library target and a test target.
let brandTargets: [Target] = brands.flatMap { brand -> [Target] in
    [
        .target(name: brand, dependencies: ["ProtocolSupport", remoteCore, transport]),
        .testTarget(
            name: "\(brand)Tests",
            dependencies: [.target(name: brand), "ProtocolSupport", remoteCore, transport, transportTesting]
        ),
    ]
}

let package = Package(
    name: "Protocols",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "Protocols", targets: ["ProtocolSupport"] + brands + ["DemoTV"])
    ],
    dependencies: [
        .package(path: "../RemoteCore"),
        .package(path: "../Transport"),
    ],
    targets: [
        .target(name: "ProtocolSupport", dependencies: [remoteCore, transport]),
        // The virtual TV for Demo TV mode (App Review, store screenshots, trying premium features).
        // It ships a TVAdapter (tvProtocol .demo) like the brands, hence ProtocolSupport.
        .target(name: "DemoTV", dependencies: ["ProtocolSupport", remoteCore]),
        .testTarget(
            name: "ProtocolSupportTests",
            dependencies: ["ProtocolSupport", remoteCore, transport, transportTesting]
        ),
        .testTarget(name: "DemoTVTests", dependencies: ["DemoTV", "ProtocolSupport", remoteCore]),
    ] + brandTargets
)
