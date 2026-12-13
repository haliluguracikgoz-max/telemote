// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "Transport",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "Transport", targets: ["Transport"]),
        // Fakes for other packages' tests (scripted WebSocket/HTTP/stream peers, fixture loading).
        .library(name: "TransportTesting", targets: ["TransportTesting"]),
    ],
    dependencies: [
        .package(path: "../RemoteCore"),
    ],
    targets: [
        .target(
            name: "Transport",
            dependencies: [.product(name: "RemoteCore", package: "RemoteCore")]
        ),
        .target(
            name: "TransportTesting",
            dependencies: ["Transport", .product(name: "RemoteCore", package: "RemoteCore")]
        ),
        .testTarget(
            name: "TransportTests",
            dependencies: ["Transport", "TransportTesting", .product(name: "RemoteCore", package: "RemoteCore")]
        ),
    ]
)
