// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "Discovery",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "Discovery", targets: ["Discovery"]),
    ],
    dependencies: [
        .package(path: "../RemoteCore"),
        .package(path: "../Transport"),
    ],
    targets: [
        .target(
            name: "Discovery",
            dependencies: [
                .product(name: "RemoteCore", package: "RemoteCore"),
                .product(name: "Transport", package: "Transport"),
            ]
        ),
        .testTarget(
            name: "DiscoveryTests",
            dependencies: [
                "Discovery",
                .product(name: "RemoteCore", package: "RemoteCore"),
                .product(name: "Transport", package: "Transport"),
                .product(name: "TransportTesting", package: "Transport"),
            ]
        ),
    ]
)
