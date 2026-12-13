// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "BackendClient",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "BackendClient", targets: ["BackendClient"]),
    ],
    dependencies: [
        .package(path: "../Transport"),
    ],
    targets: [
        .target(
            name: "BackendClient",
            dependencies: [.product(name: "Transport", package: "Transport")]
        ),
        .testTarget(
            name: "BackendClientTests",
            dependencies: [
                "BackendClient",
                .product(name: "Transport", package: "Transport"),
                .product(name: "TransportTesting", package: "Transport"),
            ]
        ),
    ]
)
